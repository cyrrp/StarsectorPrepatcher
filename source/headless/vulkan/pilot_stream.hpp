#pragma once

#include <cstring>
#include <stdexcept>
#include <system_error>
#include <chrono>
#ifdef _WIN32
#include <windows.h>
#else
#include <poll.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#endif

// The Win32 child uses private inherited pipes. On Linux the launcher supplies a Unix socket.
// A negative read means there are no bytes yet, zero means orderly end of input.
class PilotStream {
#ifdef _WIN32
    HANDLE in = GetStdHandle(STD_INPUT_HANDLE), out = GetStdHandle(STD_OUTPUT_HANDLE);
    static void failed(const char* operation) {
        throw std::system_error(GetLastError(),std::system_category(),operation);
    }
public:
    void connect(const char* path) {
        if (std::strcmp(path,"-") || GetFileType(in)!=FILE_TYPE_PIPE || GetFileType(out)!=FILE_TYPE_PIPE)
            throw std::runtime_error("Run Play.cmd to launch this window");
    }
    int read(char* target,size_t size) {
        DWORD available{},bytes{};
        if (!PeekNamedPipe(in,nullptr,0,nullptr,&available,nullptr)) {
            if (GetLastError()==ERROR_BROKEN_PIPE) return 0;
            failed("Pilot frames");
        }
        if (!available) return -1;
        if (!ReadFile(in,target,std::min(size_t(available),size),&bytes,nullptr)) {
            if (GetLastError()==ERROR_BROKEN_PIPE) return 0;
            failed("Reading pilot frames");
        }
        return int(bytes);
    }
    size_t write(const char* p,size_t size,bool closing) {
        DWORD sent{};
        if (!WriteFile(out,p,size,&sent,nullptr) && !closing) failed("Pilot controls");
        return sent;
    }
    void wait(Window& window,bool,int ms) { window.wait(ms); }
    void finish() {
        CloseHandle(out);
        out=INVALID_HANDLE_VALUE;
    }
#else
    int fd=-1;
public:
    ~PilotStream() { if (fd>=0) ::close(fd); }
    void connect(const char* path) {
        sockaddr_un address{.sun_family=AF_UNIX};
        if (std::strlen(path)>=sizeof(address.sun_path)) throw std::runtime_error("Pilot socket path too long");
        std::strcpy(address.sun_path,path);
        fd=::socket(AF_UNIX,SOCK_STREAM|SOCK_CLOEXEC,0);
        if (fd<0 || ::connect(fd,reinterpret_cast<sockaddr*>(&address),sizeof(address))<0)
            throw std::system_error(errno,std::generic_category(),"Pilot connection");
    }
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
