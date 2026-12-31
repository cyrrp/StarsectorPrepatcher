#pragma once
#include "gl_warp.hpp"
#ifdef VK_USE_PLATFORM_XCB_KHR
#include "clipboard.hpp"
#endif
#include <atomic>
#include <cstdint>
#include <thread>
#ifndef VK_USE_PLATFORM_WIN32_KHR
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif
#include <chrono>
#include <cstring>
#include <iostream>

namespace glbridge {
// One local mapping shared by the Vulkan process and the LWJGL display JVM.
// Reuse the slot only after its reply. The receiver can use a different physical GPU.
class MappedLayer final : public Overlay {
    static constexpr size_t header=64, limit=4<<20, pixels=1280*800*4, fieldBytes=1024*640*4,
                            baseBytes=header+limit+pixels;
    VkExtent2D panel{1024,640};
    size_t bytes{};
    WarpPass field;
#ifdef VK_USE_PLATFORM_XCB_KHR
    xcb_window_t window{};
#endif
    bool layoutSize(int64_t length) {
        if (length!=baseBytes && length!=baseBytes+fieldBytes) return false;
        bytes=size_t(length);
        return true;
    }
    std::byte* slot{};
    int32_t sequence{};
    bool loading{};
    uint64_t mask{};
    std::span<const std::byte> answer;
    VkBuffer stage{};
    VkDeviceMemory upload{};
    void* cpu{};
    bool initialized{};
#ifdef VK_USE_PLATFORM_WIN32_KHR
    HANDLE request{}, replyEvent{};
#endif

