// Offscreen Vulkan 1.3. stdout is a sequence of P6 RGB images.
// build.sh OUT --window adds --stream/--views --window. GPU blit to the window, silent unless
// --no-readback is explicit, in which case the same uint32 completion counts go to stdout.
// Single frame: [TXR1] count instances. Camera on command line.
// --stream: 0 or TXR1 once, then (x y span count instances)*. All words are little endian.
// --views [--atlas] [--profile] [--no-readback] x y span: HLV1/2 snapshots, HLV3 adds arcs, HLV4 debris, HLV5 sized events.
// --views --follow RUN [--battle N] [--timeout-ms N] reads live snapshots, --atlas on stdin or --materials from RUN.
// --views --interpolate N: present N equal steps per short pair, including the later snapshot.
// --atlas prefixes HLV2 with TXR1 then count + sorted (id, x, y, w, h) rectangles.
// --stream --no-readback: same input, one uint32 instance count after each completed frame.
// --stream --profile: add warm-frame host and queue timings to stderr, with either output mode.
// style.w is the shield arc for glyph 2. In scene batches -1 selects additive blending.
#if defined(VK_USE_PLATFORM_XCB_KHR) || defined(VK_USE_PLATFORM_WIN32_KHR)
#define SCENE_WINDOW
#endif
#ifdef VK_USE_PLATFORM_WIN32_KHR
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#endif
#ifdef VK_USE_PLATFORM_WIN32_KHR
#include "views.hpp"
#else
#include "latest.hpp"
#include "gl_layer.hpp"
#endif
#include <optional>
#include <unordered_map>
#include <algorithm>
#include <vulkan/vulkan.h>
#include <bit>
#include <cmath>
#include <chrono>
#include <cstring>
#include <string_view>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <thread>
#include <vector>

constexpr unsigned width = 1024, height = 640;
constexpr uint32_t txr1 = 0x31525854;
using Clock = std::chrono::steady_clock;
using Milliseconds = std::chrono::duration<double, std::milli>;
constexpr VkFormat rgbaFormat = VK_FORMAT_R8G8B8A8_UNORM;

static void check(VkResult r) {
    if (r != VK_SUCCESS) throw std::runtime_error("Vulkan error " + std::to_string(r));
}

#ifdef SCENE_WINDOW
#include "window.hpp"
#endif

#include "background.hpp"
#include "jumps.hpp"
#include "campaign_details.hpp"
#include "mapped_layer.hpp"

struct Scene {
    struct Camera { float x, y, scaleX, scaleY, pixel; };
    VkFormat outputFormat = rgbaFormat;
#ifdef SCENE_WINDOW
    std::optional<Window> window;
#endif
    glbridge::MappedLayer panels;
#ifndef VK_USE_PLATFORM_WIN32_KHR
    glbridge::Layer external;
#endif
    glbridge::Overlay* layer=&panels;
    VkInstance api{};
    VkPhysicalDevice gpu{};
    VkDevice device{};
    VkQueue queue{};
    VkCommandPool pool{};
    VkCommandBuffer cmd{};
    VkFence ready{};
    void *vertices{}, *rgba{};
    std::vector<char> rgb;
    bool first = true, readback = true, profile = false, imageReady{};
    Milliseconds uploadTime{}, recordTime{}, submitTime{}, packTime{}, outputTime{};
    VkQueryPool timestamps{};
    uint64_t timestampMask{};
    double msPerTick{}, renderTime{}, copyTime{};
    VkPipelineLayout layout{};
    VkPipeline pipeline{}, additive{};
    VkShaderModule vert{}, frag{};
    VkPipeline globe{}, glow{}, alphaMask{}, copyAlpha{}, multiplyAlpha{}, destination{};
    std::unordered_map<uint32_t,VkPipeline> worldPipelines;
    VkShaderModule planetVert{}, planetFrag{};
    VkExtent2D renderExtent{width,height}, projection{width,height};
    VkImage image{};
    VkImageView view{};
    VkBuffer instances{}, pixels{};
    VkDeviceMemory texture{}, upload{}, download{};
    VkExtent3D atlasSize{};
    VkBuffer staging{};
    VkImage atlas{};
    VkImageView atlasView{};
    VkDeviceMemory staged{}, atlasMemory{};
    VkSampler sampler{};
    bool dynamicAtlas{}, resized{};
    uint32_t cursorX{}, cursorY{}, rowHeight{};
    std::vector<VkBufferImageCopy> patches;
    VkDescriptorSetLayout bindings{};
    VkDescriptorPool descriptors{};
    VkDescriptorSet set{};
    uint32_t stride = sizeof(Instance);
    std::vector<char> packed;
    struct Run {
        uint32_t first,count;
        VkPipeline pipe;
        enum Kind { sprite,separate,icon } kind=sprite;
        uint32_t vertices=6;
    };
    std::vector<Run> runs;

    ~Scene() {
        if (device) {
            vkDeviceWaitIdle(device);
            layer->close();
#ifdef SCENE_WINDOW
            if (window) {
                vkDestroySemaphore(device, window->acquired, nullptr);
                vkDestroySwapchainKHR(device, window->chain, nullptr);
            }
#endif
            if (vertices) vkUnmapMemory(device, upload);
            if (rgba) vkUnmapMemory(device, download);
            vkDestroyFence(device, ready, nullptr);
            vkDestroyCommandPool(device, pool, nullptr);
            vkDestroyQueryPool(device, timestamps, nullptr);
            vkDestroyPipeline(device, pipeline, nullptr);
            vkDestroyPipeline(device, additive, nullptr);
            vkDestroyPipeline(device, globe, nullptr);
            vkDestroyPipeline(device, glow, nullptr);
            for (auto [key,handle]:worldPipelines) vkDestroyPipeline(device,handle,nullptr);
            vkDestroyPipeline(device, alphaMask, nullptr);
            vkDestroyPipeline(device, copyAlpha, nullptr);
            vkDestroyPipeline(device, multiplyAlpha, nullptr);
            vkDestroyPipeline(device, destination, nullptr);
            vkDestroyShaderModule(device, planetVert, nullptr);
            vkDestroyShaderModule(device, planetFrag, nullptr);
            vkDestroyPipelineLayout(device, layout, nullptr);
            vkDestroyDescriptorPool(device, descriptors, nullptr);
            vkDestroyDescriptorSetLayout(device, bindings, nullptr);
            vkDestroySampler(device, sampler, nullptr);
            vkDestroyImageView(device, atlasView, nullptr);
            vkDestroyImage(device, atlas, nullptr);
            vkDestroyBuffer(device, staging, nullptr);
            vkDestroyShaderModule(device, vert, nullptr);
            vkDestroyShaderModule(device, frag, nullptr);
            glbridge::releaseImage(device,image,texture,view);
            vkDestroyBuffer(device, instances, nullptr);
            vkDestroyBuffer(device, pixels, nullptr);
            for (auto mem : {upload, download, staged, atlasMemory}) vkFreeMemory(device, mem, nullptr);
            vkDestroyDevice(device, nullptr);
        }
#ifdef SCENE_WINDOW
        if (window && window->surface) vkDestroySurfaceKHR(api, window->surface, nullptr);
#endif
        if (api) vkDestroyInstance(api, nullptr);
    }

