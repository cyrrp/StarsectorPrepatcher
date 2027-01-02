#pragma once
#include "panel_frames.hpp"
#include "panel_surfaces.hpp"
#include "warp.hpp"

namespace ui {
struct Panels : PanelSurfaces, PanelFrames {
    WarpPass warp;
    Texture copy,z;
    MappedBuffer mesh;
    bool prepared{};

    void releaseTargets() {
        copy.release(dev);
        z.release(dev);
        clearMasks();
    }
    template<class Scene>
    void resize(Scene& scene) {
        releaseTargets();
        auto [w,h]=scene.renderExtent;
        z.create(scene,w,h,VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,1,depth);
        warp.resize(scene);
    }
    template<class Scene>
    void open(Scene& scene,const std::filesystem::path& dir,VkGraphicsPipelineCreateInfo info,
              const std::filesystem::path& frames) {
        openPipelines(scene,dir);
        warp.open(scene,dir,info,frames);
        resize(scene);
    }
    void reset() {
        copy.release(dev);
        clearMasks();
        resetPrograms();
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

    // Only glCopyPixels needs a snapshot. All following primitives keep the
    // original colors, depth and stencil, including those outside the copy.
    template<class Scene>
    void snapshot(Scene& scene,VkCommandBuffer cmd,VkImage source,VkRenderingInfo& pass) {
        vkCmdEndRendering(cmd);
        auto [w,h]=pass.renderArea.extent;
        if (!copy.image) copy.create(scene,w,h,VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT,
                                     1,scene.outputFormat);
        const VkImageMemoryBarrier before[]{
            barrier(source,color,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,readWrite,VK_ACCESS_TRANSFER_READ_BIT,baseColor),
            barrier(copy.image,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,0,
                    VK_ACCESS_TRANSFER_WRITE_BIT,baseColor)};
        change(cmd,output|shading,transfer,before);
        constexpr VkImageSubresourceLayers layer{VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        VkImageCopy area{layer,{},layer,{},{w,h,1}};
        vkCmdCopyImage(cmd,source,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                       copy.image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,1,&area);
        const VkImageMemoryBarrier after[]{
            barrier(source,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,color,VK_ACCESS_TRANSFER_READ_BIT,readWrite,baseColor),
            barrier(copy.image,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,sampled,VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_ACCESS_SHADER_READ_BIT,baseColor),
            barrier(z.image,tests,tests,testAccess,testAccess,depthStencil)};
        change(cmd,transfer|testStages,output|shading|testStages,after);
        vkCmdBeginRendering(cmd,&pass);
    }

    template<class Scene>
    void primitives(Scene& scene,VkCommandBuffer cmd,VkImage source,VkRenderingInfo& pass,
                    VkRenderingAttachmentInfo& dst,VkRenderingAttachmentInfo& mask) {
        uint64_t current=0;
        auto screen=pass.renderArea.extent;
        auto view=dst.imageView;
        const Style* lastDraw=nullptr;
        VkViewport last{};
        std::array<VkDescriptorSet,3> bound{};
        VkBuffer buffers[]={mesh.handle,mesh.handle};
        VkDeviceSize offsets[]={0,canvas.vertices.size()*sizeof(Vertex)};
        vkCmdBindVertexBuffers(cmd,0,2,buffers,offsets);
        vkCmdBindIndexBuffer(cmd,mesh.handle,offsets[1]+canvas.shaderVertices.size()*sizeof(ShaderVertex),VK_INDEX_TYPE_UINT32);
        for(auto& d:canvas.draws) {
            if (d.command) {
                switchPass(cmd,source,pass,dst,mask,screen,view,z.view,current,canvas.surfaces.at(d.command-1));
                lastDraw=nullptr;
                bound={};
                continue;
            }
            auto full=pass.renderArea.extent;
            auto& style=d.style;
            auto [x,y,w,h]=style.scissor;
            if (!d.count || w<=0 || h<=0) continue;
            if (style.shader.effect==5) snapshot(scene,cmd,source,pass);
            unsigned user=style.pipeline.program;
            if (!lastDraw || lastDraw->pipeline!=style.pipeline) {
                auto key=style.pipeline;
                key.target=current!=0;
                auto handle=pipeline(key,user?&canvas.programs.at(user-1):nullptr);
                if (!handle) continue;
                vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,handle);
            }
            auto [vx,vy,vw,vh]=style.viewport;
            VkViewport vp=vw==0 ? VkViewport{0,0,float(full.width),float(full.height),0,1}
                : VkViewport{float(vx),float(full.height)-float(vh)-float(vy),float(vw),float(vh),
                             style.nearValue,style.farValue};
            if (current) { vp.y=float(full.height)-vp.y;vp.height=-vp.height; }
            if (vp.x!=last.x || vp.y!=last.y || vp.width!=last.width || vp.height!=last.height
                    || vp.minDepth!=last.minDepth || vp.maxDepth!=last.maxDepth) {
                vkCmdSetViewport(cmd,0,1,&vp);
                last=vp;
            }
            if (!lastDraw || lastDraw->scissor!=style.scissor) {
                VkRect2D rect{{x,current?y:int(full.height)-h-y},{uint32_t(w),uint32_t(h)}};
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
            if (user) {
                bindProgram(cmd,style.parameters);
                vkCmdDrawIndexed(cmd,d.count,1,d.start,0,0);
                bound={};
                lastDraw=&style;
                continue;
            }
            if (lastDraw && lastDraw->pipeline.program) lastDraw=nullptr;
            if (!lastDraw || lastDraw->shader!=style.shader)
                vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof(Shader),&style.shader);
            auto sets=bound;
            for(int i=0;i<units;i++) {
                auto& b=style.textures[i];
                if (lastDraw && b==lastDraw->textures[i]) continue;
                auto& t=b.image==UINT64_MAX?copy:images.at(b.image);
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
        preparePrograms(scene,canvas);
        prepareMasks(scene,canvas);
        auto vb=canvas.vertices.size()*sizeof(Vertex),ib=canvas.indices.size()*sizeof(uint32_t);
        auto sb=canvas.shaderVertices.size()*sizeof(ShaderVertex);
        mesh.ensure(scene,vb+sb+ib,VK_BUFFER_USAGE_VERTEX_BUFFER_BIT|VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
        auto dest=static_cast<std::byte*>(mesh.data);
        if (vb) std::memcpy(dest,canvas.vertices.data(),vb);
        if (sb) std::memcpy(dest+vb,canvas.shaderVertices.data(),sb);
        if (ib) std::memcpy(dest+vb+sb,canvas.indices.data(),ib);

        const VkImageMemoryBarrier init[]{
            barrier(source,color,color,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,readWrite,baseColor),
            barrier(z.image,VK_IMAGE_LAYOUT_UNDEFINED,tests,0,testAccess,depthStencil)};
        change(cmd,output|testStages,output|testStages,init);
        VkRenderingAttachmentInfo dst=*rendering.pColorAttachments;
        dst.loadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
        rendering.pColorAttachments=&dst;
        VkRenderingAttachmentInfo mask{.sType=VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO,.imageView=z.view,
            .imageLayout=tests,.loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR,.storeOp=VK_ATTACHMENT_STORE_OP_STORE,
            .clearValue={.depthStencil={1,0}}};
        rendering.pDepthAttachment=rendering.pStencilAttachment=&mask;
        vkCmdBeginRendering(cmd,&rendering);
        mask.loadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
        primitives(scene,cmd,source,rendering,dst,mask);
        vkCmdEndRendering(cmd);
    }
};
} // namespace ui
