#pragma once
#include "gl_overlay.hpp"
#include <cstring>
#include <cmath>

namespace glbridge {
// Distort the finished world layer before rendering screen-space annotations and the HUD.
class WarpPass : private Composite {
    static constexpr size_t bytes=1024*640*4;
    VkBuffer field{};
    VkDeviceMemory upload{};
    void* cpu{};
public:
    // The distortion field stays at GL resolution. Only the sampled world copy follows the window.
    template<class Scene>
    void resize(Scene& scene) {
        if (!dev) return;
        releaseImage(dev,image,memory,view);
        auto size=scene.renderExtent;
        scene.makeImage({size.width,size.height,1},VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT,
                        image,memory,view,scene.outputFormat);
        if (!set) return;
        VkDescriptorImageInfo im{sampler,view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet write{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,nullptr,set,0,0,1,
                                   VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,&im,nullptr,nullptr};
        vkUpdateDescriptorSets(dev,1,&write,0,nullptr);
    }
    template<class Scene,class Path>
    void open(Scene& scene,const Path& dir,VkGraphicsPipelineCreateInfo info) {
        dev=scene.device;
        resize(scene);
        scene.buffer(field,upload,bytes+4,VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        checkVk(vkMapMemory(dev,upload,0,VK_WHOLE_SIZE,0,&cpu));
        scene.shader(dir/"gl_layer.vert.spv",vert);
        scene.shader(dir/"warp.frag.spv",frag);
        graphics(info,field);
    }
    // Called after the previous frame fence. No access to stale field bytes on empty frames.
    bool draw(VkCommandBuffer cmd,VkImage source,VkRenderingInfo rendering,
              float scale,std::span<const std::byte> rgba) {
        if (!scale) return false;
        if (!cpu || rgba.size()!=bytes || !std::isfinite(scale) || scale<0)
            throw std::runtime_error("Invalid distortion field");
        std::memcpy(cpu,&scale,4);
        std::memcpy(static_cast<std::byte*>(cpu)+4,rgba.data(),bytes);
        vkCmdEndRendering(cmd);
        constexpr auto ignored=VK_QUEUE_FAMILY_IGNORED;
        constexpr auto color=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        constexpr auto src=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, dst=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        constexpr auto attach=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        constexpr VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        VkImageMemoryBarrier barriers[]={
            {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                VK_ACCESS_TRANSFER_READ_BIT,color,src,ignored,ignored,source,range},
            {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,0,VK_ACCESS_TRANSFER_WRITE_BIT,
                VK_IMAGE_LAYOUT_UNDEFINED,dst,ignored,ignored,image,range}};
        vkCmdPipelineBarrier(cmd,attach,VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,2,barriers);
        constexpr VkImageSubresourceLayers layer{VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        auto size=rendering.renderArea.extent;
        VkImageCopy copy{layer,{},layer,{},{size.width,size.height,1}};
        vkCmdCopyImage(cmd,source,src,image,dst,1,&copy);
        VkImageMemoryBarrier ready[]={
            {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,VK_ACCESS_TRANSFER_READ_BIT,
                VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,src,color,ignored,ignored,source,range},
            {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,VK_ACCESS_TRANSFER_WRITE_BIT,
                VK_ACCESS_SHADER_READ_BIT,dst,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,ignored,ignored,image,range}};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,attach|VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                             0,0,nullptr,0,nullptr,2,ready);
        compose(cmd,rendering,true);
        return true;
    }
    void close() {
        if (!dev) return;
        if (cpu) vkUnmapMemory(dev,upload);
        vkDestroyBuffer(dev,field,nullptr);
        vkFreeMemory(dev,upload,nullptr);
        release();
    }
};
}
