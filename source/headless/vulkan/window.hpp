#pragma once
#include "pilot_input.hpp"

#ifdef VK_USE_PLATFORM_WIN32_KHR
#include "win32.hpp"
#else
#include "xkb.hpp"
#include "x11_focus.hpp"
struct PlatformWindow : std::streambuf {
    static constexpr auto extension = VK_KHR_XCB_SURFACE_EXTENSION_NAME;
    struct Closed {};
    xcb_connection_t* x{};
    KeyboardText keyboard;
    xcb_window_t id{}, root{};
    xcb_cursor_t blank{};
    bool cursorInside{};
    xcb_atom_t protocols{}, close{};
    std::streambuf* input{};
    char buffer[32768];
    VkSurfaceKHR surface{};
    VkExtent2D extent{};
    bool dirty = true, mapped{};
    PilotInput* controls{};

    ~PlatformWindow() {
        if (input) {
            std::cin.exceptions(std::ios::goodbit);
            std::cin.rdbuf(input);
        }
        if (x) xcb_disconnect(x);
    }

    void open(PilotInput* controller = nullptr) {
        controls = controller;
        int screen;
        x = xcb_connect(nullptr, &screen);
        if (!x || xcb_connection_has_error(x)) throw std::runtime_error("Cannot connect to X11");
        auto it = xcb_setup_roots_iterator(xcb_get_setup(x));
        while (screen-- > 0) xcb_screen_next(&it);
        root=it.data->root;
        id = xcb_generate_id(x);
        uint32_t mask = XCB_EVENT_MASK_STRUCTURE_NOTIFY | (controls ? PilotInput::mask : 0u);
        unsigned w=width, h=height;
        if (controls) {
            // A window manager maximizes on a single monitor. Only an unmanaged
            // display (e.g. the test X server) needs an explicit full-screen size.
            auto* attrs=xcb_get_window_attributes_reply(x,xcb_get_window_attributes(x,root),nullptr);
            if (!attrs) throw std::runtime_error("Missing X11 screen");
            bool managed=attrs->all_event_masks&XCB_EVENT_MASK_SUBSTRUCTURE_REDIRECT;
            std::free(attrs);
            w=managed ? PilotInput::minWidth : std::max<int>(PilotInput::minWidth,it.data->width_in_pixels);
            h=managed ? PilotInput::minHeight : std::max<int>(PilotInput::minHeight,it.data->height_in_pixels);
        }
        xcb_create_window(x, XCB_COPY_FROM_PARENT, id, it.data->root, 0, 0, w, h, 0,
            XCB_WINDOW_CLASS_INPUT_OUTPUT, it.data->root_visual, XCB_CW_EVENT_MASK, &mask);
        auto atom = [&](const char* name) {
            auto* reply = xcb_intern_atom_reply(x, xcb_intern_atom(x, 0, std::strlen(name), name), nullptr);
            if (!reply) throw std::runtime_error("Cannot initialize X11 window");
            auto value = reply->atom;
            std::free(reply);
            return value;
        };
        protocols = atom("WM_PROTOCOLS");
        close = atom("WM_DELETE_WINDOW");
        xcb_change_property(x, XCB_PROP_MODE_REPLACE, id, protocols, XCB_ATOM_ATOM, 32, 1, &close);
        if (controls) {
            // ICCCM WM_SIZE_HINTS, PMinSize in client pixels.
            uint32_t hints[18]{1u<<4,0,0,0,0,PilotInput::minWidth,PilotInput::minHeight};
            xcb_change_property(x,XCB_PROP_MODE_REPLACE,id,XCB_ATOM_WM_NORMAL_HINTS,
                                XCB_ATOM_WM_SIZE_HINTS,32,18,hints);
            // A window manager selects the usable monitor area, including its decorations.
            xcb_atom_t maximize[]{atom("_NET_WM_STATE_MAXIMIZED_VERT"),atom("_NET_WM_STATE_MAXIMIZED_HORZ")};
            xcb_change_property(x,XCB_PROP_MODE_REPLACE,id,atom("_NET_WM_STATE"),XCB_ATOM_ATOM,32,2,maximize);
            controls->init(x,id);
            keyboard.open(x);
        }
        xcb_flush(x);
        input = std::cin.rdbuf(this);
        std::cin.exceptions(std::ios::badbit);
    }