    void open() {
        VkApplicationInfo app{.sType=VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion=VK_API_VERSION_1_3};
        VkInstanceCreateInfo info{.sType=VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo=&app};
#ifdef SCENE_WINDOW
        const char* extensions[] = {VK_KHR_SURFACE_EXTENSION_NAME, Window::extension};
        if (window) {
            info.enabledExtensionCount = 2;
            info.ppEnabledExtensionNames = extensions;
        }
#endif
        check(vkCreateInstance(&info, nullptr, &api));
#ifdef SCENE_WINDOW
        if (window) window->attach(api);
#endif
        uint32_t count = 0;
        check(vkEnumeratePhysicalDevices(api, &count, nullptr));
        std::vector<VkPhysicalDevice> devices(count);
        check(vkEnumeratePhysicalDevices(api, &count, devices.data()));
        for (auto candidate : devices) {
            VkPhysicalDeviceProperties props;
            vkGetPhysicalDeviceProperties(candidate, &props);
            if (props.apiVersion < VK_API_VERSION_1_3) continue;
            if (layer->active() && !layer->matches(candidate)) continue;
            VkPhysicalDeviceDynamicRenderingFeatures dyn{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES};
            VkPhysicalDeviceFeatures2 features{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2, &dyn};
            vkGetPhysicalDeviceFeatures2(candidate, &features);
            if (!dyn.dynamicRendering) continue;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &count, nullptr);
            std::vector<VkQueueFamilyProperties> families(count);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &count, families.data());
            for (uint32_t i = 0; i < count; ++i) {
                if (!(families[i].queueFlags & VK_QUEUE_GRAPHICS_BIT)) continue;
#ifdef SCENE_WINDOW
                if (window && !window->supported(candidate, i, outputFormat)) continue;
#endif
                gpu = candidate;
                float priority = 1;
                VkDeviceQueueCreateInfo q{.sType=VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
                    .queueFamilyIndex=i, .queueCount=1, .pQueuePriorities=&priority};
                VkDeviceCreateInfo create{.sType=VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
                    .pNext=&dyn, .queueCreateInfoCount=1, .pQueueCreateInfos=&q};
                const char* names[3]{};
#ifdef SCENE_WINDOW
                if (window) names[create.enabledExtensionCount++] = VK_KHR_SWAPCHAIN_EXTENSION_NAME;
#endif
#ifndef VK_USE_PLATFORM_WIN32_KHR
                if (layer==&external)
                    for (auto name : glbridge::Layer::deviceExtensions) names[create.enabledExtensionCount++] = name;
#endif
                create.ppEnabledExtensionNames = names;
                check(vkCreateDevice(gpu, &create, nullptr, &device));
                vkGetDeviceQueue(device, i, 0, &queue);
#ifdef SCENE_WINDOW
                if (window) {
#ifdef VK_USE_PLATFORM_XCB_KHR
                    // Finish X11 surface setup before allowing the window to be
                    // closed. Destroying it during the first WSI import can lose the driver.
                    window->create(gpu,device);
                    window->show();
#endif
                    if (window->controls) projection=renderExtent=window->initialSize();
                }
#endif
#ifndef VK_USE_PLATFORM_WIN32_KHR
                if (layer==&external) external.open(*this,i,renderExtent);
#endif
                if (panels.active()) panels.open(*this,i,renderExtent);
                VkCommandPoolCreateInfo commands{.sType=VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .queueFamilyIndex=i};
                check(vkCreateCommandPool(device, &commands, nullptr, &pool));
                const auto bits = families[i].timestampValidBits;
                if (profile && bits) {
                    timestampMask = UINT64_MAX >> (64 - bits);
                    msPerTick = props.limits.timestampPeriod * 1e-6;
                    VkQueryPoolCreateInfo queries{.sType=VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO,
                        .queryType=VK_QUERY_TYPE_TIMESTAMP, .queryCount=3};
                    check(vkCreateQueryPool(device, &queries, nullptr, &timestamps));
                }
                std::cerr << "Vulkan " << props.deviceName << '\n';
                return;
            }
        }
        if (layer->active()) throw std::runtime_error("No Vulkan GPU matching GL device, driver, FD and surface");
        throw std::runtime_error("Need Vulkan 1.3 graphics with dynamic rendering");
    }

    void allocate(VkMemoryRequirements req, VkMemoryPropertyFlags flags, VkDeviceMemory& memory,
                  VkMemoryPropertyFlags prefer = 0) {
        VkPhysicalDeviceMemoryProperties props;
        vkGetPhysicalDeviceMemoryProperties(gpu, &props);
        uint32_t index = props.memoryTypeCount;
        for (uint32_t i = 0; i < props.memoryTypeCount; ++i) {
            if (!(req.memoryTypeBits & (1u << i)) || (props.memoryTypes[i].propertyFlags & flags) != flags) continue;
            index = i;
            if ((props.memoryTypes[i].propertyFlags & prefer) == prefer) break;
        }
        if (index == props.memoryTypeCount) throw std::runtime_error("No suitable memory type");
        VkMemoryAllocateInfo info{.sType=VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
            .allocationSize=req.size, .memoryTypeIndex=index};
        check(vkAllocateMemory(device, &info, nullptr, &memory));
    }

    void buffer(VkBuffer& buf, VkDeviceMemory& mem, size_t bytes, VkBufferUsageFlags usage,
                bool hostReads=false) {
        VkBufferCreateInfo info{.sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size=bytes, .usage=usage};
        check(vkCreateBuffer(device, &info, nullptr, &buf));
        VkMemoryRequirements req;
        vkGetBufferMemoryRequirements(device, buf, &req);
        allocate(req, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, mem,
                 hostReads ? VK_MEMORY_PROPERTY_HOST_CACHED_BIT : 0);
        check(vkBindBufferMemory(device, buf, mem, 0));
    }

    void makeImage(VkExtent3D size, VkImageUsageFlags usage, VkImage& img, VkDeviceMemory& memory,
                   VkImageView& iview, VkFormat imageFormat = rgbaFormat) {
        VkImageCreateInfo target{.sType=VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO, .imageType=VK_IMAGE_TYPE_2D,
            .format=imageFormat, .extent=size, .mipLevels=1, .arrayLayers=1, .samples=VK_SAMPLE_COUNT_1_BIT, .usage=usage};
        check(vkCreateImage(device, &target, nullptr, &img));
        VkMemoryRequirements req;
        vkGetImageMemoryRequirements(device, img, &req);
        allocate(req, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, memory);
        check(vkBindImageMemory(device, img, memory, 0));
        VkImageViewCreateInfo iv{.sType=VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO, .image=img,
            .viewType=VK_IMAGE_VIEW_TYPE_2D, .format=imageFormat, .subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1}};
        check(vkCreateImageView(device, &iv, nullptr, &iview));
    }

    void flightAtlas(Views& views) {
        VkPhysicalDeviceProperties props;
        vkGetPhysicalDeviceProperties(gpu, &props);
        atlasSize.depth=1;
        views.repack({},props.limits.maxImageDimension2D,atlasSize.width,atlasSize.height);
        createAtlas([](void* dst,size_t bytes) { std::memset(dst,0,bytes); }, true);
    }

#ifndef VK_USE_PLATFORM_WIN32_KHR
    static uint32_t word() {
        uint32_t v;
        if (!std::cin.read(reinterpret_cast<char*>(&v), 4)) throw std::runtime_error("Truncated header");
        return v;
    }

    void readAtlas(Views& views, Latest* source) {
        VkPhysicalDeviceProperties props;
        vkGetPhysicalDeviceProperties(gpu, &props);
        auto limit = props.limits.maxImageDimension2D;
        if (source) {
            atlasSize.depth = 1;
            // On-demand publication starts with an empty index. The first visible IDs
            // are already committed together before the first snapshot we open.
            auto initial = source->index(true);
            if (initial.empty()) initial = source->index(false);
            views.repack(std::move(initial), std::min(limit,16384u), atlasSize.width, atlasSize.height);
        } else {
            uint32_t id = word();
            atlasSize = {word(), word(), 1};
            if (!id || !atlasSize.width || !atlasSize.height || atlasSize.width > limit || atlasSize.height > limit)
                throw std::runtime_error("Invalid TXR1 image");
        }
        createAtlas([&](void* dst,size_t bytes) {
            if (!source) {
                std::cin.read(static_cast<char*>(dst),bytes);
                return;
            }
            std::memset(dst,0,bytes);
            for (auto r : views.regions()) {
                auto img=source->load(r);
                writeRegion(dst,r,img.pitch,img.pixels.data());
            }
        });
        if (!source && !std::cin) throw std::runtime_error("Truncated packet");
    }
