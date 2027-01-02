#pragma once
#include "panel_device.hpp"
#include "ripple.hpp"
#include <filesystem>
#include <fstream>

namespace ui {
// Draw the tangent field and resample the finished world before screen-space overlays.
class WarpPass {
    struct Surface {
        VkImage image{};
        VkDeviceMemory memory{};
        VkImageView view{};
        void release(VkDevice dev) { releaseImage(dev,image,memory,view); }
    } world,field,frames;
    VkDevice dev{};
    VkSampler sampler{};
    VkDescriptorSetLayout bindings{};
    VkDescriptorPool pool{};
    VkDescriptorSet set{};
    VkPipelineLayout layout{};
    VkPipeline waves{},warp{};
    static constexpr auto rgba=VK_FORMAT_R8G8B8A8_UNORM;
    static constexpr auto sampled=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    static constexpr auto color=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    static constexpr auto src=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,dst=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
    static constexpr auto attach=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    static constexpr auto transfer=VK_PIPELINE_STAGE_TRANSFER_BIT,fragment=VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
    static constexpr auto stages=VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_FRAGMENT_BIT;
    static constexpr VkImageMemoryBarrier transition(VkImage image,VkImageLayout from,VkImageLayout to,
            VkAccessFlags before,VkAccessFlags after,uint32_t layers=1) {
        return {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,before,after,from,to,
                VK_QUEUE_FAMILY_IGNORED,VK_QUEUE_FAMILY_IGNORED,image,{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,layers}};
    }

    // The launcher decodes the installed frames once. The transfer buffer lives only during startup.
    template<class Scene>
    void upload(Scene& scene,const std::filesystem::path& path) {
        constexpr auto side=RippleField::side,count=RippleField::frames;
        constexpr auto bytes=count*side*side*4;
        std::ifstream in(path,std::ios::binary|std::ios::ate);
        if (!in || in.tellg()!=bytes) throw std::runtime_error("Invalid ripple frame file");
        struct Upload {
            VkDevice dev;
            VkBuffer buffer{};
            VkDeviceMemory memory{};
            ~Upload() {
                vkDestroyBuffer(dev,buffer,nullptr);
                vkFreeMemory(dev,memory,nullptr);
            }
        } stage{dev};
        scene.buffer(stage.buffer,stage.memory,bytes,VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        void* data;
        checkVk(vkMapMemory(dev,stage.memory,0,bytes,0,&data));
        in.seekg(0).read(static_cast<char*>(data),bytes);
        vkUnmapMemory(dev,stage.memory);
        if (!in) throw std::runtime_error("Cannot read ripple frames");
        scene.makeImage({side,side,1},VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT,
                        frames.image,frames.memory,frames.view,rgba,count);
        VkCommandBuffer cmd;
        VkCommandBufferAllocateInfo alloc{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,nullptr,scene.pool,
                                           VK_COMMAND_BUFFER_LEVEL_PRIMARY,1};
        checkVk(vkAllocateCommandBuffers(dev,&alloc,&cmd));
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,nullptr,VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
        checkVk(vkBeginCommandBuffer(cmd,&begin));
        auto copy=transition(frames.image,VK_IMAGE_LAYOUT_UNDEFINED,dst,0,VK_ACCESS_TRANSFER_WRITE_BIT,count);
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,transfer,0,0,nullptr,0,nullptr,1,&copy);
        VkBufferImageCopy region{.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,count},.imageExtent={side,side,1}};
        vkCmdCopyBufferToImage(cmd,stage.buffer,frames.image,dst,1,&region);
        auto ready=transition(frames.image,dst,sampled,VK_ACCESS_TRANSFER_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT,count);
        vkCmdPipelineBarrier(cmd,transfer,fragment,0,0,nullptr,0,nullptr,1,&ready);
        checkVk(vkEndCommandBuffer(cmd));
        VkSubmitInfo submit{.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO,.commandBufferCount=1,.pCommandBuffers=&cmd};
        checkVk(vkQueueSubmit(scene.queue,1,&submit,VK_NULL_HANDLE));
        checkVk(vkQueueWaitIdle(scene.queue));
        vkFreeCommandBuffers(dev,scene.pool,1,&cmd);
    }