    void show() {
        const char* title = controls ? "Starsector | Prepatcher" : "scene-vk";
        xcb_change_property(x, XCB_PROP_MODE_REPLACE, id, XCB_ATOM_WM_NAME, XCB_ATOM_STRING, 8, std::strlen(title), title);
        xcb_map_window(x, id);
        xcb_flush(x);
        while (!mapped) {
            events();
            if (!mapped) std::this_thread::sleep_for(std::chrono::milliseconds(8));
        }
        // A window can first map behind the active one without receiving FocusOut.
        if (controls) {
            cursorInside=hasPointer(x,id,root);
            syncFocus();
        }
    }

    void syncFocus() {
        setFocus(hasFocus(x,id,cursorInside));
        syncCursor();
    }

    void setFocus(bool active) {
        if (controls->focused!=active) {
            controls->focused=controls->syncKeys=active;
            if (!active) controls->blur();
        }
    }

    // A window-local cursor leaves decorations and other applications alone.
    void syncCursor() {
        if (!controls) return;
        bool hide=cursorInside && controls->gameCursor();
        if (hide && !blank) {
            auto mask=xcb_generate_id(x), gc=xcb_generate_id(x);
            xcb_create_pixmap(x,1,mask,id,1,1);
            xcb_create_gc(x,gc,mask,0,nullptr);
            xcb_rectangle_t pixel{0,0,1,1};
            xcb_poly_fill_rectangle(x,mask,gc,1,&pixel); // Default GC foreground is zero.
            blank=xcb_generate_id(x);
            xcb_create_cursor(x,blank,mask,mask,0,0,0,0,0,0,0,0);
            xcb_free_gc(x,gc);
            xcb_free_pixmap(x,mask);
        }
        uint32_t cursor=hide ? blank : 0u; // None inherits the system cursor.
        xcb_change_window_attributes(x,id,XCB_CW_CURSOR,&cursor);
        xcb_flush(x);
    }

    void samplePointer() {
        cursorInside=hasPointer(x,id,root);
        syncFocus();
        auto* p=xcb_query_pointer_reply(x,xcb_query_pointer(x,id),nullptr);
        if (p && p->same_screen) controls->event(PilotInput::Event{PilotInput::motion,0,p->win_x,p->win_y,p->mask});
        std::free(p);
    }

    void centerCursor() {
        if (!hasFocus(x,id,hasPointer(x,id,root))) return;
        xcb_warp_pointer(x,XCB_NONE,id,0,0,0,0,extent.width/2,extent.height/2);
        xcb_flush(x);
    }

    VkExtent2D clientSize() {
        // A DestroyNotify can still be in transit when Vulkan reports OUT_OF_DATE.
        // Synchronize with X before asking WSI about a window that may already be gone.
        auto* r=xcb_get_geometry_reply(x,xcb_get_geometry(x,id),nullptr);
        if (!r) {
            events();
            throw Closed{};
        }
        VkExtent2D size{r->width,r->height};
        std::free(r);
        return size;
    }

    void events() {
        auto* e = xcb_poll_for_event(x);
        while (e) {
            auto kind = e->response_type & 127;
            xcb_generic_event_t* next = nullptr;
            if (controls && kind == XCB_KEY_RELEASE) {
                // Core X11 auto-repeat is one release/press pair. Keep it out
                // of both the panel and flight, even across a socket read.
                next = xcb_poll_for_event(x);
                if (!next) {
                    std::free(xcb_get_input_focus_reply(x,xcb_get_input_focus(x),nullptr));
                    next = xcb_poll_for_event(x);
                }
                if (next && (next->response_type & 127) == XCB_KEY_PRESS) {
                    auto* up = reinterpret_cast<xcb_key_release_event_t*>(e);
                    auto* down = reinterpret_cast<xcb_key_press_event_t*>(next);
                    if (up->detail == down->detail && up->time == down->time && up->event == down->event) {
                        std::free(e);
                        std::free(next);
                        e = xcb_poll_for_event(x);
                        continue;
                    }
                }
            }
            if (controls) {
                if (kind==keyboard.eventBase) keyboard.invalidate();
                uint16_t ch=0;
                if (kind==XCB_KEY_PRESS && controls->gameCursor())
                    ch=keyboard.character(x,*reinterpret_cast<xcb_key_press_event_t*>(e));
                controls->event(*e,ch);
                // X11 implicitly grabs the pointer on press, even when dragged outside.
                if (kind==XCB_ENTER_NOTIFY || kind==XCB_LEAVE_NOTIFY) {
                    cursorInside=kind==XCB_ENTER_NOTIFY;
                    // Under explicit focus the queued FocusIn/Out own the order.
                    if (keyboardFocus(x)==XCB_INPUT_FOCUS_POINTER_ROOT) setFocus(cursorInside);
                    syncCursor();
                } else if (kind==XCB_FOCUS_IN || kind==XCB_FOCUS_OUT) syncCursor();
            }
            if (kind == XCB_MAP_NOTIFY) mapped=true;
            if (kind == XCB_CONFIGURE_NOTIFY) {
                auto* size = reinterpret_cast<xcb_configure_notify_event_t*>(e);
                if (controls && size->window==id &&
                        (size->width<PilotInput::minWidth || size->height<PilotInput::minHeight)) {
                    uint32_t pixels[]={std::max<unsigned>(size->width,PilotInput::minWidth),
                                       std::max<unsigned>(size->height,PilotInput::minHeight)};
                    xcb_configure_window(x,id,XCB_CONFIG_WINDOW_WIDTH|XCB_CONFIG_WINDOW_HEIGHT,pixels);
                    xcb_flush(x);
                } else if (controls && size->window==id) controls->resize(size->width,size->height);
                if (size->width != extent.width || size->height != extent.height) dirty = true;
            }
            auto* msg = reinterpret_cast<xcb_client_message_event_t*>(e);
            bool done = kind == XCB_DESTROY_NOTIFY || (kind == XCB_CLIENT_MESSAGE && msg->type == protocols
                        && msg->format == 32 && msg->data.data32[0] == close);
            std::free(e);
            if (done) throw Closed{};
            if (!kind) throw std::runtime_error("X11 window error");
            e = next ? next : xcb_poll_for_event(x);
        }
        if (xcb_connection_has_error(x)) throw std::runtime_error("Lost X11 connection");
    }