#endif

    template<class Fill>
    void createAtlas(Fill fill, bool flight=false) {
        auto bytes = size_t(atlasSize.width) * atlasSize.height * 4;
        // Mip generation and shelf growth both read back the live atlas on the CPU.
        buffer(staging, staged, bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, dynamicAtlas);
        void* dst;
        check(vkMapMemory(device, staged, 0, VK_WHOLE_SIZE, 0, &dst));
        fill(dst,bytes);
        vkUnmapMemory(device, staged);
        makeImage(atlasSize, VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT, atlas, atlasMemory, atlasView);

        liveAtlas = flight;
        auto filter = flight ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
        VkSamplerCreateInfo si{.sType=VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO,
            .magFilter=filter, .minFilter=filter,
            .addressModeU=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
            .addressModeV=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE,
            .addressModeW=VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE};
        check(vkCreateSampler(device, &si, nullptr, &sampler));
        constexpr auto type = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        constexpr auto storage = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        VkDescriptorSetLayoutBinding binding[] = {{0,type,1,VK_SHADER_STAGE_FRAGMENT_BIT,nullptr},
                                                  {1,storage,1,VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT,nullptr}};
        VkDescriptorSetLayoutCreateInfo layoutInfo{.sType=VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,
            .bindingCount=2, .pBindings=binding};
        check(vkCreateDescriptorSetLayout(device, &layoutInfo, nullptr, &bindings));
        VkDescriptorPoolSize size[] = {{type,1}, {storage,1}};
        VkDescriptorPoolCreateInfo poolInfo{.sType=VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
            .maxSets=1, .poolSizeCount=2, .pPoolSizes=size};
        check(vkCreateDescriptorPool(device, &poolInfo, nullptr, &descriptors));
        VkDescriptorSetAllocateInfo alloc{.sType=VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
            .descriptorPool=descriptors, .descriptorSetCount=1, .pSetLayouts=&bindings};
        check(vkAllocateDescriptorSets(device, &alloc, &set));
        bindAtlas();
        cursorY = atlasSize.height;
    }

    void bindAtlas() {
        constexpr auto type = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        VkDescriptorImageInfo info{sampler, atlasView, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet write{.sType=VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet=set,
            .descriptorCount=1, .descriptorType=type, .pImageInfo=&info};
        vkUpdateDescriptorSets(device, 1, &write, 0, nullptr);
    }

    void writeRegion(void* dst, Views::Rect r, uint32_t pitch, const uint32_t* src) {
        for (size_t y=0; y<r.h; y++)
            std::memcpy(static_cast<uint32_t*>(dst) + (r.y+y)*atlasSize.width+r.x, src + y*pitch, r.w*4);
    }

#ifndef VK_USE_PLATFORM_WIN32_KHR
    void update(Views& views, Latest& source) {
        for (auto r : source.index(false)) {
            if (auto old = views.material(r.id)) {
                if (old->w != r.w || old->h != r.h) throw std::runtime_error("Changed live material");
                continue;
            }
            auto img = source.load(r);
            append(views, r, img.pitch, img.pixels.data());
        }
    }

#endif
    void queueRegion(Views::Rect region) {
        auto pitch=atlasSize.width;
        VkDeviceSize offset=4*(VkDeviceSize(region.y)*pitch+region.x);
        patches.push_back({.bufferOffset=offset, .bufferRowLength=pitch,
            .imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1}, .imageOffset={int(region.x),int(region.y),0},
            .imageExtent={region.w,region.h,1}});
    }

    // Multiple poses can arrive before presentation. The staging mirror
    // only needs one copy of the last contents of each rectangle.
    void patch(Views::Rect region, const uint32_t* pixels) {
        void* dst;
        check(vkMapMemory(device, staged, 0, VK_WHOLE_SIZE, 0, &dst));
        writeRegion(dst,region,region.w,pixels);
        vkUnmapMemory(device, staged);
        if (resized) return;
        for (const auto& pending:patches)
            if (pending.imageOffset.x==int(region.x) && pending.imageOffset.y==int(region.y)) return;
        queueRegion(region);
    }

    // Append on shelves. Keep existing UV origins until a repack. Grow the staging area
    // geometrically and only upload individual regions between growth steps.
    void append(Views& views, Views::Rect region, uint32_t pitch, const uint32_t* src) {
        auto id=region.id, w=region.w, h=region.h;
        VkPhysicalDeviceProperties props;
        vkGetPhysicalDeviceProperties(gpu, &props);
        auto limit = std::min(16384u, props.limits.maxImageDimension2D);
        // The 1x1 image for an empty capture is a placeholder, not a row.
        if (views.emptyAtlas()) cursorY = 0;
        // Grow a partially filled row only as needed up to the usual shelf width.
        auto shelf = std::min({1024u, limit, std::bit_ceil(cursorX + w)});
        auto wide = views.emptyAtlas() ? w : std::max({atlasSize.width, shelf, std::bit_ceil(w)});
        if (cursorX + w > wide) {
            cursorY += rowHeight;
            cursorX = rowHeight = 0;
        }
        auto high = cursorY+h<=atlasSize.height ? atlasSize.height : std::bit_ceil(cursorY+h);
        // Leave one shelf below a large first flight image. Otherwise a 17 px star
        // immediately doubles both staging and device allocations for a 2K sky.
        if (liveAtlas && views.emptyAtlas() && high>=1024 && high+256<=limit && uint64_t(wide)*(high+256)<=(32u<<20))
            high+=256;
        bool compact = wide > limit || high > limit || uint64_t(wide)*high > (32u<<20);
        std::vector<Views::Rect> oldRegions;
        if (compact) {
            oldRegions = views.repack({region}, limit, wide, high);
            auto pos = views.material(id);
            cursorX = pos->x;
            cursorY = pos->y;
        }
        void* dst;
        if (compact || wide != atlasSize.width || high != atlasSize.height) {
            // Previous draw already completed its fence. The initial upload may
            // also still be pending when a newly attached viewer skips frames.
            VkBuffer old = staging;
            VkDeviceMemory memory = staged;
            staging = VK_NULL_HANDLE;
            staged = VK_NULL_HANDLE;
            buffer(staging, staged, size_t(wide)*high*4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
            void* from;
            check(vkMapMemory(device, memory, 0, VK_WHOLE_SIZE, 0, &from));
            check(vkMapMemory(device, staged, 0, VK_WHOLE_SIZE, 0, &dst));
            auto copy = [&](Views::Rect r, uint32_t x, uint32_t y) {
                for (uint32_t i=0; i<r.h; ++i)
                    std::memcpy(static_cast<uint32_t*>(dst) + (y+i)*wide+x,
                                static_cast<uint32_t*>(from) + (r.y+i)*atlasSize.width+r.x, 4*r.w);
            };
            if (compact) {
                for (auto r : oldRegions) {
                    auto pos = views.material(r.id);
                    copy(r,pos->x,pos->y);
                }
            } else if (!views.emptyAtlas()) {
                // The first upload after a mission reset may be narrower than the last atlas.
                copy({0,0,0,atlasSize.width,atlasSize.height},0,0);
            }
            vkUnmapMemory(device, memory);
            vkDestroyBuffer(device, old, nullptr);
            vkFreeMemory(device, memory, nullptr);
            vkDestroyImageView(device, atlasView, nullptr);
            vkDestroyImage(device, atlas, nullptr);
            vkFreeMemory(device, atlasMemory, nullptr);
            atlasView = VK_NULL_HANDLE;
            atlas = VK_NULL_HANDLE;
            atlasMemory = VK_NULL_HANDLE;
            atlasSize = {wide, high, 1};
            makeImage(atlasSize, VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT, atlas, atlasMemory, atlasView);
            bindAtlas();
            patches.clear();
            resized = true;
        } else check(vkMapMemory(device, staged, 0, VK_WHOLE_SIZE, 0, &dst));
        region.x=cursorX;
        region.y=cursorY;
        writeRegion(dst,region,pitch,src);
        vkUnmapMemory(device, staged);
        queueRegion(region);
        if (compact) {
            cursorX = rowHeight = 0;
            cursorY = high;
            return;
        }
        views.append(region, wide, high);
        cursorX += w;
        rowHeight = std::max(rowHeight, h);
    }

    uint32_t overlayLimit{}, overlayCount{};
    std::vector<Run> foreground;
    FlightBackground sky;
    Planets planets;
    CampaignJumps jumps;
    CampaignDetails details;
    size_t beforePlanets{};
    unsigned skyRuns{}, indicatorRuns{};
    bool liveAtlas{};
    void resources(uint32_t extra = 0) {
        overlayLimit = extra;
        if (atlas) stride += 4 * sizeof(float);
        buffer(instances, upload, stride * (capacity + extra), VK_BUFFER_USAGE_VERTEX_BUFFER_BIT |
               (atlas ? VK_BUFFER_USAGE_STORAGE_BUFFER_BIT : 0));
        if (atlas) {
            // Damage tiles read hulls. Each campaign strip segment reads the next radial pair.
            VkDescriptorBufferInfo source{instances,0,stride*(capacity+extra)};
            VkWriteDescriptorSet write{.sType=VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet=set,
                .dstBinding=1,.descriptorCount=1,.descriptorType=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,.pBufferInfo=&source};
            vkUpdateDescriptorSets(device,1,&write,0,nullptr);
        }
        check(vkMapMemory(device, upload, 0, VK_WHOLE_SIZE, 0, &vertices));
        if (readback) {
            rgb.resize(width * height * 3);
            buffer(pixels, download, width * height * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
            check(vkMapMemory(device, download, 0, VK_WHOLE_SIZE, 0, &rgba));
        }
        makeTarget();
        VkCommandBufferAllocateInfo alloc{.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
            .commandPool=pool, .level=VK_COMMAND_BUFFER_LEVEL_PRIMARY, .commandBufferCount=1};
        check(vkAllocateCommandBuffers(device, &alloc, &cmd));
        VkFenceCreateInfo fence{.sType=VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        check(vkCreateFence(device, &fence, nullptr, &ready));
    }

    void blendRuns(const std::byte* data, uint32_t begin, uint32_t count, bool effects = false) {
        for (uint32_t i = begin; i < count; ++i) {
            float style[2];
            std::memcpy(style, data + i * stride + 6 * sizeof(float), sizeof(style));
            // Smoke and dark beam cores alpha-blend inside the additive suffix.
            const bool add = effects ? !(style[0] == 5 && style[1] == -2) && int(style[0]) != 17 :
                style[0] != 2 && (style[1] == -1 || style[0] == 16 || style[0] == 19 || (style[0] >= 14 && style[0] < 15));
            auto pipe=add ? additive : pipeline;
            if (runs.empty() || runs.back().pipe != pipe || runs.back().first + runs.back().count != i)
                runs.push_back({i, 1, pipe});
            else ++runs.back().count;
        }
    }

    void batch(uint32_t count) {
        if (count > capacity) throw std::runtime_error("Invalid instance count");
        runs.clear();
        if (!count) return;
        // Avoid reading back through a possibly write-combined vertex mapping. Identify
        // only contiguous runs; sorting by blend mode would change overlaps.
        packed.resize(stride * count);
        if (!std::cin.read(packed.data(), packed.size()))
            throw std::runtime_error("Truncated packet");
        auto start = Clock::now();
        blendRuns(reinterpret_cast<const std::byte*>(packed.data()), 0, count);
        std::memcpy(vertices, packed.data(), packed.size());
        if (!first) uploadTime += Clock::now() - start;
    }

    uint32_t snapshot(Views::Packet packet) {
        auto [data, tail, strips, mixed] = packet;
        auto upload = Clock::now();
        if (data.size() % stride || data.size() / stride > capacity) throw std::runtime_error("Invalid view batch");
        uint32_t count = data.size() / stride;
        runs.clear();
        if (count) {
            // Draw the exhaust suffix first. No per-instance scan for regular views.
            if (strips) blendRuns(data.data(), count - strips, count);
            uint32_t normal = count - strips - tail;
            if (mixed) blendRuns(data.data(), 0, normal);
            else if (normal) runs.push_back({0, normal, pipeline});
            if (mixed && tail) blendRuns(data.data(), normal, normal + tail, true);
            else if (tail) runs.push_back({normal, tail, additive});
            std::memcpy(vertices, data.data(), data.size());
        }
        if (!first) uploadTime += Clock::now() - upload;
        return count;
    }

    // The cockpit has its own screen-space camera, even at maximum scene capacity.
    void overlay(std::span<const Instance> hud, float x, float y, float span, const Views* views=nullptr,
                 std::span<const Views::OverlaySprite> sprites={}, std::span<const Views::OverlaySprite> terrain={},
                 std::span<const Views::OverlaySprite> nebula={}) {
        if (!overlayLimit || hud.size()+sprites.size()+terrain.size()+jumps.slots+details.slots>overlayLimit ||
            ((!sprites.empty() || !terrain.empty() || !nebula.empty() || !jumps.points.empty() || !details.items.empty()) && (!views || !atlas)))
            throw std::runtime_error("Invalid HUD batch");
        overlayCount = hud.size();
        beforePlanets=indicatorRuns=0;
        foreground.clear();
        auto* dst = static_cast<std::byte*>(vertices) + stride * capacity;
        for (auto& item : hud) {
            std::memcpy(dst, &item, sizeof(item));
            std::memset(dst + sizeof(item), 0, stride - sizeof(item));
            dst += stride;
        }
        uint32_t start=capacity+overlayCount;
        auto tile=[&](const Views::Textured& sprite) {
            std::memcpy(dst,&sprite,sizeof(sprite));
            dst+=stride;
            ++start;
        };
        auto append=[&](const auto& s, auto& batches, size_t prior) {
            auto pipe=s.additive ? additive : pipeline;
            if (batches.size()==prior || batches.back().kind!=Run::sprite || batches.back().pipe!=pipe)
                batches.push_back({start,0,pipe});
            ++batches.back().count;
            tile(views->overlay(s));
        };
        for (auto& s : sprites) append(s,foreground,0);
        if (!nebula.empty() || !terrain.empty() || !jumps.points.empty() || !details.items.empty()) {
            // RC10 puts CLOUD_LAYER behind ASTEROIDS_LAYER and both behind ships.
            auto split=runs.size();
            // span is the visible height in world units. The sum of half-sizes
            // bounds either axis of a rotated sprite even while panning on pause.
            float halfY=span*.5f, halfX=halfY*projection.width/projection.height;
            for (auto& s : nebula) {
                if (std::abs(s.x-x)>halfX+s.width*.5f || std::abs(s.y-y)>halfY+s.height*.5f) continue;
                if (start+terrain.size()+jumps.slots+details.slots>=capacity+overlayLimit) throw std::runtime_error("Cloud batch too large");
                append(s,runs,split);
            }
            auto strip=[&](const CampaignBand& b,float cx,float cy,float scale) {
                runs.push_back({start,b.count,b.additive ? additive : pipeline,Run::separate});
                b.draw(*views,cx,cy,scale,tile);
            };
            auto detail=details.items.begin();
            std::optional<size_t> above;
            auto drawDetail=[&](const CampaignDetails::Item& d) {
                if (std::holds_alternative<CampaignDetails::PlanetLayer>(d.draw)) {
                    beforePlanets=runs.size()-split;
                } else if (std::holds_alternative<CampaignDetails::IndicatorLayer>(d.draw)) {
                    above=runs.size();
                } else if (auto* stroke=std::get_if<CampaignDetails::Stroke>(&d.draw)) {
                    runs.push_back({start,uint32_t(stroke->lines.size()),worldPipeline(stroke->blend)});
                    stroke->draw(tile);
                } else if (auto* mask=std::get_if<Views::OverlaySprite>(&d.draw)) {
                    const auto& s=terrain[d.after-1];
                    float w=mask->width*1.41f+2;
                    if (std::abs(s.x-x)>halfX+w*.5f || std::abs(s.y-y)>halfY+w*.5f) return;
                    // Isolate the source alpha, multiply it by the light mask, then blend RGB.
                    runs.push_back({start,2,copyAlpha,Run::separate});
                    tile({{{s.x,s.y,w,w},{1,0,0,1},{0,0,0,0}},{}});
                    tile(views->overlay(s));
                    runs.push_back({start,1,multiplyAlpha,Run::separate});
                    runs.push_back({start,1,destination,Run::separate});
                    tile(views->overlay(*mask));
                } else if (auto* ring=std::get_if<CampaignDetails::Ring>(&d.draw)) {
                    strip(ring->band,ring->x,ring->y,1);
                } else if (auto* mesh=std::get_if<CampaignDetails::Mesh>(&d.draw)) {
                    runs.push_back({start,1,worldPipeline(mesh->blend),Run::separate,mesh->indexCount()});
                    mesh->draw(*views,tile);
                } else if (auto* band=std::get_if<CampaignDetails::Strip>(&d.draw)) {
                    runs.push_back({start,uint32_t(band->sections.size()-1),additive,Run::separate});
                    band->draw(*views,tile);
                } else {
                    auto& mark=std::get<CampaignDetails::Brackets>(d.draw);
                    auto brackets=[&](uint32_t color,bool glow) {
                        auto tint=Planets::color(color);
                        runs.push_back({start,1,glow ? additive : pipeline});
                        tile({{{mark.x,mark.y,mark.size,mark.size},{1,0,glow?25.5f:25.f,0},{tint[0],tint[1],tint[2],tint[3]}},{}});
                    };
                    brackets(mark.color,false);
                    if (mark.glow>>24) brackets(mark.glow,true);
                }
            };
            size_t cursor=0;
            auto until=[&](size_t end) {
                for (;;) {
                    while (detail!=details.items.end() && detail->after==cursor) drawDetail(*detail++);
                    if (cursor==end) break;
                    auto& s=terrain[cursor++];
                    float extent=(s.width+s.height)*.5f;
                    if (std::abs(s.x-x)>halfX+extent || std::abs(s.y-y)>halfY+extent) continue;
                    append(s,runs,split+beforePlanets);
                }
            };
            for (uint32_t i=0;i<jumps.points.size();++i) {
                auto& p=jumps.points[i];
                until(p.first);
                if (p.mask.id) {
                    float d=2*std::max(p.destination.width,p.destination.height);
                    runs.push_back({start,2,alphaMask,Run::separate});
                    tile({{{p.x,p.y,d,d},{1,0,0,1},{0,0,0,0}},{}});
                    tile(views->overlay(p.mask));
                    runs.push_back({start,1,destination,Run::separate});
                    tile(views->overlay(p.destination));
                }
                if (!p.icon.current.empty()) {
                    p.icon.prepare(*views,(x-p.x)/p.scale,(y-p.y)/p.scale,span/p.scale,1,projection);
                    for (auto& pass:p.icon.world) pass.push.tint[3]*=p.alpha;
                    for (auto& pass:p.icon.above) pass.push.tint[3]*=p.alpha;
                    runs.push_back({i,0,VK_NULL_HANDLE,Run::icon});
                }
                until(p.bandsAt);
                for (auto& band:p.bands) strip(band,p.x,p.y,p.scale);
            }
            until(terrain.size());
            if (above) indicatorRuns=runs.size()-*above;
            std::rotate(runs.begin(),runs.begin()+split,runs.end());
        }
        skyRuns=0;
        if (!views || !sky.id) return;
        auto n=sky.draw(dst,capacity+overlayLimit-start,*views,atlasSize.width,atlasSize.height,x,y,span,projection);
        auto tiles=sky.tiles();
        skyRuns=n>tiles ? 2 : 1;
        runs.insert(runs.begin(), {start,tiles,pipeline});
        if (n>tiles) runs.insert(runs.begin()+1, {start+tiles,n-tiles,additive});
    }

    void shader(std::filesystem::path path, VkShaderModule& out) {
        std::ifstream in(path, std::ios::binary | std::ios::ate);
        auto n = in.tellg();
        if (n <= 0 || n % 4) throw std::runtime_error("Invalid SPIR-V " + path.string());
        std::vector<uint32_t> bytes(n / 4);
        if (!in.seekg(0).read(reinterpret_cast<char*>(bytes.data()), n)) throw std::runtime_error("Shader read failed");
        VkShaderModuleCreateInfo info{.sType=VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO,
            .codeSize=bytes.size() * 4, .pCode=bytes.data()};
        check(vkCreateShaderModule(device, &info, nullptr, &out));
    }

    void pipelineInfo(auto use) {
        VkPipelineShaderStageCreateInfo stages[] = {
            {.sType=VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, .stage=VK_SHADER_STAGE_VERTEX_BIT, .module=vert, .pName="main"},
            {.sType=VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, .stage=VK_SHADER_STAGE_FRAGMENT_BIT, .module=frag, .pName="main"}};
        VkVertexInputBindingDescription binding{0, stride, VK_VERTEX_INPUT_RATE_INSTANCE};
        VkVertexInputAttributeDescription attributes[4];
        for (unsigned i = 0; i < 4; ++i) attributes[i] = {i,0,VK_FORMAT_R32G32B32A32_SFLOAT,i*16};
        VkPipelineVertexInputStateCreateInfo vertices{.sType=VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO,
            .vertexBindingDescriptionCount=1, .pVertexBindingDescriptions=&binding,
            .vertexAttributeDescriptionCount=atlas ? 4u : 3u, .pVertexAttributeDescriptions=attributes};
        VkPipelineInputAssemblyStateCreateInfo assembly{.sType=VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO,
            .topology=VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST};
        VkViewport vp{0,0,width,height,0,1};
        VkRect2D rect{{0,0},{width,height}};
        VkPipelineViewportStateCreateInfo viewport{.sType=VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO,
            .viewportCount=1, .pViewports=&vp, .scissorCount=1, .pScissors=&rect};
        VkPipelineRasterizationStateCreateInfo raster{.sType=VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO,
            .polygonMode=VK_POLYGON_MODE_FILL, .lineWidth=1};
        VkPipelineMultisampleStateCreateInfo samples{.sType=VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO,
            .rasterizationSamples=VK_SAMPLE_COUNT_1_BIT};
        VkPipelineColorBlendAttachmentState blend{.blendEnable=VK_TRUE,
            .srcColorBlendFactor=VK_BLEND_FACTOR_SRC_ALPHA, .dstColorBlendFactor=VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
            .srcAlphaBlendFactor=VK_BLEND_FACTOR_ONE, .dstAlphaBlendFactor=VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
            .colorWriteMask=15};
        VkPipelineColorBlendStateCreateInfo blending{.sType=VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO,
            .attachmentCount=1, .pAttachments=&blend};
        VkPipelineRenderingCreateInfo rendering{.sType=VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO,
            .colorAttachmentCount=1, .pColorAttachmentFormats=&outputFormat};
        VkGraphicsPipelineCreateInfo info{.sType=VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO, .pNext=&rendering,
            .stageCount=2, .pStages=stages, .pVertexInputState=&vertices, .pInputAssemblyState=&assembly,
            .pViewportState=&viewport, .pRasterizationState=&raster, .pMultisampleState=&samples,
            .pColorBlendState=&blending, .layout=layout};
#ifdef SCENE_WINDOW
        constexpr VkDynamicState states[]{VK_DYNAMIC_STATE_VIEWPORT,VK_DYNAMIC_STATE_SCISSOR};
        VkPipelineDynamicStateCreateInfo dynamic{.sType=VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO,
            .dynamicStateCount=2, .pDynamicStates=states};
        if (window) info.pDynamicState=&dynamic;
#endif
        use(info,blend,stages,vertices,raster);
    }

    // DEC1 gives one set of write channels and separate color/alpha factors and
    // equations per draw. Build only combinations actually used by this client.
    VkPipeline worldPipeline(uint32_t key) {
        if (auto found=worldPipelines.find(key);found!=worldPipelines.end()) return found->second;
        constexpr VkBlendFactor factors[]{VK_BLEND_FACTOR_ZERO,VK_BLEND_FACTOR_ONE,
            VK_BLEND_FACTOR_SRC_COLOR,VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR,
            VK_BLEND_FACTOR_SRC_ALPHA,VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
            VK_BLEND_FACTOR_DST_ALPHA,VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA,
            VK_BLEND_FACTOR_DST_COLOR,VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR,VK_BLEND_FACTOR_SRC_ALPHA_SATURATE};
        constexpr VkBlendOp ops[]{VK_BLEND_OP_ADD,VK_BLEND_OP_SUBTRACT,VK_BLEND_OP_REVERSE_SUBTRACT,
                                  VK_BLEND_OP_MIN,VK_BLEND_OP_MAX};
        auto factor=[&](unsigned shift) {
            unsigned i=key>>shift & 15;
            if (i>=std::size(factors)) throw std::runtime_error("Invalid DEC1 blend factor");
            return factors[i];
        };
        unsigned rgb=key>>20 & 15, alpha=key>>24;
        if (!(key & 15) || rgb>=std::size(ops) || alpha>=std::size(ops))
            throw std::runtime_error("Invalid DEC1 blend operation");
        VkPipelineColorBlendAttachmentState mode{.blendEnable=VK_TRUE,
            .srcColorBlendFactor=factor(4),.dstColorBlendFactor=factor(8),.colorBlendOp=ops[rgb],
            .srcAlphaBlendFactor=factor(12),.dstAlphaBlendFactor=factor(16),.alphaBlendOp=ops[alpha],
            .colorWriteMask=key & 15};
        auto& handle=worldPipelines[key];
        pipelineInfo([&](auto& info,auto& blend,auto&...) {
            blend=mode;
            check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&info,nullptr,&handle));
        });
        return handle;
    }

    void graphics(std::filesystem::path dir) {
        shader(dir / (atlas ? "atlas.vert.spv" : "scene.vert.spv"), vert);
        shader(dir / (overlayLimit ? "flight.frag.spv" : atlas ? "atlas.frag.spv" : "scene.frag.spv"), frag);
        VkPushConstantRange camera{VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof(Planets::Push)};
        VkPipelineLayoutCreateInfo lc{.sType=VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,
            .setLayoutCount=atlas ? 1u : 0u, .pSetLayouts=&bindings,
            .pushConstantRangeCount=1, .pPushConstantRanges=&camera};
        check(vkCreatePipelineLayout(device, &lc, nullptr, &layout));
        pipelineInfo([&](auto& info,auto& blend,auto& stages,auto& vertices,auto& raster) {
            check(vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, 1, &info, nullptr, &pipeline));
            blend.dstColorBlendFactor = VK_BLEND_FACTOR_ONE;
            blend.srcAlphaBlendFactor = VK_BLEND_FACTOR_SRC_ALPHA;
            blend.dstAlphaBlendFactor = VK_BLEND_FACTOR_ONE;
            check(vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, 1, &info, nullptr, &additive));
            if (overlayLimit) {
                // JumpPoint.render first replaces only alpha, then blends destination RGB by that alpha.
                auto saved=blend;
                blend.colorWriteMask=VK_COLOR_COMPONENT_A_BIT;
                blend.srcAlphaBlendFactor=VK_BLEND_FACTOR_SRC_ALPHA;
                blend.dstAlphaBlendFactor=VK_BLEND_FACTOR_ZERO;
                check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&info,nullptr,&alphaMask));
                blend.srcAlphaBlendFactor=VK_BLEND_FACTOR_ONE;
                check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&info,nullptr,&copyAlpha));
                blend.srcAlphaBlendFactor=VK_BLEND_FACTOR_ZERO;
                blend.dstAlphaBlendFactor=VK_BLEND_FACTOR_SRC_ALPHA;
                check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&info,nullptr,&multiplyAlpha));
                blend.colorWriteMask=VK_COLOR_COMPONENT_R_BIT|VK_COLOR_COMPONENT_G_BIT|VK_COLOR_COMPONENT_B_BIT;
                blend.srcColorBlendFactor=VK_BLEND_FACTOR_DST_ALPHA;
                blend.dstColorBlendFactor=VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
                check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&info,nullptr,&destination));
                blend=saved;
            }
            if (layer->active()) {
                shader(dir / "gl_layer.vert.spv", layer->vert);
                shader(dir / (layer==&panels ? "panel.frag.spv" : "gl_layer.frag.spv"), layer->frag);
                layer->graphics(info);
                if (layer==&panels) panels.effects(*this,dir,info);
            }
            if (overlayLimit) {
                shader(dir/"planet.vert.spv",planetVert);
                shader(dir/"planet.frag.spv",planetFrag);
                stages[0].module=planetVert;
                stages[1].module=planetFrag;
                vertices={.sType=VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
                raster.cullMode=VK_CULL_MODE_BACK_BIT;
                raster.frontFace=VK_FRONT_FACE_COUNTER_CLOCKWISE;
                check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&info,nullptr,&glow));
                blend.dstColorBlendFactor=blend.dstAlphaBlendFactor=VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
                check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&info,nullptr,&globe));
            }
        });
    }

    void sampleAtlas(VkCommandBuffer cmd) {
        VkImageMemoryBarrier barrier{.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT, .oldLayout=VK_IMAGE_LAYOUT_UNDEFINED,
            .newLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, .srcQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED, .image=atlas,
            .subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1}};
        bool fresh = first || resized;
        if (!fresh) barrier.oldLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &barrier);
        VkBufferImageCopy copy{.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1}, .imageExtent=atlasSize};
        vkCmdCopyBufferToImage(cmd, staging, atlas, barrier.newLayout,
                               fresh ? 1 : patches.size(), fresh ? &copy : patches.data());
        patches.clear();
        resized = false;
        barrier.oldLayout = barrier.newLayout;
        barrier.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &barrier);
    }

    void toHost() {
        VkBufferImageCopy copy{.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1}, .imageExtent={width,height,1}};
        vkCmdCopyImageToBuffer(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, pixels, 1, &copy);
        VkMemoryBarrier host{VK_STRUCTURE_TYPE_MEMORY_BARRIER, nullptr, VK_ACCESS_TRANSFER_WRITE_BIT, VK_ACCESS_HOST_READ_BIT};
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
                             0, 1, &host, 0, nullptr, 0, nullptr);
    }

    void makeTarget() {
        imageReady=false;
        makeImage({renderExtent.width,renderExtent.height,1},
                  VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT,
                  image, texture, view, outputFormat);
    }

