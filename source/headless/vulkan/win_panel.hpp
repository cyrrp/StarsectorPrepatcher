#pragma once
#include <array>

// Share the offscreen RGBA target with WGL on the same adapter. The engine
// and the display JVM already exchange one request/reply per frame.
namespace glbridge {
class SharedTarget {
    static constexpr auto memoryType=VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT;
    static constexpr auto semaphoreType=VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_KMT_BIT;
    static constexpr auto usage=VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT|VK_IMAGE_USAGE_SAMPLED_BIT|VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    static constexpr auto color=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    static constexpr auto sampled=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    static constexpr VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};

    VkDevice dev{};
    VkExtent3D maxExtent{};
    uint32_t family{}, serial{};
    bool enabled{}, pending{};
    VkSemaphore produced{}, consumed{};
    VkSemaphore waits[2]{};
    VkPipelineStageFlags stages[2]{};
    PFN_vkGetMemoryWin32HandleKHR exportImage{};
    PFN_vkGetSemaphoreWin32HandleKHR exportSemaphore{};
    std::array<unsigned char,VK_UUID_SIZE> uuid{};

    VkSemaphore makeSemaphore(std::byte* target) {
        VkExportSemaphoreCreateInfo external{.sType=VK_STRUCTURE_TYPE_EXPORT_SEMAPHORE_CREATE_INFO,.handleTypes=semaphoreType};
        VkSemaphoreCreateInfo info{.sType=VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO,.pNext=&external};
        VkSemaphore result{};
        checkVk(vkCreateSemaphore(dev,&info,nullptr,&result));
        VkSemaphoreGetWin32HandleInfoKHR query{.sType=VK_STRUCTURE_TYPE_SEMAPHORE_GET_WIN32_HANDLE_INFO_KHR,
            .semaphore=result,.handleType=semaphoreType};
        HANDLE handle{};
        auto rc=exportSemaphore(dev,&query,&handle);
        if (rc!=VK_SUCCESS) vkDestroySemaphore(dev,result,nullptr);
        checkVk(rc);
        std::memcpy(target,&handle,sizeof handle);
        return result;
    }

public:
    bool available(VkPhysicalDevice gpu,uint32_t graphics) {
        uint32_t count=0;
        if (vkEnumerateDeviceExtensionProperties(gpu,nullptr,&count,nullptr)!=VK_SUCCESS) return false;
        std::vector<VkExtensionProperties> ex(count);
        if (vkEnumerateDeviceExtensionProperties(gpu,nullptr,&count,ex.data())!=VK_SUCCESS) return false;
        for (auto name : {VK_KHR_EXTERNAL_MEMORY_WIN32_EXTENSION_NAME,VK_KHR_EXTERNAL_SEMAPHORE_WIN32_EXTENSION_NAME})
            if (std::none_of(ex.begin(),ex.end(),[&](auto& p){return !std::strcmp(p.extensionName,name);})) return false;
        VkPhysicalDeviceExternalSemaphoreInfo si{.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_SEMAPHORE_INFO,
            .handleType=semaphoreType};
        VkExternalSemaphoreProperties sp{.sType=VK_STRUCTURE_TYPE_EXTERNAL_SEMAPHORE_PROPERTIES};
        vkGetPhysicalDeviceExternalSemaphoreProperties(gpu,&si,&sp);
        if (!(sp.externalSemaphoreFeatures&VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT)) return false;
        VkPhysicalDeviceExternalImageFormatInfo ei{.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_EXTERNAL_IMAGE_FORMAT_INFO,
            .handleType=memoryType};
        VkPhysicalDeviceImageFormatInfo2 fi{.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_IMAGE_FORMAT_INFO_2,.pNext=&ei,
            .format=rgbaFormat,.type=VK_IMAGE_TYPE_2D,.tiling=VK_IMAGE_TILING_OPTIMAL,.usage=usage};
        VkExternalImageFormatProperties ep{.sType=VK_STRUCTURE_TYPE_EXTERNAL_IMAGE_FORMAT_PROPERTIES};
        VkImageFormatProperties2 fp{.sType=VK_STRUCTURE_TYPE_IMAGE_FORMAT_PROPERTIES_2,.pNext=&ep};
        if (vkGetPhysicalDeviceImageFormatProperties2(gpu,&fi,&fp)!=VK_SUCCESS ||
            !(ep.externalMemoryProperties.externalMemoryFeatures&VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT)) return false;
        maxExtent=fp.imageFormatProperties.maxExtent;
        VkPhysicalDeviceIDProperties id{.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_ID_PROPERTIES};
        VkPhysicalDeviceProperties2 p{.sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2,.pNext=&id};
        vkGetPhysicalDeviceProperties2(gpu,&p);
        std::memcpy(uuid.data(),id.deviceUUID,uuid.size());
        family=graphics;
        enabled=true;
        return true;
    }