    // Wait for either stdin / inotify or a close request, even halfway through a packet.
    int wait(pollfd& data, int ms) {
        const bool idle = controls && controls->queue.empty();
        events();
        // XCB can supply a queued event without making the socket readable.
        if (idle && !controls->queue.empty()) ms = 0;
        pollfd fds[] = {data, {xcb_get_file_descriptor(x), POLLIN, 0}};
        // The presentation driver may read the socket and queue WM_DELETE inside XCB.
        // Recheck the queue even when a producer stalls halfway through a packet.
        int rc = ::poll(fds, 2, ms < 0 ? 150 : std::min(ms, 150));
        if (rc <= 0) return rc;
        if (fds[1].revents) events();
        data.revents = fds[0].revents;
        return data.revents != 0;
    }

    int_type underflow() override {
        for (;;) {
            pollfd p{STDIN_FILENO, POLLIN, 0};
            int rc = wait(p, -1);
            if (!rc || (rc < 0 && errno == EINTR)) continue;
            auto n = rc < 0 ? -1 : ::read(p.fd, buffer, sizeof(buffer));
            if (n < 0 && errno == EINTR) continue;
            if (n < 0) throw std::runtime_error("Cannot read stdin");
            if (!n) return traits_type::eof();
            setg(buffer, buffer, buffer+n);
            return traits_type::to_int_type(*gptr());
        }
    }

    void attach(VkInstance api) {
        VkXcbSurfaceCreateInfoKHR info{.sType=VK_STRUCTURE_TYPE_XCB_SURFACE_CREATE_INFO_KHR,
            .connection=x, .window=id};
        ::check(vkCreateXcbSurfaceKHR(api, &info, nullptr, &surface));
    }
};
#endif

// Both platforms blit from the renderer's existing transfer source.
struct Window : PlatformWindow {
    static constexpr VkFormat surfaceFormat = VK_FORMAT_B8G8R8A8_UNORM;
    VkSwapchainKHR chain{};
    VkSemaphore acquired{};
    struct Fit { int x,y,w,h; } fit{};
    std::vector<VkImage> images;
    uint32_t index{}, presented{};

    bool usable(VkExtent2D size) const {
        return controls ? size.width>=PilotInput::minWidth && size.height>=PilotInput::minHeight
                        : size.width && size.height;
    }

    VkExtent2D initialSize() {
        for (;;) {
            events();
            auto size=clientSize();
            if (usable(size)) return size;
            std::this_thread::sleep_for(std::chrono::milliseconds(16));
        }
    }

    void check(VkResult rc) {
        // Window loss during a present may be reported by Vulkan first.
        if (rc == VK_ERROR_SURFACE_LOST_KHR) events();
        ::check(rc);
    }