#ifdef SCENE_WINDOW
    bool acquireTarget(VkExtent2D expected={}) {
        auto matched=window->acquire(gpu,device,expected);
        auto size=window->inputSize();
        if (!window->chain || (expected.width && (expected.width!=size.width || expected.height!=size.height)))
            return matched;
        if (renderExtent.width==size.width && renderExtent.height==size.height) return matched;
        glbridge::releaseImage(device,image,texture,view);
        renderExtent=size;
        if (window->controls) projection=size;
        makeTarget();
#ifndef VK_USE_PLATFORM_WIN32_KHR
        if (layer==&external) external.resize(*this);
        else
#endif
        panels.resize(*this);
        return matched;
    }
#endif

    void beginCommands() {
        // The previous fence releases the command pool, image and mappings for reuse.
        if (!first) {
            check(vkResetCommandPool(device, pool, 0));
            check(vkResetFences(device, 1, &ready));
        }
#ifdef SCENE_WINDOW
        // Interactive frames acquire before recording input, camera and the panel request.
        if (window && !window->controls) acquireTarget();
#endif
        VkCommandBufferBeginInfo begin{.sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO,
            .flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT};
        check(vkBeginCommandBuffer(cmd, &begin));
    }

    void submitCommands(const VkSubmitInfo& submit) {
        check(vkQueueSubmit(queue, 1, &submit, ready));
        check(vkWaitForFences(device, 1, &ready, VK_TRUE, UINT64_MAX));
    }

