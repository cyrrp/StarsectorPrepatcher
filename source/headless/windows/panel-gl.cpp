// Launch the Windows WGL panel in the game's JDK. The executable selects
// high-performance graphics only for this process, leaving the player's JDK alone.
#define NOMINMAX
#include <windows.h>
#include <jni.h>
#include <bit>
#include <cstdio>
#include <filesystem>
#include <string>
#include <vector>

extern "C" {
__declspec(dllexport) DWORD NvOptimusEnablement = 1;
__declspec(dllexport) int AmdPowerXpressRequestHighPerformance = 1;
}

int wmain(int argc, wchar_t** argv) {
    // Panel <jdk-bin> <vm options> Panel <control file>
    if (argc<5 || std::wstring_view(argv[argc-2])!=L"Panel") return 2;
    std::filesystem::path bin(argv[1]);
    if (!bin.is_absolute() || !SetDllDirectoryW(bin.c_str())) return 3;
    auto lib=LoadLibraryW((bin/L"server"/L"jvm.dll").c_str());
    auto create=lib ? std::bit_cast<decltype(&JNI_CreateJavaVM)>(GetProcAddress(lib,"JNI_CreateJavaVM")) : nullptr;
    if (!create) {
        std::fprintf(stderr,"Unable to open the panel JVM, error %lu\n",GetLastError());
        return 4;
    }
    std::vector<std::string> strings(argc-4);
    std::vector<JavaVMOption> options(argc-4);
    for (int i=0; i<argc-4; ++i) {
        int n=WideCharToMultiByte(CP_ACP,0,argv[2+i],-1,nullptr,0,nullptr,nullptr);
        if (!n) return 5;
        strings[i].resize(n);
        if (!WideCharToMultiByte(CP_ACP,0,argv[2+i],-1,strings[i].data(),n,nullptr,nullptr)) return 5;
        options[i].optionString=strings[i].data();
    }
    JavaVMInitArgs config{JNI_VERSION_28,static_cast<jint>(options.size()),options.data(),JNI_FALSE};
    JavaVM* vm{};
    JNIEnv* env{};
    int rc=create(&vm,reinterpret_cast<void**>(&env),&config);
    if (rc!=JNI_OK) {
        std::fprintf(stderr,"Cannot launch the panel JVM (%d)\n",rc);
        return 6;
    }
    auto type=env->FindClass("Panel");
    auto main=type ? env->GetStaticMethodID(type,"main","([Ljava/lang/String;)V") : nullptr;
    if (main) {
        auto slot=argv[argc-1];
        auto text=env->NewString(reinterpret_cast<const jchar*>(slot),jsize(std::wcslen(slot)));
        auto args=env->NewObjectArray(1,env->FindClass("java/lang/String"),text);
        if (args) env->CallStaticVoidMethod(type,main,args);
    }
    if (env->ExceptionCheck()) { env->ExceptionDescribe(); rc=1; }
    vm->DestroyJavaVM();
    return rc;
}
