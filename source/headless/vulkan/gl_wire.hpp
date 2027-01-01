#pragma once
#include <array>
#include <cerrno>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <fcntl.h>
#include <poll.h>
#include <span>
#include <stdexcept>
#include <sys/socket.h>
#include <unistd.h>

namespace glbridge {
// Local Linux SOCK_SEQPACKET. GL announces the device, Vulkan returns a dedicated
// RGBA8 allocation (offset zero) and two binary semaphores. Reply{0,0} confirms import.
// Reply{0,1} means that the Java host has finished loading its panels.
// A zero sequence prefixes every Offer, including a replacement after a resize.
// Frames use positive, consecutive sequence numbers, optional bytes and one Reply each.
using UUID = std::array<uint8_t,16>;
struct Device { UUID gpu, driver; bool operator==(const Device&) const = default; };
struct Offer { Device id; uint64_t bytes; uint32_t width, height; };
struct Reply { uint64_t sequence, mask; };
constexpr size_t maxBytes = 65536;

inline void require(bool ok, const char* text) { if (!ok) throw std::runtime_error(text); }
struct Handles {
    int fd[3]{-1,-1,-1}; // memory, GL may paint, Vulkan may sample
    Handles() = default;
    Handles(const Handles&) = delete;
    Handles& operator=(const Handles&) = delete;
    ~Handles() { for (int h : fd) if (h >= 0) ::close(h); }
};

class Channel {
    int socket = -1;
public:
    Channel() = default;
    Channel(const Channel&) = delete;
    Channel& operator=(const Channel&) = delete;
    ~Channel() { close(); }
    void close() { if (socket >= 0) ::close(socket); socket = -1; }
    bool active() const { return socket >= 0; }
    bool readable() const {
        pollfd p{socket, POLLIN, 0};
        return poll(&p, 1, 0)>0;
    }
    void attach(int fd) {
        require(!active() && fd >= 3, "invalid layer socket");
        socket = fd;
        int type = 0;
        socklen_t len = sizeof(type);
        require(!getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &len) && type == SOCK_SEQPACKET &&
                !fcntl(fd, F_SETFD, FD_CLOEXEC), "expected inherited SOCK_SEQPACKET");
    }
    template<class T>
    bool send(T header, std::span<const std::byte> data = {}, const Handles* files = nullptr) const {
        iovec vec[] = {{&header,sizeof(header)}, {const_cast<std::byte*>(data.data()),data.size()}};
        msghdr m{};
        m.msg_iov = vec;
        m.msg_iovlen = data.empty() ? 1 : 2;
        alignas(cmsghdr) unsigned char c[CMSG_SPACE(sizeof(Handles::fd))]{};
        if (files) {
            m.msg_control = c;
            m.msg_controllen = sizeof(c);
            auto* h = CMSG_FIRSTHDR(&m);
            h->cmsg_len = CMSG_LEN(sizeof(files->fd));
            h->cmsg_level = SOL_SOCKET;
            h->cmsg_type = SCM_RIGHTS;
            std::memcpy(CMSG_DATA(h), files->fd, sizeof(files->fd));
        }
        ssize_t sent;
        do sent = sendmsg(socket, &m, MSG_DONTWAIT | MSG_NOSIGNAL); while (sent < 0 && errno == EINTR);
        return sent == ssize_t(sizeof(header) + data.size());
    }

    // Payload length, including zero for an empty frame, or -1 on disconnect/timeout.
    template<class T>
    int receive(T& header, int timeout, std::span<std::byte> data = {}, Handles* files = nullptr) const {
        using Clock = std::chrono::steady_clock;
        auto limit = Clock::now() + std::chrono::milliseconds(timeout);
        pollfd p{socket,POLLIN,0};
        for (;;) {
            int rc = poll(&p, 1, timeout);
            if (rc > 0) break;
            if (rc == 0 || errno != EINTR) return -1;
            if (timeout >= 0) {
                timeout = std::chrono::ceil<std::chrono::milliseconds>(limit - Clock::now()).count();
                if (timeout <= 0) return -1;
            }
        }
        iovec vec[] = {{&header,sizeof(header)}, {data.data(),data.size()}};
        msghdr m{};
        m.msg_iov = vec;
        m.msg_iovlen = data.empty() ? 1 : 2;
        alignas(cmsghdr) unsigned char c[CMSG_SPACE(sizeof(Handles::fd))]{};
        if (files) {
            m.msg_control = c;
            m.msg_controllen = sizeof(c);
        }
        ssize_t got = recvmsg(socket, &m, MSG_DONTWAIT | MSG_CMSG_CLOEXEC);
        if (got < 0) return -1;
        if (files && m.msg_controllen) {
            auto* h = CMSG_FIRSTHDR(&m);
            if (!h || h->cmsg_level != SOL_SOCKET || h->cmsg_type != SCM_RIGHTS) return -1;
            size_t bytes = h->cmsg_len - CMSG_LEN(0);
            if (bytes != sizeof(files->fd)) {
                for (size_t i=0; i<bytes/sizeof(int); ++i) ::close(reinterpret_cast<int*>(CMSG_DATA(h))[i]);
                return -1;
            }
            std::memcpy(files->fd, CMSG_DATA(h), bytes);
        }
        if (got < ssize_t(sizeof(header)) || (m.msg_flags & (MSG_TRUNC | MSG_CTRUNC))) return -1;
        return int(got - sizeof(header));
    }
};
}
