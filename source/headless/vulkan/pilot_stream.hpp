#pragma once

#include <cstring>
#include <stdexcept>
#include <system_error>
#include <chrono>
#ifdef _WIN32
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

// The Win32 child uses private inherited pipes. On Linux the launcher supplies a Unix socket.
// A negative read means there are no bytes yet, zero means orderly end of input.
class PilotStream {
#ifdef _WIN32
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
public:
    ~PilotStream() {
        if (worker) {
            { std::lock_guard lock(guard); closing=true; }
            space.notify_one();
            // The producer can enter ReadFile just after an initial cancellation.
            do { CancelSynchronousIo(worker); } while (WaitForSingleObject(worker,5)==WAIT_TIMEOUT);
            CloseHandle(worker);
        }
        if (ready) CloseHandle(ready);
    }
    void connect(const char* path) {
        if (std::strcmp(path,"-") || GetFileType(in)!=FILE_TYPE_PIPE || GetFileType(out)!=FILE_TYPE_PIPE)
            throw std::runtime_error("Run Play.cmd to launch this window");
        buffer.resize(1u<<20);
        ready=CreateEventW(nullptr,TRUE,FALSE,nullptr);
        if (!ready || !(worker=CreateThread(nullptr,0,receive,this,0,nullptr))) failed("Pilot frame reader");
    }
    int read(char* target,size_t size) {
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
        DWORD sent{};
        if (!WriteFile(out,p,size,&sent,nullptr) && !closing) failed("Pilot controls");
        return sent;
    }
    void wait(Window& window,bool,int ms) { window.wait(ms,ready); }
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
