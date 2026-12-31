#pragma once
#include <vulkan/vulkan.h>
#include <span>
#include <cstddef>
#include <string>
#include <utility>
#include <stdexcept>

namespace glbridge {
inline void checkVk(VkResult r) {
    if (r!=VK_SUCCESS) throw std::runtime_error("GL layer VkResult="+std::to_string(r));
}

inline void releaseImage(VkDevice dev,VkImage& image,VkDeviceMemory& memory,VkImageView& view) {
    vkDestroyImageView(dev,std::exchange(view,{}),nullptr);
    vkDestroyImage(dev,std::exchange(image,{}),nullptr);
    vkFreeMemory(dev,std::exchange(memory,{}),nullptr);
}

// Composition into the existing color attachment for a shared GPU image or a mapped UI panel.
class Composite {
protected:
    VkDevice dev{};
    VkImage image{};
    VkImageView view{};
    VkDeviceMemory memory{};
    VkSampler sampler{};
    VkDescriptorSetLayout desc{};
    VkDescriptorPool descriptors{};
    VkDescriptorSet set{};
    VkPipelineLayout layout{};
    VkPipeline pipeline{};
    bool premultiplied{};
    void release() {
        if (!dev) return;
        vkDestroyPipeline(dev,pipeline,nullptr);
        vkDestroyShaderModule(dev,vert,nullptr); vkDestroyShaderModule(dev,frag,nullptr);
        vkDestroyPipelineLayout(dev,layout,nullptr);
        vkDestroyDescriptorPool(dev,descriptors,nullptr); vkDestroyDescriptorSetLayout(dev,desc,nullptr);
        vkDestroySampler(dev,sampler,nullptr);
        releaseImage(dev,image,memory,view);
        dev={};
    }
    void compose(VkCommandBuffer cmd,VkRenderingInfo rendering,bool keepOpen=false,VkExtent2D source={}) {
        auto color=*rendering.pColorAttachments;
        color.loadOp=premultiplied ? VK_ATTACHMENT_LOAD_OP_LOAD : VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        rendering.pColorAttachments=&color;
        vkCmdBeginRendering(cmd,&rendering);
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,1,&set,0,nullptr);
        VkExtent2D sizes[]{rendering.renderArea.extent,source};
        vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof sizes,sizes);
        vkCmdDraw(cmd,3,1,0,0);
        if (!keepOpen) vkCmdEndRendering(cmd);
    }
public:
    VkShaderModule vert{}, frag{};
    // Inherit Scene's viewport, triangle topology and render target, but use an independent sampler.
    void graphics(VkGraphicsPipelineCreateInfo info,VkBuffer field={}) {
        VkSamplerCreateInfo sci{.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
        if (field) {
            sci.minFilter=sci.magFilter=VK_FILTER_LINEAR;
            sci.addressModeU=sci.addressModeV=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        }
        checkVk(vkCreateSampler(dev,&sci,nullptr,&sampler));
        auto type=VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        uint32_t count=field ? 2 : 1;
        auto raw=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        VkDescriptorSetLayoutBinding bindings[]={{0,type,1,VK_SHADER_STAGE_FRAGMENT_BIT,nullptr},
                                                {1,raw,1,VK_SHADER_STAGE_FRAGMENT_BIT,nullptr}};
        VkDescriptorSetLayoutCreateInfo di{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,nullptr,0,count,bindings};
        checkVk(vkCreateDescriptorSetLayout(dev,&di,nullptr,&desc));
        VkDescriptorPoolSize ps[]={{type,1},{raw,1}};
        VkDescriptorPoolCreateInfo pc{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,nullptr,0,1,count,ps};
        checkVk(vkCreateDescriptorPool(dev,&pc,nullptr,&descriptors));
        VkDescriptorSetAllocateInfo alloc{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,nullptr,descriptors,1,&desc};
        checkVk(vkAllocateDescriptorSets(dev,&alloc,&set));
        VkDescriptorImageInfo im{sampler,view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkDescriptorBufferInfo buf{field,0,VK_WHOLE_SIZE};
        VkWriteDescriptorSet writes[]={
            {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,nullptr,set,0,0,1,type,&im,nullptr,nullptr},
            {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,nullptr,set,1,0,1,raw,nullptr,&buf,nullptr}};
        vkUpdateDescriptorSets(dev,count,writes,0,nullptr);
        VkPushConstantRange target{VK_SHADER_STAGE_FRAGMENT_BIT,0,2*sizeof(VkExtent2D)};
        VkPipelineLayoutCreateInfo lc{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,nullptr,0,1,&desc,1,&target};
        checkVk(vkCreatePipelineLayout(dev,&lc,nullptr,&layout));
        VkPipelineShaderStageCreateInfo ss[]={
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_VERTEX_BIT,vert,"main",nullptr},
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_FRAGMENT_BIT,frag,"main",nullptr}};
        VkPipelineVertexInputStateCreateInfo vi{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
        VkPipelineColorBlendAttachmentState blend{.colorWriteMask=15};
        if (premultiplied) {
            blend.blendEnable=VK_TRUE;
            blend.srcColorBlendFactor=blend.srcAlphaBlendFactor=VK_BLEND_FACTOR_ONE;
            blend.dstColorBlendFactor=blend.dstAlphaBlendFactor=VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        }
        VkPipelineColorBlendStateCreateInfo bs{.sType=VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO,
            .attachmentCount=1, .pAttachments=&blend};
        info.stageCount=2;
        info.pStages=ss;
        info.pVertexInputState=&vi;
        info.pColorBlendState=&bs;
        info.layout=layout;
        checkVk(vkCreateGraphicsPipelines(dev,VK_NULL_HANDLE,1,&info,nullptr,&pipeline));
    }
};

class Overlay : public Composite {
protected:
    std::span<const std::byte> packet;
public:
    virtual ~Overlay() = default;
    bool pending() const { return !packet.empty(); }
    virtual bool active() const = 0;
    virtual bool running() = 0;
    virtual bool matches(VkPhysicalDevice) const = 0;
    virtual uint64_t reply() const = 0;
    virtual std::span<const std::byte> response() const = 0;
    virtual void frame(std::span<const std::byte>, bool loading=false) = 0;
    virtual void draw(VkQueue, VkCommandPool, VkCommandBuffer, VkImage, VkRenderingInfo) = 0;
    virtual void sync(VkSubmitInfo&) = 0;
    virtual void close() = 0;
};
}