    bool supported(VkPhysicalDevice gpu, uint32_t family, VkFormat& output) {
        VkBool32 yes{};
        check(vkGetPhysicalDeviceSurfaceSupportKHR(gpu, family, surface, &yes));
        events();
        if (!yes) return false;
        uint32_t n{};
        check(vkEnumerateDeviceExtensionProperties(gpu, nullptr, &n, nullptr));
        std::vector<VkExtensionProperties> extensions(n);
        check(vkEnumerateDeviceExtensionProperties(gpu, nullptr, &n, extensions.data()));
        if (std::none_of(extensions.begin(), extensions.end(), [](const auto& ext) {
            return !std::strcmp(ext.extensionName, VK_KHR_SWAPCHAIN_EXTENSION_NAME);
        })) return false;
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, &n, nullptr));
        std::vector<VkSurfaceFormatKHR> formats(n);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, &n, formats.data()));
        VkFormatProperties src{}, dst{};
        vkGetPhysicalDeviceFormatProperties(gpu, rgbaFormat, &src);
        vkGetPhysicalDeviceFormatProperties(gpu, surfaceFormat, &dst);
        for (auto f : formats)
            if (f.format == surfaceFormat && f.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                if (!(dst.optimalTilingFeatures & VK_FORMAT_FEATURE_BLIT_DST_BIT)) return false;
                // Matching the window format avoids a full-frame channel conversion on every blit.
                constexpr VkFormatFeatureFlags needed = VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT |
                    VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BLEND_BIT | VK_FORMAT_FEATURE_BLIT_SRC_BIT |
                    VK_FORMAT_FEATURE_TRANSFER_SRC_BIT;
                output = (dst.optimalTilingFeatures & needed) == needed ? surfaceFormat : rgbaFormat;
                return output == surfaceFormat || (src.optimalTilingFeatures & VK_FORMAT_FEATURE_BLIT_SRC_BIT);
            }
        events();
        return false;
    }

    void create(VkPhysicalDevice gpu, VkDevice device) {
        if (chain) {
            check(vkDeviceWaitIdle(device));
            vkDestroySwapchainKHR(device, chain, nullptr);
            chain = {};
        }
        auto client=clientSize();
        if (!usable(client)) return;
        VkSurfaceCapabilitiesKHR caps;
        check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu, surface, &caps));
        if (!(caps.supportedUsageFlags & VK_IMAGE_USAGE_TRANSFER_DST_BIT) ||
            !(caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR))
            throw std::runtime_error("Surface does not support opaque transfers");
        if (caps.currentExtent.width == UINT32_MAX) {
            auto lo=caps.minImageExtent, hi=caps.maxImageExtent;
            caps.currentExtent={std::clamp(client.width,lo.width,hi.width),std::clamp(client.height,lo.height,hi.height)};
        }
        if (!usable(caps.currentExtent)) return;
        extent = caps.currentExtent;
        int w=int(extent.width), h=int(extent.height);
        if (controls) {
            fit={0,0,w,h};
            controls->resize(w,h);
        } else {
            // The offline stream has a fixed projection and keeps its aspect ratio.
            int fw=std::clamp(h*int(width)/int(height),1,w), fh=std::clamp(w*int(height)/int(width),1,h);
            fit={(w-fw)/2,(h-fh)/2,fw,fh};
        }
        VkSwapchainCreateInfoKHR info{.sType=VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR,
            .surface=surface, .minImageCount=caps.minImageCount, .imageFormat=surfaceFormat,
            .imageColorSpace=VK_COLOR_SPACE_SRGB_NONLINEAR_KHR, .imageExtent=extent, .imageArrayLayers=1,
            .imageUsage=VK_IMAGE_USAGE_TRANSFER_DST_BIT, .preTransform=caps.currentTransform,
            .compositeAlpha=VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR, .presentMode=VK_PRESENT_MODE_FIFO_KHR,
            .clipped=VK_TRUE};
#ifdef VK_USE_PLATFORM_WIN32_KHR
        // Keep a free image while the compositor reads the previous window frame.
        if (controls && (!caps.maxImageCount || caps.maxImageCount>=3))
            info.minImageCount=std::max(caps.minImageCount,3u);