    bool active() const { return produced!=VK_NULL_HANDLE; }

    void reset() {
        if (produced) vkDestroySemaphore(dev,std::exchange(produced,{}),nullptr);
        if (consumed) vkDestroySemaphore(dev,std::exchange(consumed,{}),nullptr);
        pending=false;
    }

    template<class Scene>
    void open(Scene& scene,std::byte* slot,VkExtent2D size,VkImage& image,VkDeviceMemory& memory,VkImageView& view) {
        std::memset(slot+64,0,64);
        if (!enabled || size.width>maxExtent.width || size.height>maxExtent.height) return;
        dev=scene.device;
        exportImage=reinterpret_cast<PFN_vkGetMemoryWin32HandleKHR>(vkGetDeviceProcAddr(dev,"vkGetMemoryWin32HandleKHR"));
        exportSemaphore=reinterpret_cast<PFN_vkGetSemaphoreWin32HandleKHR>(vkGetDeviceProcAddr(dev,"vkGetSemaphoreWin32HandleKHR"));
        if (!exportImage || !exportSemaphore) return;
        auto bytes=scene.makeImage({size.width,size.height,1},usage,image,memory,view,rgbaFormat,memoryType);
        VkMemoryGetWin32HandleInfoKHR mi{.sType=VK_STRUCTURE_TYPE_MEMORY_GET_WIN32_HANDLE_INFO_KHR,
            .memory=memory,.handleType=memoryType};
        HANDLE handle{};
        checkVk(exportImage(dev,&mi,&handle));
        std::memcpy(slot+64,uuid.data(),uuid.size());
        std::memcpy(slot+80,&bytes,sizeof bytes);
        std::memcpy(slot+88,&handle,sizeof handle);
        produced=makeSemaphore(slot+96);
        consumed=makeSemaphore(slot+104);
        if (!++serial) ++serial; // Zero means no export for this size.
        std::memcpy(slot+112,&serial,sizeof serial);
    }

    void acquire(VkCommandBuffer cmd,VkImage image,VkImage source) {
        VkImageMemoryBarrier barriers[]={
            {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,0,VK_ACCESS_SHADER_READ_BIT,
                 sampled,sampled,VK_QUEUE_FAMILY_EXTERNAL,family,image,range},
            {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                 VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                 color,color,VK_QUEUE_FAMILY_IGNORED,VK_QUEUE_FAMILY_IGNORED,source,range}};
        auto attachment=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT|attachment,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|attachment,
                             0,0,nullptr,0,nullptr,2,barriers);
    }

    void release(VkCommandBuffer cmd,VkImage image) {
        VkImageMemoryBarrier barrier{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,VK_ACCESS_SHADER_READ_BIT,0,
                 sampled,color,family,VK_QUEUE_FAMILY_EXTERNAL,image,range};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                             0,0,nullptr,0,nullptr,1,&barrier);
        pending=true;
    }

    void sync(VkSubmitInfo& submit) {
        if (!std::exchange(pending,false)) return;
        auto n=submit.waitSemaphoreCount;
        if (n>1 || submit.signalSemaphoreCount) throw std::runtime_error("Unexpected panel synchronization");
        if (n) {
            waits[0]=submit.pWaitSemaphores[0];
            stages[0]=submit.pWaitDstStageMask[0];
        }
        waits[n]=produced;
        stages[n]=VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
        submit.waitSemaphoreCount=n+1;
        submit.pWaitSemaphores=waits;
        submit.pWaitDstStageMask=stages;
        submit.signalSemaphoreCount=1;
        submit.pSignalSemaphores=&consumed;
    }
};
}
