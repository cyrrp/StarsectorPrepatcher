#pragma once
#include "panel_bindings.hpp"
#include <iostream>
#include <filesystem>

namespace ui {
class PanelPipelines: public ShaderBindings {
protected:
    VkFormat attachment{},depth{};
    VkPipelineLayout layout{};
    VkShaderModule vert{},frag{};
    VkPipelineCache cache{};
    std::map<Pipeline,VkPipeline> pipelines;
    bool logic{};

    static VkBlendFactor factor(int mode) {
        switch(mode) {
        case 0: return VK_BLEND_FACTOR_ZERO;
        case 1: return VK_BLEND_FACTOR_ONE;
        case 0x300: return VK_BLEND_FACTOR_SRC_COLOR;
        case 0x301: return VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
        case 0x302: return VK_BLEND_FACTOR_SRC_ALPHA;
        case 0x303: return VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        case 0x304: return VK_BLEND_FACTOR_DST_ALPHA;
        case 0x305: return VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
        case 0x306: return VK_BLEND_FACTOR_DST_COLOR;
        case 0x307: return VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
        case 0x308: return VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
        case 0x8001: return VK_BLEND_FACTOR_CONSTANT_COLOR;
        case 0x8002: return VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_COLOR;
        case 0x8003: return VK_BLEND_FACTOR_CONSTANT_ALPHA;
        case 0x8004: return VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_ALPHA;
        default: throw std::runtime_error("Unknown panel blend factor");
        }
    }
    static VkBlendOp equation(int mode) {
        switch(mode) {
        case 0x8006: return VK_BLEND_OP_ADD;
        case 0x8007: return VK_BLEND_OP_MIN;
        case 0x8008: return VK_BLEND_OP_MAX;
        case 0x800a: return VK_BLEND_OP_SUBTRACT;
        case 0x800b: return VK_BLEND_OP_REVERSE_SUBTRACT;
        default: throw std::runtime_error("Unknown panel blend equation");
        }
    }
    static VkStencilOp operation(int mode) {
        switch(mode) {
        case 0: return VK_STENCIL_OP_ZERO;
        case 0x1e00: return VK_STENCIL_OP_KEEP;
        case 0x1e01: return VK_STENCIL_OP_REPLACE;
        case 0x1e02: return VK_STENCIL_OP_INCREMENT_AND_CLAMP;
        case 0x1e03: return VK_STENCIL_OP_DECREMENT_AND_CLAMP;
        case 0x150a: return VK_STENCIL_OP_INVERT;
        case 0x8507: return VK_STENCIL_OP_INCREMENT_AND_WRAP;
        case 0x8508: return VK_STENCIL_OP_DECREMENT_AND_WRAP;
        default: throw std::runtime_error("Unknown panel stencil operation");
        }
    }
    static VkCompareOp compare(int f) {
        if (f<0x200 || f>0x207) throw std::runtime_error("Unknown panel comparison");
        return VkCompareOp(f-0x200);
    }
    static VkStencilOpState face(Test t) {
        return {operation(t.fail),operation(t.pass),operation(t.depthFail),compare(t.function)};
    }

    void resetPrograms() {
        std::erase_if(pipelines,[&](auto& entry) {
            if (!entry.first.program) return false;
            vkDestroyPipeline(dev,entry.second,nullptr);
            return true;
        });
    }

