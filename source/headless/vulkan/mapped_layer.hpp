#pragma once
#include "gl_warp.hpp"
#ifdef VK_USE_PLATFORM_WIN32_KHR
#include "win_panel.hpp"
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
class MappedLayer final : public Composite {
    std::span<const std::byte> packet;
    static constexpr size_t header=128, chunk=4<<20, control=header+chunk;
    VkExtent2D panel{};
    size_t pixels{};
    bool ripples{};
    WarpPass field;
    // The control block stays mapped for the lifetime of the two processes.
    // The receiver releases its pixel view before requesting a different extent.
    std::byte* rgba{};
    std::string pixelPath;
    void unmapPixels() {
        if (!rgba) return;
#ifdef VK_USE_PLATFORM_WIN32_KHR
        UnmapViewOfFile(rgba);
#else
        munmap(rgba-header,header+pixels*(ripples?2:1));
#endif
        rgba=nullptr;
    }

#ifdef VK_USE_PLATFORM_WIN32_KHR
    static std::byte* mapFile(const char* path,size_t bytes,bool output) {
        auto file=CreateFileA(path,output ? GENERIC_READ : GENERIC_READ | GENERIC_WRITE,
            FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,nullptr,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,nullptr);
        if (file==INVALID_HANDLE_VALUE) return nullptr;
        LARGE_INTEGER size{};
        auto mapping=GetFileSizeEx(file,&size) && uint64_t(size.QuadPart)>=bytes ?
            CreateFileMappingW(file,nullptr,output ? PAGE_READONLY : PAGE_READWRITE,0,0,nullptr) : nullptr;
        CloseHandle(file);
        if (!mapping) return nullptr;
        auto data=MapViewOfFile(mapping,output ? FILE_MAP_READ : FILE_MAP_ALL_ACCESS,0,0,bytes);
        CloseHandle(mapping);
        return static_cast<std::byte*>(data);
    }
#else
    static std::byte* mapFile(const char* path,size_t bytes,bool output) {
        int fd=::open(path,(output ? O_RDONLY : O_RDWR)|O_CLOEXEC);
        if (fd<0) return nullptr;
        // The pixel region follows the control block in the same memfd. Map from a page boundary.
        size_t offset=output ? chunk : 0;
        if (output) bytes+=header;
        struct stat st{};
        void* addr=fstat(fd,&st)==0 && uint64_t(st.st_size)>=offset+bytes ?
            mmap(nullptr,bytes,output ? PROT_READ : PROT_READ|PROT_WRITE,MAP_SHARED,fd,offset) : MAP_FAILED;
        ::close(fd);
        return addr==MAP_FAILED ? nullptr : static_cast<std::byte*>(addr)+(output?header:0);
    }
#endif
    std::byte* slot{};
    int32_t sequence{};
    using Wall = std::chrono::steady_clock;
    Wall::time_point deadline;
    bool loading{};
    std::span<const std::byte> answer;
    VkBuffer stage{};
    VkDeviceMemory upload{};
    void* cpu{};
    bool initialized{};
#ifdef VK_USE_PLATFORM_WIN32_KHR
    HANDLE request{}, replyEvent{};
    SharedTarget target;
    bool shared{};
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
        unmapPixels();
#ifdef VK_USE_PLATFORM_WIN32_KHR
        if (request) {
            SetEvent(request);
            CloseHandle(request);
        }
        if (replyEvent) CloseHandle(replyEvent);
        request=replyEvent=nullptr;
        UnmapViewOfFile(slot);
#else
        munmap(slot,control);
#endif
        slot=nullptr;
        packet={};
        answer={};
    }
    void sendPart() {
        // Word 12 counts all remaining bytes, including those in the current chunk.
        auto count=std::min(packet.size(),chunk);
        std::memcpy(slot+header,packet.data(),count);
        publish(12,int32_t(packet.size()));
        publish(0,++sequence);
        // Intel WGL can take over 500 ms to finish a draw even after the
        // cockpit opens. Keep ordinary replies below the pilot's 1 s deadman.
        deadline=Wall::now()+std::chrono::milliseconds(sequence==1 || loading ? 3000 : 750);
#ifdef VK_USE_PLATFORM_WIN32_KHR
        if (!SetEvent(request)) throw std::runtime_error("Cannot notify the display");
#endif
    }
    bool waitPart() {
#ifdef VK_USE_PLATFORM_WIN32_KHR
        auto left=std::chrono::ceil<std::chrono::milliseconds>(deadline-Wall::now()).count();
        auto timeout=left>0 ? DWORD(left) : 0;
        // Consume one auto-reset event per publication, even for an instant reply.
        if (WaitForSingleObject(replyEvent,timeout)!=WAIT_OBJECT_0
            || read(4)!=sequence) return false;
#else
        while (read(4)!=sequence) {
            if (read(8)<0 || Wall::now()>deadline) return false;
            std::this_thread::sleep_for(std::chrono::microseconds(400));
        }
#endif
        return true;
    }
    template<class Scene>
    bool exchange(Scene& scene,bool present) {
        for (;;) {
            if (!waitPart()) return false;
            packet=packet.subspan(std::min(packet.size(),chunk));
            if (packet.empty()) break;
            sendPart();
        }
        auto n=read(16);
        if (n<0 || n>65536) throw std::runtime_error("Invalid panel response");
        answer={slot+header,size_t(n)};
        if (!present) return true; // Input only, even after the surface has gone away.
#ifdef VK_USE_PLATFORM_WIN32_KHR
        shared=read(116)!=0;
        if (shared) {
            if (!target.active()) throw std::runtime_error("Missing shared panel target");
            if (!initialized) std::cerr<<"Drawing the panel through a shared texture\n";
            return true;
        }
#endif
        if (!rgba) {
            rgba=mapFile(pixelPath.c_str(),pixels*(ripples?2:1),true);
            if (!rgba) throw std::runtime_error("Cannot map panel pixels");
            scene.buffer(stage,upload,pixels,VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            checkVk(vkMapMemory(dev,upload,0,VK_WHOLE_SIZE,0,&cpu));
        }
        std::memcpy(cpu,rgba,pixels);
        return true;
    }
public:
    static constexpr int frameHeader=60;
#ifdef VK_USE_PLATFORM_WIN32_KHR
    bool offerSharing(VkPhysicalDevice gpu,uint32_t index) {
        return active() && !ripples && target.available(gpu,index);
    }

    void synchronize(VkSubmitInfo& submit) {target.sync(submit);}
#endif
    void connect(const char* path) {
        slot=mapFile(path,control,false);
        if (!slot) throw std::runtime_error("Cannot map panel");
        pixelPath=path;
#ifdef VK_USE_PLATFORM_WIN32_KHR
        // Windows cannot extend a file that has a live mapping. Keep only the pixels separate.
        pixelPath+=".rgba";
        publish(40,static_cast<int32_t>(GetCurrentProcessId()));
#endif
        ripples=read(60)!=0;
    }
    bool active() const { return slot; }
    bool pending() const { return !packet.empty(); }
    int32_t textureUnits() const { return read(48); }
    int32_t attributeLimit() const { return read(52); }
    bool running() {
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
    std::span<const std::byte> response() const { return answer; }
    void frame(std::span<const std::byte> bytesIn, bool startup, bool present) {
        VkExtent2D size{};
        if (bytesIn.size()<frameHeader) throw std::runtime_error("Short FLC1 header");
        std::memcpy(&size,bytesIn.data()+40,sizeof size);
        if (present && (size.width!=panel.width || size.height!=panel.height))
            throw std::runtime_error("FLC1 does not match the acquired window");
        loading=startup || !initialized;
        if (pending()) throw std::logic_error("Previous panel frame still in use");
        packet=bytesIn;
        // The GL player can start while this process prepares the world.
        sendPart();
    }
    void releaseUpload() {
        if (cpu) vkUnmapMemory(dev,upload);
        cpu=nullptr;
        vkDestroyBuffer(dev,std::exchange(stage,{}),nullptr);
        vkFreeMemory(dev,std::exchange(upload,{}),nullptr);
    }
    template<class Scene>
    void open(Scene& scene,VkExtent2D size) {
        dev=scene.device;
        premultiplied=true;
        resize(scene);
        // Sequence zero supplies geometry for RC10 before it constructs any widgets.
        std::memcpy(slot+header+40,&size,sizeof size);
        publish(12,frameHeader);
    }
    template<class Scene,class Path>
    void effects(Scene& scene,const Path& dir,VkGraphicsPipelineCreateInfo info) {
        if (ripples) field.open(scene,dir,info);
    }
    template<class Scene>
    void resize(Scene& scene) {
        if (!active()) return;
        unmapPixels();
        releaseUpload();
#ifdef VK_USE_PLATFORM_WIN32_KHR
        target.reset();
#endif
        releaseImage(dev,image,memory,view);
        panel=scene.renderExtent;
        pixels=size_t(panel.width)*panel.height*4;
#ifdef VK_USE_PLATFORM_WIN32_KHR
        try {
            target.open(scene,slot,panel,image,memory,view);
        } catch (const std::runtime_error& failure) {
            // The driver can reject a specific extent even if it supports the format.
            target.reset();
            releaseImage(dev,image,memory,view);
            std::cerr<<"Cannot export panel texture, using mapped RGBA. "<<failure.what()<<'\n';
        }
#endif
        if (!image) scene.makeImage({panel.width,panel.height,1},VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,image,memory,view);
        initialized=false;
        bindImage();
        field.resize(scene);
    }
    template<class Scene>
    bool receive(Scene& scene,bool present=true) {
        if (exchange(scene,present)) return true;
        std::cerr << "Panel stopped responding at frame " << sequence << '\n';
        disconnect();
        return false;
    }
    bool distort(VkCommandBuffer cmd,VkImage source,VkRenderingInfo rendering) {
        if (!ripples) return false;
        float scale;
        std::memcpy(&scale,slot+44,4);
        return field.draw(cmd,source,rendering,scale,{rgba+pixels,pixels});
    }
    void draw(VkCommandBuffer cmd,VkImage source,VkRenderingInfo rendering) {
#ifdef VK_USE_PLATFORM_WIN32_KHR
        if (shared) {
            target.acquire(cmd,image,source);
            compose(cmd,rendering);
            target.release(cmd,image);
            initialized=true;
            return;
        }
#endif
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
        compose(cmd,rendering);
        initialized=true;
    }
    void close() {
        disconnect();
        field.close();
        if (!dev) return;
        releaseUpload();
#ifdef VK_USE_PLATFORM_WIN32_KHR
        target.reset();
#endif
        release();
    }
    ~MappedLayer() { close(); }
};
}
