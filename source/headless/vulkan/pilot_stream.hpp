#pragma once

#include <algorithm>
#include <cstring>
#include <span>
#include <stdexcept>
#include <system_error>
#include <chrono>
#include <thread>
#ifdef _WIN32
#include <winsock2.h>
#include <afunix.h>
#include <windows.h>
#else
#include <poll.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#endif

// The launcher supplies a local Unix socket.
// A negative read means there are no bytes yet, zero means orderly end of input.
class PilotStream {
#ifdef _WIN32
    SOCKET fd=INVALID_SOCKET;
    WSAEVENT network=WSA_INVALID_EVENT;
    void disconnect() {
        if (fd!=INVALID_SOCKET) closesocket(fd);
        fd=INVALID_SOCKET;
    }
#else
    int fd=-1;
    void disconnect() {
        if (fd>=0) ::close(fd);
        fd=-1;
    }
#endif
    bool attach(const char* path,bool retry) {
        sockaddr_un address{};
        address.sun_family=AF_UNIX;
        if (std::strlen(path)>=sizeof(address.sun_path)) throw std::runtime_error("Pilot socket path too long");
        std::strcpy(address.sun_path,path);
#ifdef _WIN32
        fd=::socket(AF_UNIX,SOCK_STREAM,0);
        if (fd==INVALID_SOCKET)
            throw std::system_error(WSAGetLastError(),std::system_category(),"Pilot socket");
        if (::connect(fd,reinterpret_cast<sockaddr*>(&address),sizeof(address))==SOCKET_ERROR) {
            int error=WSAGetLastError();
            disconnect();
            if (retry && (error==WSAECONNREFUSED || GetFileAttributesA(path)==INVALID_FILE_ATTRIBUTES)) return false;
            throw std::system_error(error,std::system_category(),"Pilot connection");
        }
        WSAResetEvent(network);
        if (WSAEventSelect(fd,network,FD_READ|FD_WRITE|FD_CLOSE)==SOCKET_ERROR)
            throw std::system_error(WSAGetLastError(),std::system_category(),"Pilot event selection");
#else
        fd=::socket(AF_UNIX,SOCK_STREAM|SOCK_CLOEXEC,0);
        if (fd<0) throw std::system_error(errno,std::generic_category(),"Pilot socket");
        if (::connect(fd,reinterpret_cast<sockaddr*>(&address),sizeof(address))<0) {
            int error=errno;
            disconnect();
            if (retry && (error==ENOENT || error==ECONNREFUSED)) return false;
            throw std::system_error(error,std::generic_category(),"Pilot connection");
        }
#endif
        return true;
    }
public:
    bool reconnect(const char* path,Window& window) {
        disconnect();
        try {
            for (;;) {
                window.events();
                if (attach(path,true)) return true;
#ifdef _WIN32
                window.wait(40);
#else
                pollfd idle{-1,0,0};
                window.wait(idle,40);
#endif
            }
        } catch (const Window::Closed&) { return false; }
    }

    ~PilotStream() {
        disconnect();
#ifdef _WIN32
        if (network!=WSA_INVALID_EVENT) {
            WSACloseEvent(network);
            WSACleanup();
        }
#endif
    }
    void connect(const char* path) {
#ifdef _WIN32
        WSADATA data{};
        if (int error=WSAStartup(MAKEWORD(2,2),&data))
            throw std::system_error(error,std::system_category(),"Pilot Winsock");
        network=WSACreateEvent();
        if (network==WSA_INVALID_EVENT) {
            int error=WSAGetLastError();
            WSACleanup();
            throw std::system_error(error,std::system_category(),"Pilot socket event");
        }
#endif
        // bind(2) publishes the Unix socket before listen(2) can accept a
        // client. Retry just as on owner changes, with a bound at startup.
        using namespace std::chrono;
        const auto limit=steady_clock::now()+seconds(1);
        while (!attach(path,steady_clock::now()<limit)) std::this_thread::sleep_for(milliseconds(2));
    }
#ifdef _WIN32
    int read(char* target,size_t size) {
        int n=::recv(fd,target,int(size),0);
        if (n<0 && WSAGetLastError()!=WSAEWOULDBLOCK)
            throw std::system_error(WSAGetLastError(),std::system_category(),"Pilot frames");
        return n;
    }
    size_t write(const char* p,size_t size,bool closing) {
        int n=::send(fd,p,int(size),0);
        if (n<0 && WSAGetLastError()!=WSAEWOULDBLOCK && !closing)
            throw std::system_error(WSAGetLastError(),std::system_category(),"Pilot controls");
        return n>0 ? size_t(n) : 0;
    }
    void wait(Window& window,bool,int ms) {
        window.wait(ms,network);
        WSANETWORKEVENTS events{};
        if (WSAEnumNetworkEvents(fd,network,&events)==SOCKET_ERROR)
            throw std::system_error(WSAGetLastError(),std::system_category(),"Pilot socket events");
    }
#else
    int read(char* target,size_t size) {
        auto n=::recv(fd,target,size,MSG_DONTWAIT);
        if (n<0 && errno!=EAGAIN && errno!=EWOULDBLOCK && errno!=EINTR)
            throw std::system_error(errno,std::generic_category(),"Pilot frames");
        return int(n);
    }
    size_t write(const char* p,size_t size,bool closing) {
        auto n=::send(fd,p,size,MSG_DONTWAIT|MSG_NOSIGNAL);
        if (n<0 && errno!=EAGAIN && errno!=EWOULDBLOCK && errno!=EINTR && !closing)
            throw std::system_error(errno,std::generic_category(),"Pilot controls");
        return n>0 ? size_t(n) : 0;
    }
    void wait(Window& window,bool writing,int ms) {
        pollfd ready{fd,short(POLLIN|(writing ? POLLOUT : 0)),0};
        window.wait(ready,ms);
    }
#endif

    // QUIT or a handoff can follow a partial nonblocking MSN1 write. Finish
    // those packets before sending EOF, then let an in-flight frame drain.
    void finish(std::span<const char> pending) {
        auto ready=[&](short events,int timeout) {
#ifdef _WIN32
            WSAPOLLFD active{fd,events,0};
            int n=WSAPoll(&active,1,timeout);
#else
            pollfd active{fd,events,0};
            int n=::poll(&active,1,timeout);
            if (n<0 && errno==EINTR) n=0;
#endif
            if (n==0) return events==POLLOUT; // Retry send within its deadline, never recv without data.
            return n>0 && (active.revents&events);
        };
        // The control reader drains independently of the simulation. A busy
        // socket is not a reason to cut an accepted save or the final QUIT.
        constexpr auto timeout=std::chrono::seconds(30);
        auto until=Clock::now()+timeout;
        try {
            while (!pending.empty()) {
                auto n=write(pending.data(),pending.size(),false);
                if (n) {
                    pending=pending.subspan(n);
                    until=Clock::now()+timeout;
                } else {
                    auto ms=std::chrono::ceil<std::chrono::milliseconds>(until-Clock::now()).count();
                    if (ms<=0) throw std::runtime_error("Pilot control reader stalled on shutdown");
                    if (!ready(POLLOUT,int(ms))) return;
                }
            }
        } catch (const std::system_error&) {
            return; // Peer already disconnected during shutdown.
        }
#ifdef _WIN32
        ::shutdown(fd,SD_SEND);
#else
        ::shutdown(fd,SHUT_WR);
#endif
        char drain[16384];
        auto deadline=Clock::now()+std::chrono::seconds(1);
        while (Clock::now()<deadline && ready(POLLIN,100))
            if (::recv(fd,drain,sizeof drain,0)<=0) break;
    }
};
