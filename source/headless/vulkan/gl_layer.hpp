#pragma once
#include "gl_wire.hpp"
#include <vulkan/vulkan.h>
#include <algorithm>
#include <utility>
#include <iostream>
#include <string>
#include <vector>
namespace glbridge {
inline void checkVk(VkResult r) {
    if (r!=VK_SUCCESS) throw std::runtime_error("GL layer VkResult="+std::to_string(r));
}

// One slot, reused after Scene's previous submission fence. No GL dependency in this process.
class Layer {
    Channel peer;
    Device id{};
    VkDevice dev{};
    VkImage image{};
    VkImageView view{};
    VkDeviceMemory memory{};
    VkSampler sampler{};
    VkSemaphore ready{},painted{};
    VkDescriptorSetLayout desc{};
    VkDescriptorPool descriptors{};
    VkDescriptorSet set{};
    VkPipelineLayout layout{};
    VkPipeline pipeline{};
    std::span<const std::byte> packet;
    uint32_t family{};
    uint64_t seq{};
    uint64_t mask{};
    bool loaded{};
    VkSemaphore waits[2]{};
    VkPipelineStageFlags stages[2]{};
    static constexpr auto memFD=VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT;
    static constexpr auto semFD=VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_FD_BIT;
    static constexpr auto format=VK_FORMAT_R8G8B8A8_UNORM;
    static constexpr VkImageUsageFlags use = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT |
        VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