    template<class Scene>
    void pipeline(Scene& scene,VkGraphicsPipelineCreateInfo info,VkFormat format,
                  const std::filesystem::path& vertex,const std::filesystem::path& pixel,VkPipeline& out) {
        struct Shaders {
            VkDevice dev;
            VkShaderModule vert{},frag{};
            ~Shaders() {
                vkDestroyShaderModule(dev,vert,nullptr);
                vkDestroyShaderModule(dev,frag,nullptr);
            }
        } shaders{dev};
        scene.shader(vertex,shaders.vert);
        scene.shader(pixel,shaders.frag);
        VkPipelineShaderStageCreateInfo ss[]={
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_VERTEX_BIT,shaders.vert,"main"},
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_FRAGMENT_BIT,shaders.frag,"main"}};
        VkPipelineVertexInputStateCreateInfo vi{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
        VkPipelineColorBlendAttachmentState blend{.colorWriteMask=15};
        VkPipelineColorBlendStateCreateInfo bs{.sType=VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO,
            .attachmentCount=1,.pAttachments=&blend};
        VkPipelineRenderingCreateInfo rendering{.sType=VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO,
            .colorAttachmentCount=1,.pColorAttachmentFormats=&format};
        info.pNext=&rendering;
        info.pStages=ss;
        info.pVertexInputState=&vi;
        info.pColorBlendState=&bs;
        info.layout=layout;
        checkVk(vkCreateGraphicsPipelines(dev,VK_NULL_HANDLE,1,&info,nullptr,&out));
    }

