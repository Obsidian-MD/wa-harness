/*
 * File: wa_art_hooks.cpp
 * Purpose: JNI bridge from com.wa.harness.trace.hooks.WaArtHook to LSPlant (ART method hooks),
 *          with ShadowHook as the inline hooker and libart.so symbol resolver.
 *          Built as its own library so nothing here is loaded while the "method" channel is off.
 */

#include <jni.h>
#include <android/log.h>
#include <lsplant.hpp>
#include <shadowhook.h>

#include <mutex>
#include <string>
#include <unordered_map>

#define TAG "WaArtHook"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

std::mutex g_stubs_lock;
std::unordered_map<void *, void *> g_stubs;  // original function -> ShadowHook stub
void *g_libart = nullptr;
bool g_ready = false;

void *InlineHook(void *target, void *hooker) {
    void *original = nullptr;
    void *stub = shadowhook_hook_func_addr(target, hooker, &original);
    if (stub == nullptr) {
        LOGE("inline hook failed: %s", shadowhook_to_errmsg(shadowhook_get_errno()));
        return nullptr;
    }
    std::lock_guard<std::mutex> guard(g_stubs_lock);
    g_stubs[original] = stub;
    return original;
}

bool InlineUnhook(void *original) {
    void *stub;
    {
        std::lock_guard<std::mutex> guard(g_stubs_lock);
        auto it = g_stubs.find(original);
        if (it == g_stubs.end()) return false;
        stub = it->second;
        g_stubs.erase(it);
    }
    return shadowhook_unhook(stub) == 0;
}

void *ResolveArtSymbol(std::string_view name) {
    if (g_libart == nullptr) return nullptr;
    std::string symbol(name);
    void *address = shadowhook_dlsym(g_libart, symbol.c_str());
    return address;
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_wa_harness_trace_hooks_WaArtHook_nativeInit(JNIEnv *env, jclass) {
    if (g_ready) return JNI_TRUE;
    int rc = shadowhook_init(SHADOWHOOK_MODE_UNIQUE, false);
    if (rc != 0) {
        LOGE("shadowhook_init rc=%d %s", rc, shadowhook_to_errmsg(rc));
        return JNI_FALSE;
    }
    g_libart = shadowhook_dlopen("libart.so");
    if (g_libart == nullptr) {
        LOGE("shadowhook_dlopen(libart.so) failed");
        return JNI_FALSE;
    }
    lsplant::InitInfo info{
        .inline_hooker = InlineHook,
        .inline_unhooker = InlineUnhook,
        .art_symbol_resolver = ResolveArtSymbol,
        // ShadowHook has no prefix lookup; exact matches already come from art_symbol_resolver.
        .art_symbol_prefix_resolver = [](std::string_view) -> void * { return nullptr; },
    };
    g_ready = lsplant::Init(env, info);
    LOGI("lsplant::Init = %d", g_ready);
    return g_ready ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_wa_harness_trace_hooks_WaArtHook_nativeHook(JNIEnv *env, jclass, jobject target,
                                                     jobject hooker, jobject callback) {
    if (!g_ready) return nullptr;
    return lsplant::Hook(env, target, hooker, callback);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_wa_harness_trace_hooks_WaArtHook_nativeUnhook(JNIEnv *env, jclass, jobject target) {
    if (!g_ready) return JNI_FALSE;
    return lsplant::UnHook(env, target) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_wa_harness_trace_hooks_WaArtHook_nativeDeoptimize(JNIEnv *env, jclass, jobject target) {
    if (!g_ready) return JNI_FALSE;
    return lsplant::Deoptimize(env, target) ? JNI_TRUE : JNI_FALSE;
}