#ifdef SCENE_WINDOW
    // Reuse the transfer source through resize while waiting for a new owner or location.
    void redrawLastFrame() {
        if (!imageReady || !window->dirty || !window->acquire(gpu,device,{}) || !window->chain) return;
        beginCommands();
        VkSubmitInfo submit{.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount=1, .pCommandBuffers=&cmd};
        window->blit(cmd, image, renderExtent, submit);
        check(vkEndCommandBuffer(cmd));
        submitCommands(submit);
        window->present(queue, true);
    }
#endif

    void draw(float x, float y, float span, [[maybe_unused]] bool present=true) {
        auto start = Clock::now();
        beginCommands();
        if (timestamps && !first) {
            vkCmdResetQueryPool(cmd, timestamps, 0, 3);
            vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, timestamps, 0);
        }
        if (atlas && (first || !patches.empty())) sampleAtlas(cmd);
        VkImageMemoryBarrier barrier{.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, .oldLayout=VK_IMAGE_LAYOUT_UNDEFINED,
            .newLayout=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, .srcQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED, .image=image,
            .subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1}};
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &barrier);
        VkRenderingAttachmentInfo color{.sType=VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO, .imageView=view,
            .imageLayout=barrier.newLayout, .loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR, .storeOp=VK_ATTACHMENT_STORE_OP_STORE,
            .clearValue={.color={{0.025f,0.043f,0.082f,1}}}};
        if (overlayLimit) color.clearValue.color={{0,0,0,1}};
        VkRenderingInfo rendering{.sType=VK_STRUCTURE_TYPE_RENDERING_INFO,
            .renderArea={{0,0},renderExtent}, .layerCount=1, .colorAttachmentCount=1, .pColorAttachments=&color};