    VkPipeline pipeline(const Pipeline& key,const glsl::Program* code=nullptr) {
        auto [it,created]=pipelines.try_emplace(key);
        if (!created) return it->second;
        VkPipelineShaderStageCreateInfo stages[]={
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_VERTEX_BIT,vert,"main"},
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_FRAGMENT_BIT,frag,"main"}};
        auto fail=[&](VkResult result) -> VkPipeline {
            if (!code || result==VK_ERROR_DEVICE_LOST || result==VK_ERROR_OUT_OF_DEVICE_MEMORY
                    || result==VK_ERROR_OUT_OF_HOST_MEMORY) checkVk(result);
            std::cerr<<"[Vulkan] Skipping GLSL pipeline "<<key.program<<": "<<result<<"\n";
            return {};
        };
        if (code) {
            auto module=[&](auto& words,VkShaderModule& handle) {
                VkShaderModuleCreateInfo info{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,nullptr,0,
                                              4*words.size(),words.data()};
                return vkCreateShaderModule(dev,&info,nullptr,&handle);
            };
            auto result=module(code->vert,stages[0].module);
            if (result!=VK_SUCCESS) return fail(result);
            result=module(code->frag,stages[1].module);
            if (result!=VK_SUCCESS) {
                vkDestroyShaderModule(dev,stages[0].module,nullptr);
                return fail(result);
            }
        }
        VkVertexInputBindingDescription binding{code?1u:0u,code?uint32_t(sizeof(ShaderVertex)):uint32_t(sizeof(Vertex)),
                                                VK_VERTEX_INPUT_RATE_VERTEX};
        static_assert(sizeof(Vertex)==5*sizeof(Vec) && sizeof(Vec)==16);
        static_assert(offsetof(ShaderVertex,id)==glsl::vertexId*sizeof(Vec));
        VkVertexInputAttributeDescription attributes[glsl::vertexId+1];
        uint32_t count=0;
        for (unsigned i=0;i<glsl::vertexId;++i) if (code?(code->attributes&(1u<<i)):i<5)
            attributes[count++]={i,binding.binding,VK_FORMAT_R32G32B32A32_SFLOAT,i*16};
        if (code && (code->attributes&(1u<<glsl::vertexId)))
            attributes[count++]={glsl::vertexId,1,VK_FORMAT_R32_SINT,offsetof(ShaderVertex,id)};
        VkPipelineVertexInputStateCreateInfo vertices{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO,
            nullptr,0,1,&binding,count,attributes};
        VkPipelineInputAssemblyStateCreateInfo assembly{.sType=VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO,
            .topology=key.vertices==1?VK_PRIMITIVE_TOPOLOGY_POINT_LIST:key.vertices==2?
                VK_PRIMITIVE_TOPOLOGY_LINE_LIST:VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST};
        VkPipelineViewportStateCreateInfo viewport{.sType=VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO,
            .viewportCount=1,.scissorCount=1};
        auto cull=key.cull==0x404?VK_CULL_MODE_FRONT_BIT:key.cull==0x405?VK_CULL_MODE_BACK_BIT:
            key.cull==0x408?VK_CULL_MODE_FRONT_AND_BACK:VK_CULL_MODE_NONE;
        VkPipelineRasterizationStateCreateInfo raster{.sType=VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO,
            .polygonMode=VK_POLYGON_MODE_FILL,.cullMode=VkCullModeFlags(cull),
            .frontFace=key.clockwise!=key.target?VK_FRONT_FACE_CLOCKWISE:VK_FRONT_FACE_COUNTER_CLOCKWISE,
            .depthBiasEnable=key.offset,.lineWidth=1};
        VkPipelineMultisampleStateCreateInfo ms{.sType=VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO,
            .rasterizationSamples=VK_SAMPLE_COUNT_1_BIT};
        VkPipelineDepthStencilStateCreateInfo tests{.sType=VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO,
            .depthTestEnable=key.depthOn,.depthWriteEnable=key.writeDepth,.depthCompareOp=compare(key.depthFunc),
            .stencilTestEnable=key.stencilOn,.front=face(key.faces[0]),.back=face(key.faces[1])};
        auto b=key.blend;
        VkPipelineColorBlendAttachmentState mode{key.blendOn,factor(b.src),factor(b.dst),equation(b.eq),
            factor(b.srcA),factor(b.dstA),equation(b.eqA),unsigned(key.colorMask)};
        VkPipelineColorBlendStateCreateInfo blend{.sType=VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO,
            .logicOpEnable=logic && key.logicOp!=0,.logicOp=VkLogicOp(key.logicOp&15),
            .attachmentCount=1,.pAttachments=&mode};
        constexpr VkDynamicState states[]{VK_DYNAMIC_STATE_VIEWPORT,VK_DYNAMIC_STATE_SCISSOR,
            VK_DYNAMIC_STATE_BLEND_CONSTANTS,VK_DYNAMIC_STATE_DEPTH_BIAS,VK_DYNAMIC_STATE_STENCIL_COMPARE_MASK,
            VK_DYNAMIC_STATE_STENCIL_WRITE_MASK,VK_DYNAMIC_STATE_STENCIL_REFERENCE};
        VkPipelineDynamicStateCreateInfo dynamic{VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO,nullptr,0,
            std::size(states),states};
        VkPipelineRenderingCreateInfo rendering{VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO,nullptr,0,1,
            key.target?&colorFormat:&attachment,depth,depth};
        VkGraphicsPipelineCreateInfo info{.sType=VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO,.pNext=&rendering,
            .stageCount=2,.pStages=stages,.pVertexInputState=&vertices,.pInputAssemblyState=&assembly,
            .pViewportState=&viewport,.pRasterizationState=&raster,.pMultisampleState=&ms,
            .pDepthStencilState=&tests,.pColorBlendState=&blend,.pDynamicState=&dynamic,
            .layout=code?programLayout:layout};
        auto result=vkCreateGraphicsPipelines(dev,cache,1,&info,nullptr,&it->second);
        if (code) for (auto& s:stages) vkDestroyShaderModule(dev,s.module,nullptr);
        if (result!=VK_SUCCESS) return fail(result);
        return it->second;
    }

    template<class Scene>
    void openPipelines(Scene& scene,const std::filesystem::path& dir) {
        openTextures(scene.device);
        openPrograms(scene.gpu);
        logic=scene.logicOp;
        attachment=scene.outputFormat;
        for (auto format:{VK_FORMAT_D24_UNORM_S8_UINT,VK_FORMAT_D32_SFLOAT_S8_UINT}) {
            VkFormatProperties props;
            vkGetPhysicalDeviceFormatProperties(scene.gpu,format,&props);
            if (props.optimalTilingFeatures&VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) {
                depth=format; break;
            }
        }
        if (!depth) throw std::runtime_error("No Vulkan depth/stencil format");
        VkPipelineCacheCreateInfo cfg{.sType=VK_STRUCTURE_TYPE_PIPELINE_CACHE_CREATE_INFO};
        checkVk(vkCreatePipelineCache(dev,&cfg,nullptr,&cache));
        static_assert(offsetof(Shader,env)==32 && offsetof(Shader,fog)==48 &&
                      offsetof(Shader,effect)==80 && sizeof(Shader)==104);
        VkPushConstantRange range{VK_SHADER_STAGE_FRAGMENT_BIT,0,sizeof(Shader)};
        VkDescriptorSetLayout sets[]{desc,desc,desc};
        VkPipelineLayoutCreateInfo lc{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,nullptr,0,3,sets,1,&range};
        checkVk(vkCreatePipelineLayout(dev,&lc,nullptr,&layout));

        scene.shader(dir/"panel.vert.spv",vert);
        scene.shader(dir/"panel.frag.spv",frag);

        // Compile the RC10 sprite, mask and portrait blends during loading.
        // First use on a mobile driver may otherwise stall the UI for several frames.
        auto sprite=[&](int src,int dst,int channels,bool clipped=false) {
            Pipeline p;
            p.blend={src,dst,src,dst};
            p.colorMask=channels;
            p.stencilOn=clipped;
            if (clipped) p.faces.fill({0x202}); // GL_EQUAL
            pipeline(p);
        };
        sprite(0x302,0x303,15); // SRC_ALPHA, ONE_MINUS_SRC_ALPHA
        sprite(0x302,1,7);
        sprite(0x304,0x305,7); // DST_ALPHA, ONE_MINUS_DST_ALPHA
        sprite(0x302,0,8);
        sprite(0x304,1,15,true);
        sprite(0x302,0x303,8,true);
        Pipeline mask;
        mask.stencilOn=true;
        mask.faces.fill({0x200,0x1e01,0x1e01,0x1e01}); // NEVER, REPLACE
        pipeline(mask);
    }
    void closePipelines() {
        for (const auto& [key,handle]:pipelines) vkDestroyPipeline(dev,handle,nullptr);
        vkDestroyPipelineCache(dev,cache,nullptr);
        vkDestroyPipelineLayout(dev,layout,nullptr);
        vkDestroyShaderModule(dev,vert,nullptr);
        vkDestroyShaderModule(dev,frag,nullptr);
        closePrograms();
        closeTextures();
        dev={};
    }
};
} // namespace ui