    static Device identity(VkPhysicalDevice gpu) {
        VkPhysicalDeviceIDProperties id{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ID_PROPERTIES};
        VkPhysicalDeviceProperties2 p{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2,&id};
        vkGetPhysicalDeviceProperties2(gpu,&p);
        Device result;
        std::copy_n(id.deviceUUID,16,result.gpu.begin());
        std::copy_n(id.driverUUID,16,result.driver.begin());
        return result;
    }
    uint64_t allocate(VkPhysicalDevice gpu,VkExtent2D size) {
        VkExternalMemoryImageCreateInfo ext{VK_STRUCTURE_TYPE_EXTERNAL_MEMORY_IMAGE_CREATE_INFO,nullptr,memFD};
        VkImageCreateInfo ci{.sType=VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO,.pNext=&ext,.imageType=VK_IMAGE_TYPE_2D,
            .format=format,.extent={size.width,size.height,1},.mipLevels=1,.arrayLayers=1,
            .samples=VK_SAMPLE_COUNT_1_BIT,.tiling=VK_IMAGE_TILING_OPTIMAL,.usage=use};
        checkVk(vkCreateImage(dev,&ci,nullptr,&image));
        VkMemoryRequirements rq; vkGetImageMemoryRequirements(dev,image,&rq);
        VkMemoryDedicatedAllocateInfo dedicated{VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO,nullptr,image,{}};
        VkExportMemoryAllocateInfo exportInfo{VK_STRUCTURE_TYPE_EXPORT_MEMORY_ALLOCATE_INFO,&dedicated,memFD};
        VkPhysicalDeviceMemoryProperties props{}; vkGetPhysicalDeviceMemoryProperties(gpu,&props);
        for (uint32_t i=0;i<props.memoryTypeCount;++i)
            if ((rq.memoryTypeBits&(1u<<i)) && (props.memoryTypes[i].propertyFlags&VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)) {
                VkMemoryAllocateInfo a{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,&exportInfo,rq.size,i};
                checkVk(vkAllocateMemory(dev,&a,nullptr,&memory)); break;
            }
        require(memory,"no exportable device-local memory");
        checkVk(vkBindImageMemory(dev,image,memory,0));
        VkImageViewCreateInfo vc{.sType=VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,.image=image,
            .viewType=VK_IMAGE_VIEW_TYPE_2D,.format=format,.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1}};
        checkVk(vkCreateImageView(dev,&vc,nullptr,&view));
        VkExportSemaphoreCreateInfo e{VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO,nullptr,semFD};
        VkSemaphoreCreateInfo sc{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO,&e};
        checkVk(vkCreateSemaphore(dev,&sc,nullptr,&ready));
        checkVk(vkCreateSemaphore(dev,&sc,nullptr,&painted));
        return rq.size;
    }
    void sendOffer(const Offer& offer) {
        auto getMem=reinterpret_cast<PFN_vkGetMemoryFdKHR>(vkGetDeviceProcAddr(dev,"vkGetMemoryFdKHR"));
        auto getSem=reinterpret_cast<PFN_vkGetSemaphoreFdKHR>(vkGetDeviceProcAddr(dev,"vkGetSemaphoreFdKHR"));
        require(getMem&&getSem,"missing export functions");
        Handles h;
        VkMemoryGetFdInfoKHR mi{VK_STRUCTURE_TYPE_MEMORY_GET_FD_INFO_KHR,nullptr,memory,memFD};
        checkVk(getMem(dev,&mi,&h.fd[0]));
        VkSemaphoreGetFdInfoKHR si{VK_STRUCTURE_TYPE_SEMAPHORE_GET_FD_INFO_KHR,nullptr,ready,semFD};
        checkVk(getSem(dev,&si,&h.fd[1]));
        si.semaphore=painted; checkVk(getSem(dev,&si,&h.fd[2]));
        Reply ack{};
        require(peer.send(offer,{},&h) && peer.receive(ack,5000)==0 && !ack.sequence && !ack.mask,
                "GL image import not acknowledged");
    }
public:
    VkShaderModule vert{}, frag{};
    // Inherit Scene's viewport, triangle topology and render target, but use an independent sampler.
    void graphics(VkGraphicsPipelineCreateInfo info) {
        VkSamplerCreateInfo sci{.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
        checkVk(vkCreateSampler(dev,&sci,nullptr,&sampler));
        auto type=VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        VkDescriptorSetLayoutBinding binding{0,type,1,VK_SHADER_STAGE_FRAGMENT_BIT,nullptr};
        VkDescriptorSetLayoutCreateInfo di{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,nullptr,0,1,&binding};
        checkVk(vkCreateDescriptorSetLayout(dev,&di,nullptr,&desc));
        VkDescriptorPoolSize ps{type,1};
        VkDescriptorPoolCreateInfo pc{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,nullptr,0,1,1,&ps};
        checkVk(vkCreateDescriptorPool(dev,&pc,nullptr,&descriptors));
        VkDescriptorSetAllocateInfo alloc{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,nullptr,descriptors,1,&desc};
        checkVk(vkAllocateDescriptorSets(dev,&alloc,&set));
        VkDescriptorImageInfo im{sampler,view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet write{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,nullptr,set,0,0,1,type,&im,nullptr,nullptr};
        vkUpdateDescriptorSets(dev,1,&write,0,nullptr);
        VkPipelineLayoutCreateInfo lc{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,nullptr,0,1,&desc,0,nullptr};
        checkVk(vkCreatePipelineLayout(dev,&lc,nullptr,&layout));
        VkPipelineShaderStageCreateInfo ss[]={
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_VERTEX_BIT,vert,"main",nullptr},
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_FRAGMENT_BIT,frag,"main",nullptr}};
        VkPipelineVertexInputStateCreateInfo vi{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
        VkPipelineColorBlendAttachmentState blend{.colorWriteMask=15};
        VkPipelineColorBlendStateCreateInfo bs{.sType=VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO,
            .attachmentCount=1, .pAttachments=&blend};
        info.stageCount=2;
        info.pStages=ss;
        info.pVertexInputState=&vi;
        info.pColorBlendState=&bs;
        info.layout=layout;
        checkVk(vkCreateGraphicsPipelines(dev,VK_NULL_HANDLE,1,&info,nullptr,&pipeline));
    }
private:
    // The widget must see the actual RGB below it. Send this frame, including scene primitives,
    // before inviting the legacy callback. No wait on untrusted future GPU work here.
    void signalReady(VkQueue queue,VkCommandBuffer cmd) {
        checkVk(vkEndCommandBuffer(cmd));
        VkSubmitInfo s{.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO,.commandBufferCount=1,.pCommandBuffers=&cmd,
            .signalSemaphoreCount=1,.pSignalSemaphores=&ready};
        checkVk(vkQueueSubmit(queue,1,&s,VK_NULL_HANDLE));checkVk(vkQueueWaitIdle(queue));
    }
    void prefill(VkQueue queue,VkCommandPool pool,VkCommandBuffer cmd,VkImage source,VkExtent2D size) {
        constexpr auto ignored=VK_QUEUE_FAMILY_IGNORED;
        constexpr auto color=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        constexpr auto src=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,dst=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        constexpr VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        VkImageMemoryBarrier barriers[]={
            {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,VK_ACCESS_TRANSFER_READ_BIT,
                 color,src,ignored,ignored,source,range},
            {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,seq?VkAccessFlags(VK_ACCESS_SHADER_READ_BIT):0u,VK_ACCESS_TRANSFER_WRITE_BIT,
                 seq?VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL:VK_IMAGE_LAYOUT_UNDEFINED,dst,ignored,ignored,image,range}};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,2,barriers);
        int32_t w=size.width,h=size.height;
        VkImageSubresourceLayers layer{VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        VkImageBlit blit{layer,{{0,0,0},{w,h,1}},layer,{{0,h,0},{w,0,1}}};
        vkCmdBlitImage(cmd,source,src,image,dst,1,&blit,VK_FILTER_NEAREST);
        barriers[0]={VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,VK_ACCESS_TRANSFER_READ_BIT,
            VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,src,color,ignored,ignored,source,range};
        barriers[1]={VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,VK_ACCESS_TRANSFER_WRITE_BIT,0,
            dst,color,family,VK_QUEUE_FAMILY_EXTERNAL,image,range};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
             0,0,nullptr,0,nullptr,2,barriers);
        signalReady(queue,cmd);
        checkVk(vkResetCommandPool(dev,pool,0));
        VkCommandBufferBeginInfo begin{.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
        checkVk(vkBeginCommandBuffer(cmd,&begin));
    }
public:
    static constexpr const char* deviceExtensions[] = {
        VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME, VK_KHR_EXTERNAL_SEMAPHORE_FD_EXTENSION_NAME
    };

    // Takes ownership of the socket before Scene::open. Device identity is provided by the GL driver.
    void connect(int socket) {
        require(!dev, "layer already opened");
        peer.attach(socket);
        require(peer.receive(id,8000)==0, "missing GL display host");
    }
    bool active() const { return peer.active(); }
    bool running() {
        if (active() && !loaded && peer.readable()) {
            Reply ack{};
            if (peer.receive(ack,0)==0 && !ack.sequence && ack.mask==1) loaded=true;
            else {
                std::cerr << "GL display disconnected during loading\n";
                peer.close();
            }
        }
        return active() && loaded;
    }
    uint64_t reply() const { return mask; }
    // Borrow one optional packet through Scene::draw only. Caller owns the contents.
    void frame(std::span<const std::byte> bytes) {
        require(bytes.size()<=maxBytes, "oversized GL layer packet");
        packet=bytes;
    }

    bool matches(VkPhysicalDevice gpu) const {
        if (identity(gpu)!=id) return false;
        uint32_t count=0; checkVk(vkEnumerateDeviceExtensionProperties(gpu,nullptr,&count,nullptr));
        std::vector<VkExtensionProperties> ex(count);
        checkVk(vkEnumerateDeviceExtensionProperties(gpu,nullptr,&count,ex.data()));
        for (auto name : deviceExtensions)
            if (std::none_of(ex.begin(),ex.end(),[&](auto& e){return !strcmp(e.extensionName,name);})) return false;
        VkPhysicalDeviceExternalSemaphoreInfo si{.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_SEMAPHORE_INFO,.handleType=semFD};
        VkExternalSemaphoreProperties sp{VK_STRUCTURE_TYPE_EXTERNAL_SEMAPHORE_PROPERTIES};
        vkGetPhysicalDeviceExternalSemaphoreProperties(gpu,&si,&sp);
        if (!(sp.externalSemaphoreFeatures&VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT)) return false;
        VkPhysicalDeviceExternalImageFormatInfo xi{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_IMAGE_FORMAT_INFO,nullptr,memFD};
        VkPhysicalDeviceImageFormatInfo2 qi{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_IMAGE_FORMAT_INFO_2,&xi,format,VK_IMAGE_TYPE_2D,VK_IMAGE_TILING_OPTIMAL,use,0};
        VkExternalImageFormatProperties xe{VK_STRUCTURE_TYPE_EXTERNAL_IMAGE_FORMAT_PROPERTIES};
        VkImageFormatProperties2 xp{VK_STRUCTURE_TYPE_IMAGE_FORMAT_PROPERTIES_2,&xe};
        return vkGetPhysicalDeviceImageFormatProperties2(gpu,&qi,&xp)==VK_SUCCESS &&
               (xe.externalMemoryProperties.externalMemoryFeatures&VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT);
    }
    void open(VkPhysicalDevice gpu, VkDevice device, uint32_t queueFamily, VkFormat target, VkExtent2D size) {
        dev=device;
        family=queueFamily;
        VkFormatProperties props{};
        vkGetPhysicalDeviceFormatProperties(gpu,target,&props);
        require(props.optimalTilingFeatures&VK_FORMAT_FEATURE_BLIT_SRC_BIT, "scene cannot blit");
        vkGetPhysicalDeviceFormatProperties(gpu,format,&props);
        require(props.optimalTilingFeatures&VK_FORMAT_FEATURE_BLIT_DST_BIT, "GL layer cannot receive blit");
        sendOffer({id,allocate(gpu,size),size.width,size.height});
    }

    void draw(VkQueue queue, VkCommandPool pool, VkCommandBuffer cmd, VkImage source, VkRenderingInfo rendering) {
        prefill(queue,pool,cmd,source,rendering.renderArea.extent);
        mask=0;
        Reply ack{};
        auto bytes=std::exchange(packet,{});
        if (!peer.send(++seq,bytes) || peer.receive(ack,seq==1?3000:250)!=0 || ack.sequence!=seq) {
            // The original scene is intact. Never submit an unsignalled external wait.
            std::cerr << "GL display disconnected at frame " << seq << '\n';
            peer.close();
            return;
        }
        mask=ack.mask;
        constexpr auto read=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        VkImageMemoryBarrier acquire{.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .dstAccessMask=VK_ACCESS_SHADER_READ_BIT, .oldLayout=read, .newLayout=read,
            .srcQueueFamilyIndex=VK_QUEUE_FAMILY_EXTERNAL, .dstQueueFamilyIndex=family,
            .image=image, .subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1}};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                             0,0,nullptr,0,nullptr,1,&acquire);
        auto color=*rendering.pColorAttachments;
        color.loadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        rendering.pColorAttachments=&color;
        vkCmdBeginRendering(cmd,&rendering);
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,1,&set,0,nullptr);
        vkCmdDraw(cmd,3,1,0,0);
        vkCmdEndRendering(cmd);
    }
    void sync(VkSubmitInfo& s) {
        // Preserve the XCB image-availability wait, if present.
        require(s.waitSemaphoreCount<=1 && s.signalSemaphoreCount==0,"unexpected scene submission");
        if (s.waitSemaphoreCount) { waits[0]=s.pWaitSemaphores[0]; stages[0]=s.pWaitDstStageMask[0]; }
        waits[s.waitSemaphoreCount]=painted; stages[s.waitSemaphoreCount]=VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
        ++s.waitSemaphoreCount; s.pWaitSemaphores=waits; s.pWaitDstStageMask=stages;
    }
    ~Layer() { close(); }
    void close() {
        peer.close();
        if (!dev) return;
        vkDestroyPipeline(dev,pipeline,nullptr);
        vkDestroyShaderModule(dev,vert,nullptr); vkDestroyShaderModule(dev,frag,nullptr);
        vkDestroyPipelineLayout(dev,layout,nullptr);
        vkDestroyDescriptorPool(dev,descriptors,nullptr); vkDestroyDescriptorSetLayout(dev,desc,nullptr);
        vkDestroySampler(dev,sampler,nullptr);
        vkDestroySemaphore(dev,ready,nullptr); vkDestroySemaphore(dev,painted,nullptr);
        vkDestroyImageView(dev,view,nullptr); vkDestroyImage(dev,image,nullptr); vkFreeMemory(dev,memory,nullptr);
        dev={};
    }
};
}
