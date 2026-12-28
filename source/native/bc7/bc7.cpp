#include <jni.h>
#include "ispc_texcomp.h"
#include <algorithm>
#include <cstdlib>
#include <cstring>
#include <new>

// ISPC emits both entry points with the same C ABI as its public dispatcher.
extern "C" {
void CompressBlocksBC7_ispc_sse2(rgba_surface*, uint8_t*, bc7_enc_settings*);
void CompressBlocksBC7_ispc_avx2(rgba_surface*, uint8_t*, bc7_enc_settings*);
}

namespace {
constexpr int Batch = 512;
constexpr int Block = 16;

// The AVX2 kernel uses FMA and BMI2 too. GCC checks OS vector-state support
// when reporting AVX support. SSE2 is part of the x86-64 baseline.
auto selectKernel() {
    if (__builtin_cpu_supports("avx") && __builtin_cpu_supports("avx2") &&
        __builtin_cpu_supports("fma") && __builtin_cpu_supports("bmi2"))
        return CompressBlocksBC7_ispc_avx2;
    return CompressBlocksBC7_ispc_sse2;
}

void fail(JNIEnv* env, const char* type, const char* reason) {
    if (jclass error = env->FindClass(type)) env->ThrowNew(error, reason);
}

struct Solid {
    uint32_t color;
    bool valid;
    alignas(4) uint8_t bytes[Block];
};

// A call owns its scratch space. Neither the JVM heap nor a Java array is
// pinned during compression. Each batch produces one contiguous JNI write.
struct Job {
    decltype(&CompressBlocksBC7_ispc_sse2) compress = selectKernel();
    bc7_enc_settings settings;
    uint32_t rgba[4][4 * Batch];
    alignas(4) uint8_t coded[Batch * Block];
    alignas(4) uint8_t sorted[Batch * Block];
    int positions[Batch];
    Solid colors[1024]{};
    int pending = 0;
    int count = 0;

    Job() { GetProfile_alpha_basic(&settings); }

    void add(const uint8_t* src, int w, int h, int x, int y) {
        bool solid = true;
        auto first = &rgba[0][4 * pending];
        for (int i = 0; i < 4; ++i) {
            auto row = &rgba[i][4 * pending];
            auto in = src + 4 * (std::min(y + i, h - 1) * w + x);
            int n = std::min(w - x, 4);
            std::memcpy(row, in, 4 * n);
            for (int j = n; j < 4; ++j) row[j] = row[n - 1];
            solid &= row[0] == *first && row[1] == *first && row[2] == *first && row[3] == *first;
        }
        if (solid) {
            auto& entry = colors[(*first * 2654435761u) >> 22];
            if (!entry.valid || entry.color != *first) {
                rgba_surface surface{reinterpret_cast<uint8_t*>(first), 4, 4, sizeof(rgba[0])};
                compress(&surface, entry.bytes, &settings);
                entry.color = *first;
                entry.valid = true;
            }
            std::memcpy(sorted + Block * count, entry.bytes, Block);
        } else {
            positions[pending++] = count;
        }
        ++count;
    }

    bool flush(JNIEnv* env, jbyteArray dest, int& offset) {
        if (pending) {
            rgba_surface surface{reinterpret_cast<uint8_t*>(rgba), 4 * pending, 4, sizeof(rgba[0])};
            compress(&surface, coded, &settings);
            for (int i = 0; i < pending; ++i)
                std::memcpy(sorted + Block * positions[i], coded + Block * i, Block);
        }
        env->SetByteArrayRegion(dest, offset, Block * count, reinterpret_cast<jbyte*>(sorted));
        offset += Block * count;
        pending = count = 0;
        return !env->ExceptionCheck();
    }

    void encode(JNIEnv* env, const uint8_t* src, int w, int h, jbyteArray dest, int offset) {
        for (;;) {
            for (int y = 0; y < h; y += 4) {
                for (int x = 0; x < w; x += 4) {
                    add(src, w, h, x, y);
                    if (count == Batch && !flush(env, dest, offset)) return;
                }
            }
            if (w == 1 && h == 1) break;
            src += 4 * w * h;
            w = std::max(1, w / 2);
            h = std::max(1, h / 2);
        }
        if (count) flush(env, dest, offset);
    }
};
}

extern "C" JNIEXPORT void JNICALL
Java_com_starsector_prepatcher_agent_Bc7Encoder_encode(
        JNIEnv* env, jclass, jobject rgba, jint width, jint height, jbyteArray result, jint offset) {
    constexpr auto invalid = "java/lang/IllegalArgumentException";
    if (!rgba || !result || offset < 0 || width < 1 || height < 1 || width > 8192 || height > 8192)
        return fail(env, invalid, "Invalid BC7 buffers, dimensions or offset");

    auto src = static_cast<const uint8_t*>(env->GetDirectBufferAddress(rgba));
    if (!src) return fail(env, invalid, "BC7 requires a direct RGBA buffer");

    // Validate the entire mip chain before touching any output bytes.
    jlong input = 0, output = offset;
    for (int w = width, h = height;; w = std::max(1, w / 2), h = std::max(1, h / 2)) {
        input += 4LL * w * h;
        output += Block * ((w + 3) / 4) * ((h + 3) / 4);
        if (w == 1 && h == 1) break;
    }
    if (env->GetDirectBufferCapacity(rgba) < input || env->GetArrayLength(result) < output)
        return fail(env, invalid, "BC7 mip chain exceeds buffer capacity");

    jclass buffer = env->GetObjectClass(rgba);
    if (!buffer) return;
    auto position = env->GetMethodID(buffer, "position", "()I");
    if (!position) return;
    auto limit = env->GetMethodID(buffer, "limit", "()I");
    if (!limit) return;
    int start = env->CallIntMethod(rgba, position);
    if (env->ExceptionCheck()) return;
    int end = env->CallIntMethod(rgba, limit);
    if (env->ExceptionCheck()) return;
    if (start != 0 || end < input) return fail(env, invalid, "Invalid BC7 source buffer range");

    void* memory = std::malloc(sizeof(Job));
    if (!memory) return fail(env, "java/lang/OutOfMemoryError", "BC7 encoder scratch buffer");
    auto job = new(memory) Job;
    job->encode(env, src, width, height, result, offset);
    job->~Job();
    std::free(memory);
}