#ifdef SCENE_WINDOW
        if (window) {
            VkViewport vp{0,0,float(renderExtent.width),float(renderExtent.height),0,1};
            vkCmdSetViewport(cmd,0,1,&vp);
            vkCmdSetScissor(cmd,0,1,&rendering.renderArea);
        }
#endif
        vkCmdBeginRendering(cmd, &rendering);
        if (atlas) vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, 1, &set, 0, nullptr);
        VkDeviceSize offset = 0;
        vkCmdBindVertexBuffers(cmd, 0, 1, &instances, &offset);
        Camera camera{x, y, 2 * projection.height / (span * projection.width), -2 / span, span / projection.height};
        auto spheres=[&](const std::vector<Planets::Pass>& passes) {
            for (auto& pass : passes) {
                vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pass.add ? glow : globe);
                vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_VERTEX_BIT,0,sizeof(pass.push),&pass.push);
                vkCmdDraw(cmd,pass.vertices,1,0,0);
            }
        };
        size_t firstRun=0;
        auto sprites=[&](size_t end) {
            if (firstRun==end) return;
            vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_VERTEX_BIT,0,sizeof(camera),&camera);
            while (firstRun<end) {
                auto run=runs[firstRun++];
                if (run.kind==Run::icon) {
                    auto& icon=jumps.points[run.first].icon;
                    spheres(icon.world);
                    spheres(icon.above);
                    vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_VERTEX_BIT,0,sizeof(camera),&camera);
                    continue;
                }
                vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,run.pipe);
                vkCmdDraw(cmd,run.vertices,run.count,0,run.first);
            }
        };
        // Background bodies precede the starfield. World halos are above the ships.
        if (!planets.backdrop.empty()) {
            if (skyRuns) sprites(1);
            spheres(planets.backdrop);
        }
        if (!planets.world.empty()) {
            sprites(skyRuns+beforePlanets);
            spheres(planets.world);
        }
        sprites(runs.size()-indicatorRuns);
        spheres(planets.above);
        sprites(runs.size());
        // One panel reply can supply a distortion field below the reticle and the HUD above it.
        bool composite = layer->pending() && layer->running();
        if (composite && layer==&panels) {
            composite=panels.receive();
            if (composite && panels.distort(cmd,image,rendering) && overlayCount && atlas)
                vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,1,&set,0,nullptr);
        }
        if (overlayCount) {
            Camera screen{projection.width*.5f,projection.height*.5f,2.f/projection.width,2.f/projection.height,1};
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof(screen), &screen);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            vkCmdDraw(cmd, 6, overlayCount, 0, capacity);
        }
        vkCmdEndRendering(cmd);
        if (composite) layer->draw(queue, pool, cmd, image, rendering);
        // RC10's screen-projected mod sprites can cover the stock HUD. Load its finished colors.
        if (!foreground.empty()) {
            auto load=barrier;
            load.oldLayout=load.newLayout;
            load.srcAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            load.dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                                 VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,0,0,nullptr,0,nullptr,1,&load);
            color.loadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
            vkCmdBeginRendering(cmd,&rendering);
            vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,1,&set,0,nullptr);
            vkCmdBindVertexBuffers(cmd,0,1,&instances,&offset);
            vkCmdPushConstants(cmd,layout,VK_SHADER_STAGE_VERTEX_BIT,0,sizeof(camera),&camera);
            for (auto run : foreground) {
                vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,run.pipe);
                vkCmdDraw(cmd,run.vertices,run.count,0,run.first);
            }
            vkCmdEndRendering(cmd);
        }
        barrier.oldLayout = barrier.newLayout;
        barrier.newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        barrier.srcAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &barrier);
        // This is the device-local output, usable by a same-device transfer until the next draw.
        // A raw VkImage cannot be sent to a different process as a presentation handle.
        if (timestamps && !first) vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, timestamps, 1);
        if (readback) {
            toHost();
            if (timestamps && !first) vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, timestamps, 2);
        }
        VkSubmitInfo submit{.sType=VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount=1, .pCommandBuffers=&cmd};
