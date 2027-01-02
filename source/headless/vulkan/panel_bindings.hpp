#pragma once
#include "panel_device.hpp"

namespace ui {
// All translated programs share this descriptor layout. A fence separates
// successive preparations. The fixed-function player allocates no uniform blocks.
class ShaderBindings: public Textures {
protected:
    VkDescriptorSetLayout programSet{};
    VkPipelineLayout programLayout{};
    VkDescriptorPool programPool{};
    uint32_t capacity{};
    size_t alignment{};
    MappedBuffer uniforms;
    std::vector<VkDescriptorSet> sets;

    void openPrograms(VkPhysicalDevice gpu) {
        VkPhysicalDeviceProperties props;
        vkGetPhysicalDeviceProperties(gpu,&props);
        alignment=props.limits.minUniformBufferOffsetAlignment;
        constexpr auto both=VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_FRAGMENT_BIT;
        VkDescriptorSetLayoutBinding bindings[shaderUnits+1]{{0,VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,1,both}};
        for (unsigned i=1;i<=shaderUnits;++i) bindings[i]={i,combined,1,both};
        VkDescriptorSetLayoutCreateInfo di{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,nullptr,0,
                                            std::size(bindings),bindings};
        checkVk(vkCreateDescriptorSetLayout(dev,&di,nullptr,&programSet));
        VkPipelineLayoutCreateInfo li{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,nullptr,0,1,&programSet};
        checkVk(vkCreatePipelineLayout(dev,&li,nullptr,&programLayout));
    }
    void closePrograms() {
        vkDestroyDescriptorPool(dev,programPool,nullptr);
        uniforms.release(dev);
        vkDestroyPipelineLayout(dev,programLayout,nullptr);
        vkDestroyDescriptorSetLayout(dev,programSet,nullptr);
    }

    template<class Scene>
    void preparePrograms(Scene& scene,const Canvas& canvas) {
        uint32_t n=uint32_t(canvas.parameters.size());
        if (!n) return;
        if (n>capacity) {
            vkDestroyDescriptorPool(dev,std::exchange(programPool,{}),nullptr);
            capacity=std::bit_ceil(n);
            VkDescriptorPoolSize sizes[]={{VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,capacity},{combined,capacity*shaderUnits}};
            VkDescriptorPoolCreateInfo pool{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,nullptr,0,
                                              capacity,std::size(sizes),sizes};
            checkVk(vkCreateDescriptorPool(dev,&pool,nullptr,&programPool));
            sets.resize(capacity);
            std::vector<VkDescriptorSetLayout> layouts(capacity,programSet);
            VkDescriptorSetAllocateInfo alloc{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,nullptr,
                                               programPool,capacity,layouts.data()};
            checkVk(vkAllocateDescriptorSets(dev,&alloc,sets.data()));
        }
        auto size=[&](auto& p) { return (p.block.size()+alignment-1)&~(alignment-1); };
        size_t bytes{};
        for (auto& p:canvas.parameters) bytes+=size(p);
        uniforms.ensure(scene,bytes,VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        size_t offset{};
        for (unsigned i=0;i<n;++i) {
            auto& p=canvas.parameters[i];
            std::memcpy(static_cast<std::byte*>(uniforms.data)+offset,p.block.data(),p.block.size());
            VkDescriptorBufferInfo buf{uniforms.handle,offset,p.block.size()};
            offset+=size(p);
            VkDescriptorImageInfo views[shaderUnits];
            for (int j=0;j<shaderUnits;++j) {
                auto& b=p.images[j];
                views[j]=sampledView(images.at(b.image),b.sampler);
            }
            // The identical consecutive sampler bindings can be written together.
            VkWriteDescriptorSet writes[]{
                {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,nullptr,sets[i],0,0,1,VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,nullptr,&buf},
                {VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,nullptr,sets[i],1,0,shaderUnits,combined,views}};
            vkUpdateDescriptorSets(dev,2,writes,0,nullptr);
        }
    }

    void bindProgram(VkCommandBuffer cmd,unsigned index) {
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,programLayout,0,1,&sets.at(index),0,nullptr);
    }
};
} // namespace ui
