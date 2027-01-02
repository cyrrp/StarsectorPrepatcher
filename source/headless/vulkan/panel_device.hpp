#pragma once
#include "panel_data.hpp"
#include <list>
#include <tuple>
#include <utility>
#include <vulkan/vulkan.h>

namespace ui {
inline void checkVk(VkResult result) {
    if (result!=VK_SUCCESS) throw std::runtime_error("Vulkan panel error "+std::to_string(result));
}

inline void releaseImage(VkDevice dev,VkImage& image,VkDeviceMemory& memory,VkImageView& view) {
    vkDestroyImageView(dev,std::exchange(view,{}),nullptr);
    vkDestroyImage(dev,std::exchange(image,{}),nullptr);
    vkFreeMemory(dev,std::exchange(memory,{}),nullptr);
}

struct MappedBuffer {
    VkBuffer handle{};
    VkDeviceMemory memory{};
    void* data{};
    size_t capacity{};

    void release(VkDevice dev) {
        if (data) vkUnmapMemory(dev,memory);
        vkDestroyBuffer(dev,handle,nullptr);
        vkFreeMemory(dev,memory,nullptr);
        *this={};
    }
    template<class Scene>
    void ensure(Scene& scene,size_t size,VkBufferUsageFlags usage) {
        if (size<=capacity) return;
        release(scene.device);
        capacity=std::bit_ceil(size);
        scene.buffer(handle,memory,capacity,usage);
        checkVk(vkMapMemory(scene.device,memory,0,VK_WHOLE_SIZE,0,&data));
    }
};

inline VkImageMemoryBarrier barrier(VkImage image,VkImageLayout old,VkImageLayout layout,
                                    VkAccessFlags src,VkAccessFlags dst,VkImageSubresourceRange range) {
    return {.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,.srcAccessMask=src,.dstAccessMask=dst,
        .oldLayout=old,.newLayout=layout,.srcQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED,
        .dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED,.image=image,.subresourceRange=range};
}
constexpr VkFormat colorFormat=VK_FORMAT_R8G8B8A8_UNORM;
constexpr VkImageSubresourceRange baseColor{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
constexpr VkImageSubresourceRange depthStencil{VK_IMAGE_ASPECT_DEPTH_BIT|VK_IMAGE_ASPECT_STENCIL_BIT,0,1,0,1};

// Only optimal-tiled UI images share pages. Scene waits for the previous
// submission before it destroys an image or reuses its range.
class ImageHeap {
    using Size=VkDeviceSize;
    static constexpr Size pageSize=8u<<20;
    struct Page {
        uint32_t type;
        VkDeviceMemory memory{};
        std::map<Size,Size> holes{{0,pageSize}}; // half-open byte ranges
    };
    struct Slice { Page* page; Size begin,end; };
    std::list<Page> pages;
    std::unordered_map<VkImage,Slice> live;

    bool take(VkDevice dev,VkImage image,Page& p,VkMemoryRequirements r) {
        for(auto it=p.holes.begin();it!=p.holes.end();++it) {
            auto [a,b]=*it;
            auto at=(a+r.alignment-1)&~(r.alignment-1);
            if (at>b || b-at<r.size) continue;
            checkVk(vkBindImageMemory(dev,image,p.memory,at));
            live.emplace(image,Slice{&p,at,at+r.size});
            p.holes.erase(it);
            if (a<at) p.holes.emplace(a,at);
            if (at+r.size<b) p.holes.emplace(at+r.size,b);
            return true;
        }
        return false;
    }

public:
    template<class Scene>
    void bind(Scene& scene,VkImage image,VkDeviceMemory& dedicated) {
        VkMemoryDedicatedRequirements need{VK_STRUCTURE_TYPE_MEMORY_DEDICATED_REQUIREMENTS};
        VkMemoryRequirements2 req{VK_STRUCTURE_TYPE_MEMORY_REQUIREMENTS_2,&need};
        VkImageMemoryRequirementsInfo2 query{VK_STRUCTURE_TYPE_IMAGE_MEMORY_REQUIREMENTS_INFO_2,nullptr,image};
        vkGetImageMemoryRequirements2(scene.device,&query,&req);
        auto r=req.memoryRequirements;
        auto type=scene.memoryType(r,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        VkMemoryAllocateInfo info{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,nullptr,pageSize,type};
        if (!need.requiresDedicatedAllocation && r.size<=pageSize/2) {
            for(auto& p:pages)
                if (p.type==type && take(scene.device,image,p,r)) return;
            auto& p=pages.emplace_back(type);
            auto result=vkAllocateMemory(scene.device,&info,nullptr,&p.memory);
            if (result==VK_SUCCESS) {
                if (!take(scene.device,image,p,r)) throw std::logic_error("Empty panel page too small");
                return;
            }
            pages.pop_back();
            if (result!=VK_ERROR_OUT_OF_DEVICE_MEMORY) checkVk(result);
        }
        VkMemoryDedicatedAllocateInfo owner{.sType=VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO,.image=image};
        info.pNext=&owner;
        info.allocationSize=r.size;
        checkVk(vkAllocateMemory(scene.device,&info,nullptr,&dedicated));
        checkVk(vkBindImageMemory(scene.device,image,dedicated,0));
    }

    void release(VkImage image) {
        auto it=live.find(image);
        if (it==live.end()) return; // A failed allocation may leave an unbound VkImage.
        auto [p,a,b]=it->second;
        live.erase(it);
        auto& gaps=p->holes;
        auto right=gaps.lower_bound(b);
        if (right!=gaps.begin() && std::prev(right)->second==a) {
            a=std::prev(right)->first;
            gaps.erase(std::prev(right));
        }
        if (right!=gaps.end() && right->first==b) {
            b=right->second;
            gaps.erase(right);
        }
        gaps.emplace(a,b);
    }

    void collect(VkDevice dev) {
        pages.remove_if([dev](auto& p) {
            if (p.holes.size()!=1 || p.holes.begin()->second-p.holes.begin()->first!=pageSize) return false;
            vkFreeMemory(dev,p.memory,nullptr);
            return true;
        });
    }
};

struct Texture {
    struct Sampling {
        VkSampler handle{};
        unsigned references{};
    };
    struct View {
        Sampling* filter{};
        bool used{};
        VkDescriptorSet set{};
        VkDescriptorPool pool{};
        VkImageView custom{};
    };
    VkImage image{};
    VkDeviceMemory memory{};
    ImageHeap* heap{};
    VkImageView view{};
    int width{},height{};
    unsigned levels{};
    VkFormat format{};
    std::map<Sampler,View> bindings;

    // Keep a binding while it is used on consecutive submissions. Animating
    // LOD bias or swizzles must not retain every value for the whole campaign.
    void trim(VkDevice dev,bool all=false) {
        std::erase_if(bindings,[&](auto& entry) {
            auto& v=entry.second;
            if (!all && std::exchange(v.used,false)) return false;
            if (v.set) vkFreeDescriptorSets(dev,v.pool,1,&v.set);
            vkDestroyImageView(dev,v.custom,nullptr);
            if (v.filter) --v.filter->references;
            return true;
        });
    }

    void release(VkDevice dev) {
        trim(dev,true);
        if (image && heap && !memory) heap->release(image);
        releaseImage(dev,image,memory,view);
    }
    template<class Scene>
    void create(Scene& scene,int w,int h,VkImageUsageFlags use,unsigned count=1,
                VkFormat format=colorFormat,ImageHeap* pages=nullptr) {
        width=w;height=h;levels=count;heap=pages;this->format=format;
        scene.makeImage({unsigned(w),unsigned(h),1},use,image,memory,view,format,1,count,pages);
    }
};

class Textures {
protected:
    VkDevice dev{};
    VkDescriptorSetLayout desc{};
    std::vector<VkDescriptorPool> pools;
    using Filter=std::tuple<VkFilter,VkFilter,VkSamplerMipmapMode,VkSamplerAddressMode,VkSamplerAddressMode,
                            float,float,float>;
    std::map<Filter,Texture::Sampling> samplers;
    ImageHeap heap;
    std::unordered_map<uint64_t,Texture> images;
    MappedBuffer staging;
    static constexpr auto combined=VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;

    void openTextures(VkDevice device) {
        dev=device;
        VkDescriptorSetLayoutBinding binding{0,combined,1,VK_SHADER_STAGE_FRAGMENT_BIT};
        VkDescriptorSetLayoutCreateInfo di{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,nullptr,0,1,&binding};
        checkVk(vkCreateDescriptorSetLayout(dev,&di,nullptr,&desc));
    }
    void resetImages() {
        for (auto& [id,image]:images) image.release(dev);
        images.clear();
        heap.collect(dev);
        for (auto& [key,s]:samplers) vkDestroySampler(dev,s.handle,nullptr);
        samplers.clear();
    }
    void closeTextures() {
        resetImages();
        staging.release(dev);
        for (auto pool:pools) vkDestroyDescriptorPool(dev,pool,nullptr);
        vkDestroyDescriptorSetLayout(dev,desc,nullptr);
    }

    void allocateSet(Texture::View& v) {
        for (auto pool:pools) {
            VkDescriptorSetAllocateInfo alloc{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,nullptr,pool,1,&desc};
            auto status=vkAllocateDescriptorSets(dev,&alloc,&v.set);
            if (status==VK_SUCCESS) {v.pool=pool;return;}
            if (status!=VK_ERROR_OUT_OF_POOL_MEMORY && status!=VK_ERROR_FRAGMENTED_POOL) checkVk(status);
        }
        constexpr unsigned chunk=256;
        VkDescriptorPoolSize size{combined,chunk};
        VkDescriptorPoolCreateInfo info{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,nullptr,
            VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT,chunk,1,&size};
        checkVk(vkCreateDescriptorPool(dev,&info,nullptr,&v.pool));
        pools.push_back(v.pool);
        VkDescriptorSetAllocateInfo alloc{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,nullptr,v.pool,1,&desc};
        checkVk(vkAllocateDescriptorSets(dev,&alloc,&v.set));
    }

    static VkSamplerAddressMode wrap(int mode) {
        switch(mode) {
        case 0x2901: return VK_SAMPLER_ADDRESS_MODE_REPEAT;
        case 0x8370: return VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
        case 0x2900: case 0x812d: return VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER;
        default: return VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        }
    }

    static VkComponentSwizzle channel(int c) {
        switch(c) {
        case 0: return VK_COMPONENT_SWIZZLE_ZERO;
        case 1: return VK_COMPONENT_SWIZZLE_ONE;
        case 0x1903: return VK_COMPONENT_SWIZZLE_R;
        case 0x1904: return VK_COMPONENT_SWIZZLE_G;
        case 0x1905: return VK_COMPONENT_SWIZZLE_B;
        case 0x1906: return VK_COMPONENT_SWIZZLE_A;
        default: return VK_COMPONENT_SWIZZLE_IDENTITY;
        }
    }

    VkDescriptorImageInfo sampledView(Texture& t,const Sampler& key) {
        auto& v=filter(t,key);
        return {v.filter->handle,v.custom?v.custom:t.view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
    }
    Texture::View& filter(Texture& t,const Sampler& key) {
        auto [it,created]=t.bindings.try_emplace(key);
        auto& v=it->second;
        if (!created) return v;
        VkSamplerCreateInfo sci{.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO,
            .magFilter=key.mag==0x2601?VK_FILTER_LINEAR:VK_FILTER_NEAREST,
            .minFilter=(key.min&1)?VK_FILTER_LINEAR:VK_FILTER_NEAREST,
            .mipmapMode=key.min>=0x2702?VK_SAMPLER_MIPMAP_MODE_LINEAR:VK_SAMPLER_MIPMAP_MODE_NEAREST,
            .addressModeU=wrap(key.s),.addressModeV=wrap(key.t),.mipLodBias=std::clamp(key.bias,-2.f,2.f),
            .minLod=key.min<0x2700?0.f:key.minLod,.maxLod=key.min<0x2700?.25f:std::max(key.minLod,key.maxLod)};
        auto& sampler=samplers[{sci.magFilter,sci.minFilter,sci.mipmapMode,sci.addressModeU,sci.addressModeV,
                                sci.mipLodBias,sci.minLod,sci.maxLod}];
        if (!sampler.handle) checkVk(vkCreateSampler(dev,&sci,nullptr,&sampler.handle));
        ++sampler.references;
        v.filter=&sampler;
        auto first=std::min(t.levels-1,unsigned(key.base));
        auto last=std::clamp(unsigned(key.last),first,t.levels-1);
        auto c=key.channels;
        if (first || last!=t.levels-1 || c!=Sampler{}.channels) {
            VkImageViewCreateInfo info{.sType=VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO,
                .image=t.image,.viewType=VK_IMAGE_VIEW_TYPE_2D,.format=t.format,
                .components={channel(c[0]),channel(c[1]),channel(c[2]),channel(c[3])},
                .subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,first,last-first+1,0,1}};
            checkVk(vkCreateImageView(dev,&info,nullptr,&v.custom));
        }
        return v;
    }
    VkDescriptorSet bind(Texture& t,const Sampler& key) {
        auto& v=filter(t,key);
        if (v.set) return v.set;
        allocateSet(v);
        VkDescriptorImageInfo image{v.filter->handle,v.custom?v.custom:t.view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet write{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET,nullptr,v.set,0,0,1,combined,&image};
        vkUpdateDescriptorSets(dev,1,&write,0,nullptr);
        return v.set;
    }

    static void upload(VkCommandBuffer cmd,VkBuffer buf,size_t offset,const Texture& t) {
        constexpr auto src=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,dst=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        auto transition=[&](uint32_t mip,uint32_t count,VkImageLayout old,VkImageLayout next) {
            VkImageMemoryBarrier change=barrier(t.image,old,next,old==src?VK_ACCESS_TRANSFER_READ_BIT:
                old==dst?VK_ACCESS_TRANSFER_WRITE_BIT:0,next==src?VK_ACCESS_TRANSFER_READ_BIT:
                next==dst?VK_ACCESS_TRANSFER_WRITE_BIT:VK_ACCESS_SHADER_READ_BIT,
                {VK_IMAGE_ASPECT_COLOR_BIT,mip,count,0,1});
            vkCmdPipelineBarrier(cmd,old==VK_IMAGE_LAYOUT_UNDEFINED?VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT:
                VK_PIPELINE_STAGE_TRANSFER_BIT,next==VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL?
                (VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|VK_PIPELINE_STAGE_VERTEX_SHADER_BIT):VK_PIPELINE_STAGE_TRANSFER_BIT,
                0,0,nullptr,0,nullptr,1,&change);
        };
        transition(0,t.levels,VK_IMAGE_LAYOUT_UNDEFINED,dst);
        int w=t.width,h=t.height;
        VkBufferImageCopy copy{.bufferOffset=offset,.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1},
            .imageExtent={unsigned(w),unsigned(h),1}};
        if (buf) vkCmdCopyBufferToImage(cmd,buf,t.image,dst,1,&copy);
        else {
            VkClearColorValue zero{};
            vkCmdClearColorImage(cmd,t.image,dst,&zero,1,&baseColor);
        }
        for (unsigned i=1;i<t.levels;i++) {
            transition(i-1,1,dst,src);
            int nextW=std::max(1,w/2),nextH=std::max(1,h/2);
            VkImageBlit blit{{VK_IMAGE_ASPECT_COLOR_BIT,i-1,0,1},{{},{w,h,1}},
                             {VK_IMAGE_ASPECT_COLOR_BIT,i,0,1},{{},{nextW,nextH,1}}};
            vkCmdBlitImage(cmd,t.image,src,t.image,dst,1,&blit,VK_FILTER_LINEAR);
            w=nextW;h=nextH;
        }
        if (t.levels>1) transition(0,t.levels-1,src,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        transition(t.levels-1,1,dst,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    // Scene waits for the preceding submit before sending another one. Keep
    // both pixel storage and descriptor sets alive across unchanged frames.
    template<class Scene>
    void prepareImages(Scene& scene,VkCommandBuffer cmd,Canvas& canvas) {
        if (!images.contains(0))
            canvas.images[0]={1,1,{},std::vector<std::byte>(4,std::byte{255}),true};
        // Mark bindings from the incoming draw list. Release unused samplers
        // before the first new one is allocated, even on an unchanged image.
        auto keep=[&](uint64_t id,const Sampler& key) {
            auto t=images.find(id);
            if (t==images.end()) return;
            auto& views=t->second.bindings;
            if (auto v=views.find(key); v!=views.end()) v->second.used=true;
        };
        keep(0,{});
        for (const auto& d:canvas.draws) {
            for (auto& b:d.style.textures)
                if (b.image) keep(b.image,b.sampler);
            if (d.style.stipple) keep(d.style.stipple,{});
        }
        for (auto& p:canvas.parameters)
            for (auto& b:p.images) if (b.image) keep(b.image,b.sampler);
        // Replay render-to-texture from its declared initial pixels, even if
        // this is a redraw of a retained packet with no new CPU uploads.
        for (auto& op:canvas.surfaces)
            if (auto key=op.destination?op.destination:op.source) canvas.images.at(key).update=true;
        auto removed=std::erase_if(images,[&](auto& entry) {
            if ((entry.first>>32) && !canvas.images.contains(entry.first)) {
                entry.second.release(dev);
                return true;
            }
            entry.second.trim(dev);
            return false;
        });
        size_t bytes{};
        bool pending=false;
        for (auto& [id,data]:canvas.images) if (data.update) {
            bytes+=stagingBytes(data);
            pending=true;
        }
        if (pending) uploadImages(scene,cmd,canvas,bytes);
        std::erase_if(samplers,[&](auto& entry) {
            if (entry.second.references) return false;
            vkDestroySampler(dev,entry.second.handle,nullptr);
            return true;
        });
        if (removed || bytes) heap.collect(dev);
    }

    // Each VkBufferImageCopy offset is a multiple of the texel size, up to 16.
    static size_t stagingBytes(const Image& data) {return (data.rgba.size()+15)&~size_t(15);}
    template<class Scene>
    void uploadImages(Scene& scene,VkCommandBuffer cmd,Canvas& canvas,size_t bytes) {
        staging.ensure(scene,bytes,VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        size_t offset{};
        for (auto& [id,data]:canvas.images) if (data.update) {
            auto& target=images[id];
            unsigned levels=data.levels(id);
            auto format=data.floatChannels==4?VK_FORMAT_R32G32B32A32_SFLOAT:
                        data.floatChannels==1?VK_FORMAT_R32_SFLOAT:colorFormat;
            if (data.w!=target.width || data.h!=target.height || levels!=target.levels || target.format!=format) {
                target.release(dev);
                target.create(scene,data.w,data.h,VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT|
                              ((id>>32) && !data.floatChannels?VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_TRANSFER_SRC_BIT:
                               levels>1?VK_IMAGE_USAGE_TRANSFER_SRC_BIT:0),levels,format,&heap);
            }
            if (!data.rgba.empty())
                std::memcpy(static_cast<std::byte*>(staging.data)+offset,data.rgba.data(),data.rgba.size());
            upload(cmd,data.rgba.empty()?VK_NULL_HANDLE:staging.handle,offset,target);
            offset+=stagingBytes(data);
            if (!(id>>32)) std::vector<std::byte>().swap(data.rgba);
            data.update=false;
        }
    }
};
} // namespace ui