public:
    template<class Scene>
    void open(Scene& scene,const std::filesystem::path& dir,VkGraphicsPipelineCreateInfo info,
              const std::filesystem::path& framesFile) {
        if (framesFile.empty()) return;
        dev=scene.device;
        upload(scene,framesFile);
        VkSamplerCreateInfo sci{.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO,
            .magFilter=VK_FILTER_LINEAR,.minFilter=VK_FILTER_LINEAR,
            .addressModeU=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,.addressModeV=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE};
        checkVk(vkCreateSampler(dev,&sci,nullptr,&sampler));
        constexpr auto type=VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        VkDescriptorSetLayoutBinding sources[]={{0,type,1,VK_SHADER_STAGE_FRAGMENT_BIT},
                                                {1,type,1,VK_SHADER_STAGE_FRAGMENT_BIT},
                                                {2,type,1,VK_SHADER_STAGE_FRAGMENT_BIT}};
        VkDescriptorSetLayoutCreateInfo di{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,nullptr,0,3,sources};
        checkVk(vkCreateDescriptorSetLayout(dev,&di,nullptr,&bindings));
        VkDescriptorPoolSize ps{type,3};
        VkDescriptorPoolCreateInfo pc{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,nullptr,0,1,1,&ps};
        checkVk(vkCreateDescriptorPool(dev,&pc,nullptr,&pool));
        VkDescriptorSetAllocateInfo alloc{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,nullptr,pool,1,&bindings};
        checkVk(vkAllocateDescriptorSets(dev,&alloc,&set));
        VkPushConstantRange ring{stages,0,sizeof(RippleField::Ring)};
        VkPipelineLayoutCreateInfo lc{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,nullptr,0,1,&bindings,1,&ring};
        checkVk(vkCreatePipelineLayout(dev,&lc,nullptr,&layout));
        resize(scene);
        pipeline(scene,info,rgba,dir/"ripple.vert.spv",dir/"ripple.frag.spv",waves);
        pipeline(scene,info,scene.outputFormat,dir/"composite.vert.spv",dir/"warp.frag.spv",warp);
    }

    template<class Scene>
    void resize(Scene& scene) {
        if (!dev) return;
        world.release(dev);
        field.release(dev);
        VkExtent3D size{scene.renderExtent.width,scene.renderExtent.height,1};
        scene.makeImage(size,VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT,
                        world.image,world.memory,world.view,scene.outputFormat);
        scene.makeImage(size,VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
                        field.image,field.memory,field.view,rgba);
        VkDescriptorImageInfo images[]={{sampler,world.view,sampled},{sampler,field.view,sampled},{sampler,frames.view,sampled}};
        VkWriteDescriptorSet write{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,nullptr,set,0,0,3,
                                   VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,images};
        vkUpdateDescriptorSets(dev,1,&write,0,nullptr);
    }

    // The caller has waited on the previous frame and keeps rendering the HUD after this pass.
    bool draw(VkCommandBuffer cmd,VkImage source,VkRenderingInfo rendering,float elapsed,float cx,float cy,
              float span,std::span<const std::byte> packet) {
        if (!dev || packet.empty()) return false;
        auto size=rendering.renderArea.extent;
        RippleField snapshot(packet,elapsed,cx,cy,span,size.width,size.height);
        if (!snapshot.count) return false;
        vkCmdEndRendering(cmd);
        VkImageMemoryBarrier barriers[]={
            transition(source,color,src,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,VK_ACCESS_TRANSFER_READ_BIT),
            transition(world.image,VK_IMAGE_LAYOUT_UNDEFINED,dst,0,VK_ACCESS_TRANSFER_WRITE_BIT),
            transition(field.image,VK_IMAGE_LAYOUT_UNDEFINED,color,0,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)};
        vkCmdPipelineBarrier(cmd,attach,transfer|attach,0,0,nullptr,0,nullptr,3,barriers);
        constexpr VkImageSubresourceLayers layer{VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        VkImageCopy copy{layer,{},layer,{},{size.width,size.height,1}};
        vkCmdCopyImage(cmd,source,src,world.image,dst,1,&copy);

        auto target=*rendering.pColorAttachments;
        auto original=target.imageView;
        rendering.pColorAttachments=&target;
        target.imageView=field.view;
        target.clearValue={};
        target.loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR;
        vkCmdBeginRendering(cmd,&rendering);
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,1,&set,0,nullptr);
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,waves);
        for (unsigned i=0;i<snapshot.count;i++) {
            auto& ring=snapshot.rings[i];
            ring.strength=snapshot.strength;
            vkCmdPushConstants(cmd,layout,stages,0,sizeof ring,&ring);
            vkCmdDraw(cmd,6,1,0,0);
        }
        vkCmdEndRendering(cmd);

        VkImageMemoryBarrier ready[]={
            transition(source,src,color,VK_ACCESS_TRANSFER_READ_BIT,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT),
            transition(world.image,dst,sampled,VK_ACCESS_TRANSFER_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT),
            transition(field.image,color,sampled,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT)};
        vkCmdPipelineBarrier(cmd,transfer|attach,attach|fragment,0,0,nullptr,0,nullptr,3,ready);
        target.imageView=original;
        target.loadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        vkCmdBeginRendering(cmd,&rendering);
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,warp);
        vkCmdDraw(cmd,3,1,0,0);
        return true;
    }

    void close() {
        if (!dev) return;
        vkDestroyPipeline(dev,waves,nullptr);
        vkDestroyPipeline(dev,warp,nullptr);
        vkDestroyPipelineLayout(dev,layout,nullptr);
        vkDestroyDescriptorPool(dev,pool,nullptr);
        vkDestroyDescriptorSetLayout(dev,bindings,nullptr);
        vkDestroySampler(dev,sampler,nullptr);
        frames.release(dev);
        world.release(dev);
        field.release(dev);
        dev={};
    }
};
}