#ifdef SCENE_WINDOW
        if (window && present) window->blit(cmd, image, renderExtent, submit);
#endif
        if (composite && layer->active()) layer->sync(submit);
        check(vkEndCommandBuffer(cmd));
        auto submitting = Clock::now();
        submitCommands(submit);
        imageReady=true;
#ifdef SCENE_WINDOW
        if (window && present) window->present(queue);
#endif
        auto done = Clock::now();
        if (readback) {
            for (size_t i = 0; i < width * height; ++i)
                std::copy_n(static_cast<char*>(rgba) + i * 4, 3, rgb.data() + i * 3);
            if (!first) packTime += Clock::now() - done;
        }
        if (!first) {
            recordTime += submitting - start;
            submitTime += done - submitting;
        }
        if (first && staging && !dynamicAtlas) {
            vkDestroyBuffer(device, staging, nullptr);
            vkFreeMemory(device, staged, nullptr);
            staging = VK_NULL_HANDLE;
            staged = VK_NULL_HANDLE;
        }
        first = false;
    }

    void timings() {
        // Queue timestamp intervals are nested within submit/wait, never add them to host times.
        if (!timestamps) return;
        uint64_t t[3];
        check(vkGetQueryPoolResults(device, timestamps, 0, readback ? 3 : 2, sizeof(t), t, sizeof(*t),
                                    VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT));
        renderTime += ((t[1] - t[0]) & timestampMask) * msPerTick;
        if (readback) copyTime += ((t[2] - t[1]) & timestampMask) * msPerTick;
    }

    void output(uint32_t count) const {
        if (readback) {
            std::cout << "P6\n" << width << " " << height << "\n255\n";
            std::cout.write(rgb.data(), rgb.size());
        } else std::cout.write(reinterpret_cast<const char*>(&count), sizeof(count));
        if (!std::cout.flush()) throw std::runtime_error("Cannot write frame");
    }

    void report(double n) const {
        std::cerr << "readback=" << readback << " avg_upload_ms=" << uploadTime.count()/n
                  << " avg_record_ms=" << recordTime.count()/n << " avg_submit_wait_ms=" << submitTime.count()/n
                  << " avg_rgb_ms=" << packTime.count()/n << " avg_pipe_ms=" << outputTime.count()/n;
        if (timestamps) std::cerr << " avg_queue_render_ms=" << renderTime/n << " avg_queue_copy_ms=" << copyTime/n;
        else std::cerr << " queue_timestamps=unavailable";
        std::cerr << '\n';
    }
};

#ifdef SCENE_WINDOW
#include "pilot.hpp"
#endif

