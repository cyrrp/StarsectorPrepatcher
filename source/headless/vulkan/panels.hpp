#pragma once
#include "panel_frames.hpp"
#include "panel_pipeline.hpp"
#include "warp.hpp"

namespace ui {
// Render against both ends of the destination-color range. The difference
// between these attachments is the amount of the world showing through.
struct Panels : PanelPipelines, PanelFrames {
    WarpPass warp;
    Texture targets[2], copies[2], z;
    MappedBuffer mesh;
    bool prepared{};

    void releaseTargets() {
        for(auto& t:targets) t.release(dev);
        for(auto& t:copies) t.release(dev);
        z.release(dev);
    }
    template<class Scene>
    void resize(Scene& scene) {
        releaseTargets();
        auto [w,h]=scene.renderExtent;
        for(auto& t:targets) t.create(scene,w,h,VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|
                                      VK_IMAGE_USAGE_TRANSFER_SRC_BIT|VK_IMAGE_USAGE_SAMPLED_BIT);
        z.create(scene,w,h,VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,1,depth);
        warp.resize(scene);
    }
    template<class Scene>
    void open(Scene& scene,const std::filesystem::path& dir,VkGraphicsPipelineCreateInfo info,
              const std::filesystem::path& frames) {
        openPipelines(scene,dir,info);
        warp.open(scene,dir,info,frames);
        resize(scene);
    }
    void reset() {
        resetImages();
        canvas={};
        rates={};
        prepared=false;
    }
    void close() {
        if (!dev) return;
        warp.close();
        releaseTargets();
        mesh.release(dev);
        closePipelines();
    }

    static constexpr auto color=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    static constexpr auto tests=VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
    static constexpr auto sampled=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    static constexpr auto readWrite=VK_ACCESS_COLOR_ATTACHMENT_READ_BIT|VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    static constexpr auto testAccess=VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT|VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
    static constexpr auto output=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    static constexpr auto testStages=VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT|VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
    static constexpr auto fragment=VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
    static constexpr auto transfer=VK_PIPELINE_STAGE_TRANSFER_BIT;

    template<size_t N>
    static void change(VkCommandBuffer cmd,VkPipelineStageFlags src,VkPipelineStageFlags dst,
                       const VkImageMemoryBarrier (&changes)[N]) {
        vkCmdPipelineBarrier(cmd,src,dst,0,0,nullptr,0,nullptr,N,changes);
    }

