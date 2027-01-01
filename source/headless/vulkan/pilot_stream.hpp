#pragma once

#include <cstring>
#include <stdexcept>
#include <system_error>
#include <chrono>
#ifdef _WIN32
#include <winsock2.h>
#include <afunix.h>
#include <windows.h>
#include <condition_variable>
#include <mutex>
#include <vector>
#else
#include <poll.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#endif

// The launcher supplies a local Unix socket. A direct Win32 battle still uses private inherited pipes.
// A negative read means there are no bytes yet, zero means orderly end of input.
class PilotStream {
#ifdef _WIN32
    SOCKET fd=INVALID_SOCKET;
    WSAEVENT network=WSA_INVALID_EVENT;
    HANDLE in = GetStdHandle(STD_INPUT_HANDLE), out = GetStdHandle(STD_OUTPUT_HANDLE);
    // ProcessBuilder's anonymous pipe fills many times per pose. A ReadFile
    // pending between writes keeps that handshake out of the present loop.
    HANDLE worker{}, ready{};
    std::mutex guard;
    std::condition_variable space;
    std::vector<char> buffer;
    size_t head{}, used{};
    bool closing{}, ended{};
    DWORD error{};
    static void failed(const char* operation) {
        throw std::system_error(GetLastError(),std::system_category(),operation);
    }
    static DWORD WINAPI receive(void* context) {
        auto& self=*static_cast<PilotStream*>(context);
        std::unique_lock lock(self.guard);
        for (;;) {
            self.space.wait(lock,[&]{return self.closing || self.used<self.buffer.size();});
            if (self.closing) return 0;
            size_t pos=(self.head+self.used)%self.buffer.size();
            DWORD size=DWORD(std::min(self.buffer.size()-pos,self.buffer.size()-self.used));
            lock.unlock();
            DWORD n{};
            DWORD err=ReadFile(self.in,self.buffer.data()+pos,size,&n,nullptr) ? 0 : GetLastError();
            lock.lock();
            if (err || !n) {
                self.ended=true;
                if (err!=ERROR_BROKEN_PIPE) self.error=err;
                SetEvent(self.ready);
                return 0;
            }
            if (!self.used) SetEvent(self.ready);
            self.used+=n;
        }
    }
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
                if (window.controls && window.controls->quit) return false;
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
        if (worker) {
            { std::lock_guard lock(guard); closing=true; }
            space.notify_one();
            // The producer can enter ReadFile just after an initial cancellation.
            do { CancelSynchronousIo(worker); } while (WaitForSingleObject(worker,5)==WAIT_TIMEOUT);
            CloseHandle(worker);
        }
        if (ready) CloseHandle(ready);
#endif
    }
#ifdef _WIN32
    void connect(const char* path) {
        if (std::strcmp(path,"-")) {
            WSADATA data{};
            if (int error=WSAStartup(MAKEWORD(2,2),&data))
                throw std::system_error(error,std::system_category(),"Pilot Winsock");
            network=WSACreateEvent();
            if (network==WSA_INVALID_EVENT) {
                int error=WSAGetLastError();
                WSACleanup();
                throw std::system_error(error,std::system_category(),"Pilot socket event");
            }
            attach(path,false);
            return;
        }
        if (GetFileType(in)!=FILE_TYPE_PIPE || GetFileType(out)!=FILE_TYPE_PIPE)
            throw std::runtime_error("Run Play.cmd to launch this window");
        buffer.resize(1u<<20);
        ready=CreateEventW(nullptr,TRUE,FALSE,nullptr);
        if (!ready || !(worker=CreateThread(nullptr,0,receive,this,0,nullptr))) failed("Pilot frame reader");
    }
    int read(char* target,size_t size) {
        if (network!=WSA_INVALID_EVENT) {
            int n=::recv(fd,target,int(size),0);
            if (n<0 && WSAGetLastError()!=WSAEWOULDBLOCK)
                throw std::system_error(WSAGetLastError(),std::system_category(),"Pilot frames");
            return n;
        }
        std::lock_guard lock(guard);
        if (!used) {
            if (error) throw std::system_error(error,std::system_category(),"Reading pilot frames");
            return ended ? 0 : -1;
        }
        size_t n=std::min({size,used,buffer.size()-head});
        std::memcpy(target,buffer.data()+head,n);
        head=(head+n)%buffer.size();
        if (used==buffer.size()) space.notify_one();
        used-=n;
        if (!used && !ended) ResetEvent(ready);
        return int(n);
    }
    size_t write(const char* p,size_t size,bool closing) {
        if (network!=WSA_INVALID_EVENT) {
            int n=::send(fd,p,int(size),0);
            if (n<0 && WSAGetLastError()!=WSAEWOULDBLOCK && !closing)
                throw std::system_error(WSAGetLastError(),std::system_category(),"Pilot controls");
            return n>0 ? size_t(n) : 0;
        }
        DWORD sent{};
        if (!WriteFile(out,p,size,&sent,nullptr) && !closing) failed("Pilot controls");
        return sent;
    }
    void wait(Window& window,bool,int ms) {
        if (network==WSA_INVALID_EVENT) return window.wait(ms,ready);
        window.wait(ms,network);
        WSANETWORKEVENTS events{};
        if (WSAEnumNetworkEvents(fd,network,&events)==SOCKET_ERROR)
            throw std::system_error(WSAGetLastError(),std::system_category(),"Pilot socket events");
    }
    void finish() {
        if (network!=WSA_INVALID_EVENT) {
            ::shutdown(fd,SD_SEND);
            auto deadline=Clock::now()+std::chrono::seconds(1);
            char drain[16384];
            WSAPOLLFD active{fd,POLLIN,0};
            while (Clock::now()<deadline && WSAPoll(&active,1,100)>0)
                if (::recv(fd,drain,sizeof drain,0)<=0) break;
            return;
        }
        CloseHandle(out);
        out=INVALID_HANDLE_VALUE;
    }
#else
    void connect(const char* path) { attach(path,false); }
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
    void finish() {
        ::shutdown(fd,SHUT_WR);
        auto deadline=Clock::now()+std::chrono::seconds(1);
        char drain[16384];
        pollfd active{fd,POLLIN,0};
        while (Clock::now()<deadline && ::poll(&active,1,100)>0)
            if (::recv(fd,drain,sizeof drain,MSG_DONTWAIT)<=0) break;
    }
#endif
};