#endif
        check(vkCreateSwapchainKHR(device, &info, nullptr, &chain));
        uint32_t n;
        check(vkGetSwapchainImagesKHR(device, chain, &n, nullptr));
        images.resize(n);
        check(vkGetSwapchainImagesKHR(device, chain, &n, images.data()));
        dirty = false;
    }

    VkExtent2D inputSize() const {
        if (controls && !controls->queue.empty()) {
            const auto& event=controls->queue.front();
            return {uint32_t(event.width),uint32_t(event.height)};
        }
        return {uint32_t(fit.w),uint32_t(fit.h)};
    }

    bool acquire(VkPhysicalDevice gpu, VkDevice device, VkExtent2D expected) {
        if (!acquired) {
            VkSemaphoreCreateInfo info{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
            check(vkCreateSemaphore(device, &info, nullptr, &acquired));
        }
        for (;;) {
            events();
            if (dirty) create(gpu, device);
            // The projection and the owner's widget tree must describe the same client area.
            auto size=inputSize();
            if (expected.width && (expected.width!=size.width || expected.height!=size.height)) return false;
            if (controls && (size.width!=extent.width || size.height!=extent.height)) return false;
            if (!chain) return true; // Keep servicing the pilot when minimized.
            auto rc = vkAcquireNextImageKHR(device, chain, 50000000, acquired, VK_NULL_HANDLE, &index);
            if (rc == VK_TIMEOUT || rc == VK_NOT_READY) continue;
            dirty = rc == VK_ERROR_OUT_OF_DATE_KHR || rc == VK_SUBOPTIMAL_KHR;
            if (rc == VK_ERROR_OUT_OF_DATE_KHR) continue;
            if (!dirty) check(rc);
            // Mapping or moving a window under a stationary pointer need not generate motion.
            // Waiting updates the physical coordinates without queueing an event for RC10.
            if (controls && controls->waiting()) samplePointer();
            return true;
        }
    }

    void blit(VkCommandBuffer cmd, VkImage src, VkExtent2D source, VkSubmitInfo& submit) {
        if (!chain) return;
        static constexpr VkPipelineStageFlags stage = VK_PIPELINE_STAGE_TRANSFER_BIT;
        submit.waitSemaphoreCount = 1;
        submit.pWaitSemaphores = &acquired;
        submit.pWaitDstStageMask = &stage;
        VkImageMemoryBarrier dst{.sType=VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER,
            .dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT, .oldLayout=VK_IMAGE_LAYOUT_UNDEFINED,
            .newLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, .srcQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED,
            .dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED, .image=images[index],
            .subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1}};
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &dst);
        // Fit the camera image without changing world proportions on window resize.
        int w = int(extent.width), h = int(extent.height);
        auto [x0, y0, fittedWidth, fittedHeight] = fit;
        // A retained pilot image may differ from the new extent. Preserve the client pixels.
        if (controls) {
            source.width=std::min(source.width,extent.width);
            source.height=std::min(source.height,extent.height);
            fittedWidth=int(source.width);
            fittedHeight=int(source.height);
        }
        if (w != fittedWidth || h != fittedHeight) {
            VkClearColorValue black{{0,0,0,1}};
            vkCmdClearColorImage(cmd, dst.image, dst.newLayout, &black, 1, &dst.subresourceRange);
            dst.oldLayout = dst.newLayout;
            dst.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                                 0, 0, nullptr, 0, nullptr, 1, &dst);
        }
        VkImageSubresourceLayers layer{VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        VkImageBlit region{layer, {{},{int(source.width),int(source.height),1}}, layer,
                           {{x0,y0,0},{x0+fittedWidth,y0+fittedHeight,1}}};
        vkCmdBlitImage(cmd, src, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, dst.image, dst.newLayout,
                       1, &region, VK_FILTER_NEAREST);
        dst.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        dst.dstAccessMask = 0;
        dst.oldLayout = dst.newLayout;
        dst.newLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &dst);
    }

    // Give the owner its input before waiting for the compositor. On Optimus,
    // saturating the FIFO alone can stall Present for almost half a second.
    void pace() {
#ifdef VK_USE_PLATFORM_WIN32_KHR
        // A key or button delivered during draw still needs the next panel.
        // Continuous pointer motion alone should not disable pacing on Optimus.
        if (!dirty && (!controls || std::none_of(controls->queue.begin(), controls->queue.end(),
                [](auto& e) { return e.kind!=PilotInput::motion; }))) DwmFlush();
#endif
    }

    void present(VkQueue queue, bool retained=false) {
        // Scene already waited for this submission's fence before reusing its resources.
        if (!chain) return;
        // Events received while drawing still refer to the previous image.
        bool first=!retained && controls && controls->waiting();
        if (!retained && controls) events();
        VkPresentInfoKHR info{.sType=VK_STRUCTURE_TYPE_PRESENT_INFO_KHR,
            .swapchainCount=1, .pSwapchains=&chain, .pImageIndices=&index};
        auto rc = vkQueuePresentKHR(queue, &info);
        if (!retained && (rc == VK_SUCCESS || rc == VK_SUBOPTIMAL_KHR)) {
            ++presented;
            if (first) {
                controls->scene=PilotInput::Scene::Visible;
                syncCursor();
            }
        }
        if (rc == VK_ERROR_OUT_OF_DATE_KHR || rc == VK_SUBOPTIMAL_KHR) dirty = true;
        else check(rc);
    }
};