    // Pairs with VarHandle.getAcquire/setRelease in Panel.java. The owner
    // of this one slot changes only after its complete message is visible.
    static_assert(std::atomic_ref<int32_t>::is_always_lock_free);
    std::atomic_ref<int32_t> word(int offset) const {
        return std::atomic_ref(*reinterpret_cast<int32_t*>(slot+offset));
    }
    int32_t read(int offset) const { return word(offset).load(std::memory_order_acquire); }
    void publish(int offset,int32_t value) { word(offset).store(value,std::memory_order_release); }
    void disconnect() {
        if (!slot) return;
        publish(20,1);
#ifdef VK_USE_PLATFORM_WIN32_KHR
        if (request) {
            SetEvent(request);
            CloseHandle(request);
        }
        if (replyEvent) CloseHandle(replyEvent);
        request=replyEvent=nullptr;
        UnmapViewOfFile(slot);
#else
        munmap(slot,bytes);
#endif
        slot=nullptr;
        answer={};
    }
    bool exchange() {
        auto n=int32_t(packet.size());
        std::memcpy(slot+12,&n,4);
        std::memcpy(slot+header,packet.data(),packet.size());
        packet={};
        publish(0,++sequence);
        // Intel WGL can take over 500 ms to finish a draw even after the
        // cockpit opens. Keep ordinary replies below the pilot's 1 s deadman.
        const auto timeout = sequence==1 || loading ? 3000 : 750;
#ifdef VK_USE_PLATFORM_WIN32_KHR
        // Consume one auto-reset event per publication, even for an instant reply.
        if (!SetEvent(request) || WaitForSingleObject(replyEvent,timeout)!=WAIT_OBJECT_0
            || read(4)!=sequence) return false;
#else
        using Wall=std::chrono::steady_clock;
        auto until=Wall::now()+std::chrono::milliseconds(timeout);
        while (read(4)!=sequence) {
            if (read(8)<0 || Wall::now()>until) return false;
#ifdef VK_USE_PLATFORM_XCB_KHR
            if (read(48)==-1) {
                // The panel has yielded only the unused tail of this message, until the length is published.
                int32_t size=clipboardText(window,{slot+header+n,std::min<size_t>(65536,limit-n)});
                publish(48,size);
            }
#endif
            std::this_thread::sleep_for(std::chrono::microseconds(400));
        }
#endif
        std::memcpy(&n,slot+16,4);
        if (n<0 || n>65536) throw std::runtime_error("Invalid panel response");
        answer={slot+header,size_t(n)};
        std::memcpy(&mask,slot+24,8);
        std::memcpy(cpu,slot+header+limit,panel.width*panel.height*4);
        return true;
    }
public:
    void connect(const char* path) {
#ifdef VK_USE_PLATFORM_WIN32_KHR
        // The JVM passes an ASCII filename relative to the private session directory.
        auto file=CreateFileA(path,GENERIC_READ | GENERIC_WRITE,FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                              nullptr,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,nullptr);
        if (file==INVALID_HANDLE_VALUE) throw std::runtime_error("Cannot open panel mapping");
        LARGE_INTEGER size{};
        auto mapping=GetFileSizeEx(file,&size) && layoutSize(size.QuadPart) ?
                CreateFileMappingW(file,nullptr,PAGE_READWRITE,0,0,nullptr) : nullptr;
        CloseHandle(file);
        if (!mapping) throw std::runtime_error("Invalid panel mapping");
        slot=static_cast<std::byte*>(MapViewOfFile(mapping,FILE_MAP_ALL_ACCESS,0,0,bytes));
        CloseHandle(mapping);
        if (slot) publish(40,static_cast<int32_t>(GetCurrentProcessId()));
#else
        int fd=::open(path,O_RDWR|O_CLOEXEC);
        if (fd<0) throw std::runtime_error("Cannot open panel mapping");
        struct stat st{};
        void* addr= fstat(fd,&st)==0 && layoutSize(st.st_size) ?
            mmap(nullptr,bytes,PROT_READ|PROT_WRITE,MAP_SHARED,fd,0) : MAP_FAILED;
        ::close(fd);
        if (addr!=MAP_FAILED) slot=static_cast<std::byte*>(addr);
#endif
        if (!slot) throw std::runtime_error("Cannot map panel");
    }
    bool active() const override { return slot; }
    bool running() override {
        if (!slot) return false;
        auto state=read(8);
#ifdef VK_USE_PLATFORM_WIN32_KHR
        if (state>0 && !request) {
            uint64_t id;
            std::memcpy(&id,slot+32,sizeof id);
            auto name="Local\\SSP-panel-"+std::to_string(id);
            request=OpenEventA(EVENT_MODIFY_STATE,FALSE,(name+"-request").c_str());
            replyEvent=OpenEventA(SYNCHRONIZE,FALSE,(name+"-reply").c_str());
            if (!request || !replyEvent) {
                std::cerr << "Cannot open Win32 panel events\n";
                state=-1;
            }
        }
#endif
        if (state<0) disconnect();
        return state>0;
    }
    bool matches(VkPhysicalDevice) const override { return true; }
    uint64_t reply() const override { return mask; }
    std::span<const std::byte> response() const override { return answer; }
    void frame(std::span<const std::byte> bytesIn, bool startup=false) override {
        if (bytesIn.size()>limit) throw std::runtime_error("Oversized panel input");
        uint32_t flags{};
        if (bytesIn.size()>=36) std::memcpy(&flags,bytesIn.data()+32,4);
        panel=flags&256 ? VkExtent2D{1280,800} : VkExtent2D{1024,640};
        loading=startup;
        packet=bytesIn;
    }
    template<class Scene>
    void open(Scene& scene,uint32_t,VkExtent2D size) {
        if (size.width!=1024 || size.height!=640) throw std::runtime_error("Unexpected panel size");
        dev=scene.device;
#ifdef VK_USE_PLATFORM_XCB_KHR
        window=scene.window->id;
#endif
        premultiplied=true;
        scene.makeImage({1280,800,1},VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,image,memory,view);
        scene.buffer(stage,upload,pixels,VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        checkVk(vkMapMemory(dev,upload,0,VK_WHOLE_SIZE,0,&cpu));
    }
    template<class Scene,class Path>
    void effects(Scene& scene,const Path& dir,VkGraphicsPipelineCreateInfo info) {
        if (bytes>baseBytes) field.open(scene,dir,info);
    }
    template<class Scene>
    void resize(Scene& scene) { field.resize(scene); }
    bool receive() {
        mask=0;
        if (exchange()) return true;
        std::cerr << "Panel stopped responding at frame " << sequence << '\n';
        disconnect();
        return false;
    }
    bool distort(VkCommandBuffer cmd,VkImage source,VkRenderingInfo rendering) {
        if (bytes==baseBytes) return false;
        float scale;
        std::memcpy(&scale,slot+44,4);
        return field.draw(cmd,source,rendering,scale,{slot+baseBytes,fieldBytes});
    }
    void draw(VkQueue,VkCommandPool,VkCommandBuffer cmd,VkImage source,VkRenderingInfo rendering) override {
        constexpr auto ignored=VK_QUEUE_FAMILY_IGNORED;
        constexpr auto from=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, to=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        constexpr auto color=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        constexpr VkImageSubresourceRange range{VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        VkImageMemoryBarrier copy{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,nullptr,
            initialized ? VkAccessFlags(VK_ACCESS_SHADER_READ_BIT) : 0u,VK_ACCESS_TRANSFER_WRITE_BIT,
            initialized ? to : VK_IMAGE_LAYOUT_UNDEFINED,from,ignored,ignored,image,range};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0,0,nullptr,0,nullptr,1,&copy);
        VkBufferImageCopy region{.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1},.imageExtent={panel.width,panel.height,1}};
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
        compose(cmd,rendering,false,panel);
        initialized=true;
    }
    void sync(VkSubmitInfo&) override {}
    void close() override {
        disconnect();
        field.close();
        if (!dev) return;
        if (cpu) vkUnmapMemory(dev,upload);
        vkDestroyBuffer(dev,stage,nullptr);
        vkFreeMemory(dev,upload,nullptr);
        release();
    }
    ~MappedLayer() { close(); }
};
}
