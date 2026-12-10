#include <android/log.h>
#include <jni.h>
#include <shadowhook.h>
#include <sys/system_properties.h>

#include <atomic>
#include <chrono>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <unordered_map>

#include "lsplant.hpp"
#include "xdl.h"

#define LOG_TAG "AntiGemLSPlant"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::mutex g_hook_mutex;
std::unordered_map<void *, void *> g_target_to_stub;

std::atomic<bool> g_init_ok{false};
std::atomic<bool> g_art_opened{false};
std::atomic<int> g_shadowhook_err{-1};
std::atomic<int> g_inline_hook_count{0};
std::atomic<int> g_symbols_resolved{0};
std::atomic<int> g_symbols_missed{0};
std::atomic<long long> g_init_time_ms{0};
std::string g_init_message = "Not initialized";

void *InlineHooker(void *target, void *hooker) {
    if (!target || !hooker) {
        return nullptr;
    }
    void *orig = nullptr;
    void *stub = shadowhook_hook_func_addr(target, hooker, &orig);
    if (!stub || !orig) {
        int err = shadowhook_get_errno();
        LOGE("shadowhook_hook_func_addr failed for %p: errno=%d (%s)",
             target, err, shadowhook_to_errmsg(err));
        return nullptr;
    }
    {
        std::lock_guard<std::mutex> lock(g_hook_mutex);
        g_target_to_stub[target] = stub;
    }
    g_inline_hook_count.fetch_add(1, std::memory_order_relaxed);
    return orig;
}

bool InlineUnhooker(void *func) {
    if (!func) {
        return false;
    }
    void *stub = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_hook_mutex);
        auto it = g_target_to_stub.find(func);
        if (it == g_target_to_stub.end()) {
            return false;
        }
        stub = it->second;
        g_target_to_stub.erase(it);
    }
    int rc = shadowhook_unhook(stub);
    if (rc != 0) {
        int err = shadowhook_get_errno();
        LOGW("shadowhook_unhook failed for %p: errno=%d (%s)",
             func, err, shadowhook_to_errmsg(err));
        return false;
    }
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *) {
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK || !env) {
        return JNI_ERR;
    }

    const auto started = std::chrono::steady_clock::now();

    // 1. Initialize ShadowHook in UNIQUE mode: LSPlant hookers call `orig` directly without
    // SHADOWHOOK_STACK_SCOPE(), whereas SHARED mode leaks its per-thread recursion frame and
    // skips subsequent calls on the same thread.
    int sh_rc = shadowhook_init(SHADOWHOOK_MODE_UNIQUE, false);
    int sh_err = (sh_rc == 0) ? 0 : shadowhook_get_errno();
    g_shadowhook_err.store(sh_err, std::memory_order_relaxed);
    if (sh_rc != 0 && sh_err != SHADOWHOOK_ERRNO_OK && sh_err != SHADOWHOOK_ERRNO_INIT_ERRNO) {
        LOGW("shadowhook_init returned %d (errno=%d: %s)", sh_rc, sh_err, shadowhook_to_errmsg(sh_err));
    }

    // 2. Open libart.so via xDL (bypasses Android linker namespace restrictions)
    void *art_raw = xdl_open("libart.so", XDL_DEFAULT);
    if (!art_raw) {
        art_raw = xdl_open("libart.so", XDL_TRY_FORCE_LOAD);
    }
    std::unique_ptr<void, decltype(&xdl_close)> art{art_raw, xdl_close};
    if (!art) {
        g_art_opened.store(false, std::memory_order_relaxed);
        g_init_ok.store(false, std::memory_order_relaxed);
        g_init_message = "Failed to open libart.so via xDL";
        LOGE("%s", g_init_message.c_str());
        return JNI_VERSION_1_6;
    }
    g_art_opened.store(true, std::memory_order_relaxed);

    // 3. Configure LSPlant InitInfo with stealth trampoline naming
    lsplant::InitInfo info{
        .inline_hooker = InlineHooker,
        .inline_unhooker = InlineUnhooker,
        .art_symbol_resolver = [&](std::string_view symbol) -> void * {
            std::string sym(symbol);
            void *addr = xdl_sym(art.get(), sym.c_str(), nullptr);
            if (!addr) {
                addr = xdl_dsym(art.get(), sym.c_str(), nullptr);
            }
            if (addr) {
                g_symbols_resolved.fetch_add(1, std::memory_order_relaxed);
            } else {
                g_symbols_missed.fetch_add(1, std::memory_order_relaxed);
            }
            return addr;
        },
        .art_symbol_prefix_resolver = [&](std::string_view prefix) -> void * {
            std::string sym(prefix);
            void *addr = xdl_sym(art.get(), sym.c_str(), nullptr);
            if (!addr) {
                addr = xdl_dsym_prefix(art.get(), sym.c_str(), nullptr);
            }
            if (addr) {
                g_symbols_resolved.fetch_add(1, std::memory_order_relaxed);
            } else {
                g_symbols_missed.fetch_add(1, std::memory_order_relaxed);
            }
            return addr;
        },
        .generated_class_name = "androidx.core.internal.MethodProxy_",
        .generated_source_name = "MethodProxy.java",
        .generated_field_name = "delegate",
        .generated_method_name = "{target}",
    };

    bool ok = lsplant::Init(env, info);
    const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - started
    ).count();

    g_init_time_ms.store(elapsed, std::memory_order_relaxed);
    g_init_ok.store(ok, std::memory_order_relaxed);
    if (ok) {
        g_init_message = "LSPlant initialized via ShadowHook + xDL";
        LOGI("LSPlant init SUCCESS in %lld ms (inlineHooks=%d, symbols=%d)",
             static_cast<long long>(elapsed),
             g_inline_hook_count.load(),
             g_symbols_resolved.load());
    } else {
        g_init_message = "lsplant::Init() returned false (check logcat tag LSPlant for missing ART symbols)";
        LOGE("LSPlant init FAILED in %lld ms (inlineHooks=%d, resolved=%d, missed=%d)",
             static_cast<long long>(elapsed),
             g_inline_hook_count.load(),
             g_symbols_resolved.load(),
             g_symbols_missed.load());
    }

    return JNI_VERSION_1_6;
}

