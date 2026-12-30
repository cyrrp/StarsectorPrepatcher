#pragma once
#include "gl_overlay.hpp"
#include <array>
#include <chrono>
#include <cstring>
#include <iostream>

namespace glbridge {
// One local mapping shared by the Vulkan process and the optional WGL display JVM.
// Reuse the slot only after its reply. The receiver can use a different physical GPU.
class Layer : public Overlay {
    static constexpr size_t header=64, limit=65536, pixels=1024*640*4, bytes=header+limit+pixels;
    std::byte* slot{};
    LONG sequence{};
    uint64_t mask{};
    std::span<const std::byte> packet, answer;
    VkBuffer stage{};
    VkDeviceMemory upload{};
    void* cpu{};
    bool initialized{};

    LONG read(int offset) const {
        return InterlockedCompareExchange(reinterpret_cast<volatile LONG*>(slot+offset),0,0);
    }
    void publish(int offset,LONG value) {
        InterlockedExchange(reinterpret_cast<volatile LONG*>(slot+offset),value);
    }
    void disconnect() {
        if (!slot) return;
        publish(20,1);
        UnmapViewOfFile(slot);
        slot=nullptr;
        answer={};
    }
    bool exchange() {
        auto n=int32_t(packet.size());
        std::memcpy(slot+12,&n,4);
        std::memcpy(slot+header,packet.data(),packet.size());
        packet={};
        publish(0,++sequence);
        auto until=GetTickCount64()+(sequence==1 ? 3000 : 500);
        while (read(4)!=sequence) {
            if (read(8)<0 || GetTickCount64()>until) return false;
            Sleep(1);
        }
        std::memcpy(&n,slot+16,4);
        if (n<0 || size_t(n)>limit) throw std::runtime_error("Invalid panel response");
        answer={slot+header,size_t(n)};
        std::memcpy(&mask,slot+24,8);
        std::memcpy(cpu,slot+header+limit,pixels);
        return true;
    }
public:
    static constexpr std::array<const char*,0> deviceExtensions{};
    void connect(const char* path) {
        // The JVM passes an ASCII filename relative to the private session directory.
        auto file=CreateFileA(path,GENERIC_READ | GENERIC_WRITE,FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                              nullptr,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,nullptr);
        if (file==INVALID_HANDLE_VALUE) throw std::runtime_error("Cannot open panel mapping");
        LARGE_INTEGER size{};
        auto mapping=GetFileSizeEx(file,&size) && size.QuadPart==bytes ?
                CreateFileMappingW(file,nullptr,PAGE_READWRITE,0,0,nullptr) : nullptr;
        CloseHandle(file);
        if (!mapping) throw std::runtime_error("Invalid panel mapping");
        slot=static_cast<std::byte*>(MapViewOfFile(mapping,FILE_MAP_ALL_ACCESS,0,0,bytes));
        CloseHandle(mapping);
        if (!slot) throw std::runtime_error("Cannot map panel");
    }
    bool active() const { return slot; }
    bool running() {
        if (!slot) return false;
        auto state=read(8);
        if (state<0) disconnect();
        return state>0;
    }
    bool matches(VkPhysicalDevice) const { return true; }
    uint64_t reply() const { return mask; }
    std::span<const std::byte> response() const { return answer; }
    void finish() { disconnect(); }
    void frame(std::span<const std::byte> bytesIn) {
        if (bytesIn.size()>limit) throw std::runtime_error("Oversized panel input");
        packet=bytesIn;
    }
    template<class Scene>
    void open(Scene& scene,uint32_t,VkExtent2D size) {
        if (size.width!=1024 || size.height!=640) throw std::runtime_error("Unexpected panel size");
        dev=scene.device;
        premultiplied=true;
        scene.makeImage({1024,640,1},VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,image,memory,view);
        scene.buffer(stage,upload,pixels,VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        checkVk(vkMapMemory(dev,upload,0,VK_WHOLE_SIZE,0,&cpu));
    }
    void draw(VkQueue,VkCommandPool,VkCommandBuffer cmd,VkImage source,VkRenderingInfo rendering) {
        mask=0;
        if (!exchange()) {
            std::cerr << "Panel stopped responding at frame " << sequence << '\n';
            disconnect();
            return;
        }
        constexpr auto ignored=VK_QUEUE_FAMILY_IGNORED;
        constexpr auto from=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, to=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        constexpr auto color=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        constexpr VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        VkImageMemoryBarrier copy{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,
            initialized ? VkAccessFlags(VK_ACCESS_SHADER_READ_BIT) : 0u,VK_ACCESS_TRANSFER_WRITE_BIT,
            initialized ? to : VK_IMAGE_LAYOUT_UNDEFINED,from,ignored,ignored,image,range};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0,0,nullptr,0,nullptr,1,&copy);
        VkBufferImageCopy region{.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1},.imageExtent={1024,640,1}};
        vkCmdCopyBufferToImage(cmd,stage,image,from,1,&region);
        VkImageMemoryBarrier ready[]={
            {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,VK_ACCESS_TRANSFER_WRITE_BIT,VK_ACCESS_SHADER_READ_BIT,
                 from,to,ignored,ignored,image,range},
            {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                 VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                 color,color,ignored,ignored,source,range}};
        auto attachment=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT|attachment,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT|attachment,
                             0,0,nullptr,0,nullptr,2,ready);
        compose(cmd,rendering);
        initialized=true;
    }
    void sync(VkSubmitInfo&) {}
    void close() {
        disconnect();
        if (!dev) return;
        if (cpu) vkUnmapMemory(dev,upload);
        vkDestroyBuffer(dev,stage,nullptr);
        vkFreeMemory(dev,upload,nullptr);
        release();
    }
    ~Layer() { close(); }
};
}