int main(int argc, char** argv) try {
    std::ios::sync_with_stdio(false);
    std::cin.tie(nullptr);
#ifdef SCENE_WINDOW
    if (argc >= 3 && std::string_view(argv[1]) == "--play") {
        Pilot pilot;
        if (argc==5) {
            std::string_view mode=argv[3];
#ifndef VK_USE_PLATFORM_WIN32_KHR
            if (mode=="--layer") {
                pilot.scene.external.connect(std::stoi(argv[4]));
                pilot.scene.layer=&pilot.scene.external;
            } else
#endif
            if (mode=="--panel" || mode=="--game" || mode=="--hud") {
                pilot.fullGame=mode=="--game";
                pilot.nativeHud=mode!="--panel";
                pilot.scene.panels.connect(argv[4]);
            } else throw std::runtime_error("Unknown display adapter");
        } else if (argc!=3) throw std::runtime_error("Expected --play ENDPOINT [MODE DISPLAY]");
#ifdef VK_USE_PLATFORM_WIN32_KHR
        if (!pilot.fullGame && std::strcmp(argv[2],"-")) throw std::runtime_error("Run Play.cmd to launch this window");
        // Resolve shaders next to the executable even on a non-ASCII installation path.
        std::wstring name(32768,L'\0');
        auto n=GetModuleFileNameW(nullptr,name.data(),DWORD(name.size()));
        if (!n || n>=name.size()) throw std::runtime_error("Cannot locate executable");
        name.resize(n);
        return pilot.run(argv[2],std::filesystem::path(name).parent_path());
#else
        return pilot.run(argv[2], std::filesystem::canonical(argv[0]).parent_path());
#endif
    }
#endif
#ifdef VK_USE_PLATFORM_WIN32_KHR
    throw std::runtime_error("Launch the pilot with Play.cmd");
#else
    bool views = argc >= 2 && std::string_view(argv[1]) == "--views";
    bool atlas = false, materials = false;
    std::filesystem::path run;
    int battle = 0, timeout = 0, steps = 1;
    std::optional<Latest> latest;
    bool stream = views || (argc >= 2 && std::string_view(argv[1]) == "--stream");
    if ((views && argc < 5) || (!stream && argc != 4))
        throw std::runtime_error("Expected x y cameraHeight, --stream or --views [options] x y cameraHeight");
    Scene scene;
    bool silent = false;
    if (stream) for (int i = 2; i < argc - (views ? 3 : 0); ++i) {
        std::string_view arg(argv[i]);
        if (arg == "--no-readback") scene.readback = false;
        else if (arg == "--window") {
#ifdef SCENE_WINDOW
            scene.window.emplace();
#else
            throw std::runtime_error("Build with build.sh OUT --window for window presentation");
#endif
        } else if (arg == "--profile") scene.profile = true;
        else if (views && arg == "--atlas") atlas = true;
        else if (views && arg == "--materials") materials = true;
        else if (views && arg == "--follow" && i + 1 < argc - 3 && run.empty() && argv[i+1][0])
            run = argv[++i];
        else if (views && i + 1 < argc - 3 &&
                 (arg == "--battle" || arg == "--timeout-ms" || arg == "--interpolate")) {
            size_t end;
            int value = std::stoi(argv[++i], &end);
            if (argv[i][end] || value < 1) throw std::runtime_error("Expected positive option");
            if (arg == "--interpolate") {
                if (value < 2 || value > 8) throw std::runtime_error("Expected 2..8 interpolation steps");
                steps = value;
            } else (arg == "--battle" ? battle : timeout) = value;
        } else throw std::runtime_error("Unknown stream option");
    }
    if (atlas && materials) throw std::runtime_error("Choose --atlas or --materials");
    if (!run.empty()) latest.emplace(run, battle ? battle : 1, timeout ? timeout : 900000);
    else if (battle || timeout || materials) throw std::runtime_error("Expected --follow RUN");
    float x{}, y{}, span{};
    if (!stream || views) {
        auto argument = [&](int i) {
            size_t end;
            auto value = std::stof(argv[i], &end);
            if (argv[i][end]) throw std::runtime_error("Invalid camera");
            return value;
        };
        x = argument(argc - 3);
        y = argument(argc - 2);
        span = argument(argc - 1);
    }
#ifdef SCENE_WINDOW
    if (scene.window) {
        silent = scene.readback;
        scene.readback = false;
        scene.window->open();
    }
#endif
    Views snapshots;
    auto next = [&] {
        return latest->next(snapshots, [&](pollfd& p, int ms) {
#ifdef VK_USE_PLATFORM_XCB_KHR
            if (scene.window) return scene.window->wait(p, ms);
#endif
            return ::poll(&p, 1, ms);
        });
    };
    uint32_t header = views && !atlas ? 0 : Scene::word();
    if (atlas && header != txr1) throw std::runtime_error("Expected TXR1 live atlas");
    if (stream && header != 0 && header != txr1) throw std::runtime_error("Invalid stream header");

    // The first committed snapshot establishes both the binding format and startup index.
    if (materials && !next()) throw std::runtime_error("No initial view");
    Latest* source = materials && snapshots.bound() ? &*latest : nullptr;
    auto started = Clock::now();
    scene.open();
    scene.dynamicAtlas = (atlas || source) && latest.has_value();
    if (header == txr1 || source) scene.readAtlas(snapshots, source);
    scene.resources();
    if (atlas) snapshots.materials(std::cin, scene.atlasSize.width, scene.atlasSize.height);
    scene.graphics(std::filesystem::canonical(argv[0]).parent_path());
    Milliseconds setup = Clock::now() - started, first{}, warm{}, preparation{};
    uint64_t frames = 0, received = 0;
    Views previous;
    auto prepare = [&](Views& view, const Views* target = nullptr, double t = 0) {
        auto start = Clock::now();
        auto data = view.instances(steps > 1 && !target, target, t);
        if (!scene.first) preparation += Clock::now() - start;
        return data;
    };
    auto present = [&](uint32_t count) {
        auto begin = Clock::now();
        scene.draw(x, y, span);
        // Includes command recording, fence and optional readback + RGB packing. Excludes pipe IO.
        auto elapsed = Clock::now() - begin;
        if (frames == 0) first = elapsed;
        else warm += elapsed;
        if (frames && scene.profile) scene.timings();
        auto writing = Clock::now();
        if (!silent) scene.output(count);
        if (frames) scene.outputTime += Clock::now() - writing;
        ++frames;
    };
    do {
        if (stream && !views) {
            x = std::bit_cast<float>(Scene::word());
            y = std::bit_cast<float>(Scene::word());
            span = std::bit_cast<float>(Scene::word());
        }
        if (!std::isfinite(x) || !std::isfinite(y) || !std::isfinite(span) || span <= 0)
            throw std::runtime_error("Invalid camera");
        uint32_t count;
        if (views) {
            if (latest) {
                if ((!materials || received) && !next()) break;
            } else snapshots.read(std::cin);
            ++received;
            if (scene.dynamicAtlas) scene.update(snapshots, *latest);
            // Validate and index the endpoint before publishing intermediate poses.
            auto data = prepare(snapshots);
            if (steps > 1 && previous.continuous(snapshots)) {
                for (int i = 1; i < steps; ++i)
                    present(scene.snapshot(prepare(previous, &snapshots, double(i)/steps)));
            }
            count = scene.snapshot(data);
            if (steps > 1) previous.retain(snapshots);
        } else {
            count = stream || header == txr1 ? Scene::word() : header;
            scene.batch(count);
        }
        if (!stream && std::cin.peek() != EOF) throw std::runtime_error("Trailing packet data");
        present(count);
    } while (stream && (latest || std::cin.peek() != EOF));
    if (views) snapshots.report(std::cerr);
    if (steps > 1) std::cerr << "inputs=" << received << " interpolated=" << frames-received << '\n';
    if (latest) std::cerr << "views=" << received << " skipped=" << uint64_t(snapshots.tick())+1-received
                          << " last=" << snapshots.tick() << '\n';
    if (stream) {
        std::cerr << "setup_ms=" << setup.count() << " first_ms=" << first.count()
                  << " warm_frames=" << frames - 1 << " warm_ms=" << warm.count()
                  << " mean_ms=" << (frames > 1 ? warm.count() / (frames - 1) : 0) << '\n';
        if (scene.profile && frames > 1) {
            if (views) std::cerr << "avg_view_ms=" << preparation.count()/(frames - 1) << ' ';
            scene.report(frames - 1);
        }
    }
    return 0;
#endif
#ifdef SCENE_WINDOW
} catch (const Window::Closed&) {
    return 0;
#endif
} catch (const std::exception& e) {
    std::cerr << e.what() << '\n';
    return 1;
}
