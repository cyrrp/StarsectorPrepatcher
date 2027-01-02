#pragma once
#include "panel_pipeline.hpp"

namespace ui {
// All private targets store texel row 0 at GL y=0. Only the on-screen color
// image is top-down. A negative viewport height accounts for this difference.
struct PanelSurfaces : PanelPipelines {
    static constexpr auto color=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    static constexpr auto tests=VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
    static constexpr auto sampled=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    static constexpr auto readWrite=VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    static constexpr auto testAccess=VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT|VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
    static constexpr auto output=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    static constexpr auto testStages=VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT|VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    static constexpr auto shading=VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_VERTEX_SHADER_BIT;
    static constexpr auto transfer=VK_PIPELINE_STAGE_TRANSFER_BIT;

    template<size_t N>
    static void change(VkCommandBuffer cmd,VkPipelineStageFlags src,VkPipelineStageFlags dst,
                       const VkImageMemoryBarrier (&changes)[N]) {
        vkCmdPipelineBarrier(cmd,src,dst,0,0,nullptr,0,nullptr,N,changes);
    }

    struct Mask {
        Texture z;
        bool used{},initialized{};
    };
    std::unordered_map<uint64_t,Mask> masks;

    void clearMasks() {
        for (auto& [id,m]:masks) m.z.release(dev);
        masks.clear();
    }
    template<class Scene>
    void prepareMasks(Scene& scene,const Canvas& canvas) {
        for (auto& [id,m]:masks) m.initialized=m.used=false;
        for (auto& op:canvas.surfaces) if (!op.destination && op.source) {
            auto& m=masks[op.source];
            m.used=true;
            auto& t=images.at(op.source);
            if (t.width!=m.z.width || t.height!=m.z.height) {
                m.z.release(dev);
                m.z.create(scene,t.width,t.height,VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,1,depth,&heap);
            }
        }
        std::erase_if(masks,[&](auto& it) {
            if (it.second.used) return false;
            it.second.z.release(dev);
            return true;
        });
    }

    void blit(VkCommandBuffer cmd,VkImage screen,VkExtent2D extent,Surface op) {
        auto [src,dst,x,y,w,h,dx,dy]=op;
        VkImage source=src?images.at(src).image:screen;
        VkImage destination=images.at(dst).image;
        int width=src?images.at(src).width:int(extent.width);
        int height=src?images.at(src).height:int(extent.height);
        auto boundary=[](int origin,int amount,int limit) {
            return int(std::clamp<int64_t>(int64_t(origin)+amount,0,limit));
        };
        int l=boundary(x,0,width),r=boundary(x,w,width),b=boundary(y,0,height),t=boundary(y,h,height);
        if (l>=r || b>=t) return;
        dx+=l-x;dy+=b-y;
        auto initial=src?sampled:color;
        VkAccessFlags access=src?VkAccessFlags(VK_ACCESS_SHADER_READ_BIT):VkAccessFlags(readWrite);
        constexpr auto from=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,to=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        const VkImageMemoryBarrier before[]{
            barrier(source,initial,from,access,VK_ACCESS_TRANSFER_READ_BIT,baseColor),
            barrier(destination,sampled,to,VK_ACCESS_SHADER_READ_BIT,VK_ACCESS_TRANSFER_WRITE_BIT,baseColor)};
        change(cmd,output|shading,transfer,before);
        constexpr VkImageSubresourceLayers layer{VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        VkImageBlit area{layer,{{l,src?b:height-b,0},{r,src?t:height-t,1}},
                         layer,{{dx,dy,0},{dx+(r-l),dy+(t-b),1}}};
        vkCmdBlitImage(cmd,source,from,destination,to,1,&area,VK_FILTER_NEAREST);
        const VkImageMemoryBarrier after[]{
            barrier(source,from,initial,VK_ACCESS_TRANSFER_READ_BIT,access,baseColor),
            barrier(destination,to,sampled,VK_ACCESS_TRANSFER_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT,baseColor)};
        change(cmd,transfer,shading|output,after);
    }

    void switchPass(VkCommandBuffer cmd,VkImage screen,VkRenderingInfo& pass,
                    VkRenderingAttachmentInfo& dst,VkRenderingAttachmentInfo& mask,
                    VkExtent2D full,VkImageView view,VkImageView stencil,
                    uint64_t& current,const Surface& op) {
        vkCmdEndRendering(cmd);
        if (current) {
            auto& z=masks.at(current).z;
            const VkImageMemoryBarrier done[]{
                barrier(images.at(current).image,color,sampled,readWrite,VK_ACCESS_SHADER_READ_BIT,baseColor),
                barrier(z.image,tests,tests,testAccess,testAccess,depthStencil)};
            change(cmd,output|testStages,shading|testStages,done);
        } else {
            const VkMemoryBarrier access{VK_STRUCTURE_TYPE_MEMORY_BARRIER,nullptr,readWrite|testAccess,readWrite|testAccess};
            vkCmdPipelineBarrier(cmd,output|testStages,output|testStages,0,1,&access,0,nullptr,0,nullptr);
        }
        if (op.destination) blit(cmd,screen,full,op);
        else current=op.source;
        if (current) {
            auto& target=images.at(current);
            auto& m=masks.at(current);
            auto ready=barrier(target.image,sampled,color,VK_ACCESS_SHADER_READ_BIT,readWrite,baseColor);
            if (!m.initialized) {
                const VkImageMemoryBarrier init[]{ready,
                    barrier(m.z.image,VK_IMAGE_LAYOUT_UNDEFINED,tests,0,testAccess,depthStencil)};
                change(cmd,shading|testStages,output|testStages,init);
                mask.loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR;
                m.initialized=true;
            } else change(cmd,shading,output,{ready});
            dst.imageView=target.view;
            mask.imageView=m.z.view;
            pass.renderArea.extent={unsigned(target.width),unsigned(target.height)};
        } else {
            dst.imageView=view;
            mask.imageView=stencil;
            pass.renderArea.extent=full;
        }
        vkCmdBeginRendering(cmd,&pass);
        mask.loadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
    }
};
} // namespace ui