    // Only glCopyPixels needs a snapshot. All following primitives keep the
    // original colors, depth and stencil, including those outside the copy.
    template<class Scene>
    void snapshot(Scene& scene,VkCommandBuffer cmd,VkRenderingInfo& pass) {
        vkCmdEndRendering(cmd);
        auto [w,h]=pass.renderArea.extent;
        VkImageMemoryBarrier before[4], after[5];
        for(int i=0;i<2;i++) {
            if (!copies[i].image) copies[i].create(scene,w,h,VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT);
            auto src=targets[i].image, dst=copies[i].image;
            before[i]=barrier(src,color,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,readWrite,VK_ACCESS_TRANSFER_READ_BIT,baseColor);
            before[i+2]=barrier(dst,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,0,
                                VK_ACCESS_TRANSFER_WRITE_BIT,baseColor);
            after[i]=barrier(src,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,color,VK_ACCESS_TRANSFER_READ_BIT,readWrite,baseColor);
            after[i+2]=barrier(dst,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,sampled,VK_ACCESS_TRANSFER_WRITE_BIT,
                               VK_ACCESS_SHADER_READ_BIT,baseColor);
        }
        change(cmd,output|fragment,transfer,before);
        constexpr VkImageSubresourceLayers layer{VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        VkImageCopy area{layer,{},layer,{},{w,h,1}};
        for(int i=0;i<2;i++) vkCmdCopyImage(cmd,targets[i].image,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                                           copies[i].image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&area);
        after[4]=barrier(z.image,tests,tests,testAccess,testAccess,depthStencil);
        change(cmd,transfer|testStages,output|fragment|testStages,after);
        vkCmdBeginRendering(cmd,&pass);
    }

    template<class Scene>
    void primitives(Scene& scene,VkCommandBuffer cmd,VkRenderingInfo& pass) {
        const Style* lastDraw=nullptr;
        auto full=pass.renderArea.extent;
        VkViewport last{};
        std::array<VkDescriptorSet,3> bound{};
        VkDeviceSize first=0;
        vkCmdBindVertexBuffers(cmd,0,1,&mesh.handle,&first);
        vkCmdBindIndexBuffer(cmd,mesh.handle,canvas.vertices.size()*sizeof(Vertex),VK_INDEX_TYPE_UINT32);
        for(auto& d:canvas.draws) {
            auto& style=d.style;
            auto [x,y,w,h]=style.scissor;
            if (!d.count || w<=0 || h<=0) continue;
            if (style.shader.effect==5) snapshot(scene,cmd,pass);
            if (!lastDraw || lastDraw->pipeline!=style.pipeline)
                vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline(style.pipeline));
            auto [vx,vy,vw,vh]=style.viewport;
            VkViewport vp=vw==0 ? VkViewport{0,0,float(full.width),float(full.height),0,1}
                : VkViewport{float(vx),float(full.height)-float(vh)-float(vy),float(vw),float(vh),
                             style.nearValue,style.farValue};
            if (vp.x!=last.x || vp.y!=last.y || vp.width!=last.width || vp.height!=last.height
                    || vp.minDepth!=last.minDepth || vp.maxDepth!=last.maxDepth) {
                vkCmdSetViewport(cmd,0,1,&vp);
                last=vp;
            }
            if (!lastDraw || lastDraw->scissor!=style.scissor) {
                VkRect2D rect{{x,canvas.height-h-y},{uint32_t(w),uint32_t(h)}};
                vkCmdSetScissor(cmd,0,1,&rect);
            }
            if (!lastDraw || lastDraw->blendColor!=style.blendColor) {
                Vec c=style.blendColor;
                float factors[]{c.x,c.y,c.z,c.w};
                vkCmdSetBlendConstants(cmd,factors);
            }
            if (!lastDraw || lastDraw->depthBias!=style.depthBias || lastDraw->depthSlope!=style.depthSlope)
                vkCmdSetDepthBias(cmd,style.depthBias,0,style.depthSlope);
            if (style.pipeline.stencilOn) for(int face=0;face<2;face++) {
                if (lastDraw && lastDraw->pipeline.stencilOn && lastDraw->tests[face]==style.tests[face]) continue;
                auto flag=face?VK_STENCIL_FACE_BACK_BIT:VK_STENCIL_FACE_FRONT_BIT;
                auto& f=style.tests[face];
                vkCmdSetStencilCompareMask(cmd,flag,f.mask);
                vkCmdSetStencilWriteMask(cmd,flag,f.write);
                vkCmdSetStencilReference(cmd,flag,f.ref);
            }
            if (!lastDraw || lastDraw->shader!=style.shader)
                vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof(Shader),&style.shader);
            auto sets=bound;
            for(int i=0;i<units;i++) {
                auto& b=style.textures[i];
                if (lastDraw && b==lastDraw->textures[i]) continue;
                auto& t=style.shader.effect==5?copies[i]:images.at(b.image);
                sets[i]=bind(t,b.sampler);
            }
            if (!lastDraw || lastDraw->stipple!=style.stipple)
                sets[2]=bind(images.at(style.stipple),{});
            if (sets!=bound) {
                vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,sets.size(),sets.data(),0,nullptr);
                bound=sets;
            }
            vkCmdDrawIndexed(cmd,d.count,1,d.start,0,0);
            lastDraw=&style;
        }
    }

    template<class Scene>
    void draw(Scene& scene,VkCommandBuffer cmd,VkImage source,VkRenderingInfo rendering) {
        prepared=false;
        if (canvas.indices.empty()) return;
        auto [w,h]=rendering.renderArea.extent;
        if (w!=uint32_t(canvas.width) || h!=uint32_t(canvas.height))
            throw std::runtime_error("Mismatched RC10 panel and window dimensions");
        prepareImages(scene,cmd,canvas);
        auto vb=canvas.vertices.size()*sizeof(Vertex),ib=canvas.indices.size()*sizeof(uint32_t);
        mesh.ensure(scene,vb+ib,VK_BUFFER_USAGE_VERTEX_BUFFER_BIT|VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
        std::memcpy(mesh.data,canvas.vertices.data(),vb);
        std::memcpy(static_cast<std::byte*>(mesh.data)+vb,canvas.indices.data(),ib);

        const VkImageMemoryBarrier init[]{
            barrier(targets[0].image,VK_IMAGE_LAYOUT_UNDEFINED,color,0,readWrite,baseColor),
            barrier(targets[1].image,VK_IMAGE_LAYOUT_UNDEFINED,color,0,readWrite,baseColor),
            barrier(z.image,VK_IMAGE_LAYOUT_UNDEFINED,tests,0,testAccess,depthStencil)};
        change(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,output|testStages,init);
        VkRenderingAttachmentInfo colors[2];
        for(int i=0;i<2;i++) {
            float v=float(i);
            colors[i]={.sType=VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO,.imageView=targets[i].view,
                .imageLayout=color,.loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR,.storeOp=VK_ATTACHMENT_STORE_OP_STORE,
                .clearValue={.color={{v,v,v,0}}}};
        }
        VkRenderingAttachmentInfo mask{.sType=VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO,.imageView=z.view,
            .imageLayout=tests,.loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR,.storeOp=VK_ATTACHMENT_STORE_OP_STORE,
            .clearValue={.depthStencil={1,0}}};
        VkRenderingInfo pass{.sType=VK_STRUCTURE_TYPE_RENDERING_INFO,.renderArea=rendering.renderArea,.layerCount=1,
            .colorAttachmentCount=2,.pColorAttachments=colors,.pDepthAttachment=&mask,.pStencilAttachment=&mask};
        VkViewport viewport{0,0,float(w),float(h),0,1};
        vkCmdBeginRendering(cmd,&pass);
        colors[0].loadOp=colors[1].loadOp=mask.loadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
        primitives(scene,cmd,pass);
        vkCmdEndRendering(cmd);

        const VkImageMemoryBarrier finish[]{
            barrier(targets[0].image,color,sampled,readWrite,VK_ACCESS_SHADER_READ_BIT,baseColor),
            barrier(targets[1].image,color,sampled,readWrite,VK_ACCESS_SHADER_READ_BIT,baseColor),
            barrier(source,color,color,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,readWrite,baseColor)};
        change(cmd,output,fragment|output,finish);
        VkRenderingAttachmentInfo dst=*rendering.pColorAttachments;
        dst.loadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
        rendering.pColorAttachments=&dst;
        vkCmdBeginRendering(cmd,&rendering);
        vkCmdSetViewport(cmd,0,1,&viewport);
        vkCmdSetScissor(cmd,0,1,&rendering.renderArea);
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,composite);
        VkDescriptorSet sets[]{bind(targets[0],{}),bind(targets[1],{})};
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,2,sets,0,nullptr);
        vkCmdDraw(cmd,3,1,0,0);
        vkCmdEndRendering(cmd);
    }
};
} // namespace ui