JNIEXPORT jboolean JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_isInitialized(JNIEnv *, jclass) {
    return g_init_ok.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_isArtOpened(JNIEnv *, jclass) {
    return g_art_opened.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_getShadowHookErrno(JNIEnv *, jclass) {
    return g_shadowhook_err.load(std::memory_order_relaxed);
}

JNIEXPORT jint JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_getInlineHookCount(JNIEnv *, jclass) {
    return g_inline_hook_count.load(std::memory_order_relaxed);
}

JNIEXPORT jint JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_getResolvedSymbolCount(JNIEnv *, jclass) {
    return g_symbols_resolved.load(std::memory_order_relaxed);
}

JNIEXPORT jlong JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_getInitTimeMs(JNIEnv *, jclass) {
    return static_cast<jlong>(g_init_time_ms.load(std::memory_order_relaxed));
}

JNIEXPORT jstring JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_getInitMessage(JNIEnv *env, jclass) {
    return env->NewStringUTF(g_init_message.c_str());
}

JNIEXPORT jobject JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_nativeHook(
    JNIEnv *env,
    jclass,
    jobject targetMethod,
    jobject hookerObject,
    jobject callbackMethod
) {
    if (!g_init_ok.load(std::memory_order_relaxed) || !targetMethod || !hookerObject || !callbackMethod) {
        return nullptr;
    }
    return lsplant::Hook(env, targetMethod, hookerObject, callbackMethod);
}

JNIEXPORT jboolean JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_nativeUnhook(JNIEnv *env, jclass, jobject targetMethod) {
    if (!g_init_ok.load(std::memory_order_relaxed) || !targetMethod) {
        return JNI_FALSE;
    }
    return lsplant::UnHook(env, targetMethod) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_nativeIsHooked(JNIEnv *env, jclass, jobject method) {
    if (!g_init_ok.load(std::memory_order_relaxed) || !method) {
        return JNI_FALSE;
    }
    return lsplant::IsHooked(env, method) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_nativeDeoptimize(JNIEnv *env, jclass, jobject method) {
    if (!g_init_ok.load(std::memory_order_relaxed) || !method) {
        return JNI_FALSE;
    }
    return lsplant::Deoptimize(env, method) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_nativeMakeClassInheritable(JNIEnv *env, jclass, jclass targetClass) {
    if (!g_init_ok.load(std::memory_order_relaxed) || !targetClass) {
        return JNI_FALSE;
    }
    return lsplant::MakeClassInheritable(env, targetClass) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_ai_antigem_box_lsplant_LSPlantNative_nativeMakeDexFileTrusted(JNIEnv *env, jclass, jobject cookie) {
    if (!g_init_ok.load(std::memory_order_relaxed) || !cookie) {
        return JNI_FALSE;
    }
    return lsplant::MakeDexFileTrusted(env, cookie) ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
