/*
 * Module: wa_mod_trace_native.c
 * Purpose: Optional mod (mod API v2) that mirrors the logcat output of WhatsApp's native libraries
 *          (__android_log_print / vprint / write imported by libwhatsapp.so, libwhatsappmerged.so
 *          and libwa_log.so, the source of the "WhatsAppJni" tag) to the WaTrace "native" channel.
 *          The original call still goes to logcat. Loaded only while the "native" channel is on.
 *          It also mirrors STUN-class UDP packets (first byte < 0x40) exchanged with relay ports
 *          3478/3480 through sendto/sendmsg/recvfrom/recvmsg, as hex, to the channel and to logcat
 *          (tag WaNet) so a live call can be followed with adb.
 */

#include <android/log.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <stdatomic.h>
#include <stdint.h>
#include <sys/socket.h>
#include <stdarg.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>

#include "wa/mod_api.h"

#define MSG_MAX 2048

static const wa_mod_host_t* g_host = NULL;

static size_t json_escape(char* out, size_t cap, const char* in) {
    size_t n = 0;
    for (; in != NULL && *in != 0 && n + 7 < cap; in++) {
        unsigned char c = (unsigned char)*in;
        if (c == '"' || c == '\\') {
            out[n++] = '\\';
            out[n++] = (char)c;
        } else if (c < 0x20) {
            n += (size_t)snprintf(out + n, cap - n, "\\u%04x", c);
        } else {
            out[n++] = (char)c;
        }
    }
    out[n] = 0;
    return n;
}

static void emit(int prio, const char* tag, const char* msg) {
    if (g_host == NULL || g_host->trace_emit == NULL) return;
    char tag_esc[256];
    char msg_esc[MSG_MAX * 2];
    char payload[sizeof(tag_esc) + sizeof(msg_esc) + 64];
    json_escape(tag_esc, sizeof(tag_esc), tag);
    json_escape(msg_esc, sizeof(msg_esc), msg);
    snprintf(payload, sizeof(payload), "{\"prio\":%d,\"tag\":\"%s\",\"msg\":\"%s\"}", prio, tag_esc, msg_esc);
    g_host->trace_emit("native", "log", payload);
}

static int hook_log_write(int prio, const char* tag, const char* text) {
    emit(prio, tag, text);
    return __android_log_write(prio, tag, text);
}

static int hook_log_vprint(int prio, const char* tag, const char* fmt, va_list ap) {
    char msg[MSG_MAX];
    vsnprintf(msg, sizeof(msg), fmt, ap);
    emit(prio, tag, msg);
    return __android_log_write(prio, tag, msg);
}

static int hook_log_print(int prio, const char* tag, const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    int rc = hook_log_vprint(prio, tag, fmt, ap);
    va_end(ap);
    return rc;
}

#define NET_HEX_MAX 700
#define NET_EVENTS_MAX 3000

static atomic_int g_net_events;

static int relay_peer(const struct sockaddr* sa, char* ip, size_t cap, int* port) {
    if (sa == NULL) return 0;
    if (sa->sa_family == AF_INET) {
        const struct sockaddr_in* in = (const struct sockaddr_in*)sa;
        *port = ntohs(in->sin_port);
        inet_ntop(AF_INET, &in->sin_addr, ip, (socklen_t)cap);
    } else if (sa->sa_family == AF_INET6) {
        const struct sockaddr_in6* in6 = (const struct sockaddr_in6*)sa;
        *port = ntohs(in6->sin6_port);
        inet_ntop(AF_INET6, &in6->sin6_addr, ip, (socklen_t)cap);
    } else {
        return 0;
    }
    return *port == 3478 || *port == 3480;
}

static void net_emit(const char* dir, int fd, const struct sockaddr* sa, const uint8_t* buf, size_t len) {
    if (buf == NULL || len < 20 || (buf[0] & 0xC0) != 0) return;
    struct sockaddr_storage peer;
    if (sa == NULL) {
        socklen_t plen = sizeof(peer);
        if (getpeername(fd, (struct sockaddr*)&peer, &plen) != 0) return;
        sa = (const struct sockaddr*)&peer;
    }
    char ip[64];
    int port = 0;
    if (!relay_peer(sa, ip, sizeof(ip), &port)) return;
    if (atomic_fetch_add(&g_net_events, 1) >= NET_EVENTS_MAX) return;
    size_t n = len < NET_HEX_MAX ? len : NET_HEX_MAX;
    char hex[NET_HEX_MAX * 2 + 1];
    for (size_t i = 0; i < n; i++) snprintf(hex + i * 2, 3, "%02x", buf[i]);
    hex[n * 2] = 0;
    char payload[sizeof(hex) + 160];
    snprintf(payload, sizeof(payload), "{\"dir\":\"%s\",\"peer\":\"%s:%d\",\"len\":%zu,\"hex\":\"%s\"}",
             dir, ip, port, len, hex);
    if (g_host != NULL && g_host->trace_emit != NULL) g_host->trace_emit("native", "net.stun", payload);
    __android_log_write(ANDROID_LOG_INFO, "WaNet", payload);
}

static ssize_t hook_sendto(int fd, const void* buf, size_t len, int flags, const struct sockaddr* to, socklen_t tolen) {
    ssize_t rc = sendto(fd, buf, len, flags, to, tolen);
    if (rc > 0) net_emit("out", fd, to, (const uint8_t*)buf, len);
    return rc;
}

static ssize_t hook_sendmsg(int fd, const struct msghdr* msg, int flags) {
    ssize_t rc = sendmsg(fd, msg, flags);
    if (rc > 0 && msg != NULL && msg->msg_iovlen > 0)
        net_emit("out", fd, (const struct sockaddr*)msg->msg_name, (const uint8_t*)msg->msg_iov[0].iov_base,
                 msg->msg_iov[0].iov_len);
    return rc;
}

static ssize_t hook_recvfrom(int fd, void* buf, size_t len, int flags, struct sockaddr* from, socklen_t* fromlen) {
    struct sockaddr_storage local;
    socklen_t local_len = sizeof(local);
    if (from == NULL) {
        from = (struct sockaddr*)&local;
        fromlen = &local_len;
    }
    ssize_t rc = recvfrom(fd, buf, len, flags, from, fromlen);
    if (rc > 0) net_emit("in", fd, from, (const uint8_t*)buf, (size_t)rc);
    return rc;
}

static ssize_t hook_recvmsg(int fd, struct msghdr* msg, int flags) {
    ssize_t rc = recvmsg(fd, msg, flags);
    if (rc > 0 && msg != NULL && msg->msg_iovlen > 0) {
        size_t n = msg->msg_iov[0].iov_len < (size_t)rc ? msg->msg_iov[0].iov_len : (size_t)rc;
        net_emit("in", fd, msg->msg_namelen > 0 ? (const struct sockaddr*)msg->msg_name : NULL,
                 (const uint8_t*)msg->msg_iov[0].iov_base, n);
    }
    return rc;
}

__attribute__((visibility("default")))
int wa_mod_init(const wa_mod_host_t* host, wa_mod_info_t* out_info) {
    if (out_info != NULL && out_info->size >= sizeof(wa_mod_info_t)) {
        out_info->api_version = WA_MOD_API_VERSION;
        out_info->id = "wa_mod_trace_native";
        out_info->name = "WaTrace native log mirror";
        out_info->version = "0.2.0";
    }
    if (host == NULL || host->api_version < 2u || host->size < sizeof(wa_mod_host_t)) return -1;
    g_host = host;

    static const char* const libs[] = {"/libwhatsapp.so", "/libwhatsappmerged.so", "/libwa_log.so"};
    for (size_t i = 0; i < sizeof(libs) / sizeof(libs[0]); i++) {
        host->hook_loaded_symbol(libs[i], "__android_log_print", (void*)hook_log_print, NULL);
        host->hook_loaded_symbol(libs[i], "__android_log_vprint", (void*)hook_log_vprint, NULL);
        host->hook_loaded_symbol(libs[i], "__android_log_write", (void*)hook_log_write, NULL);
    }
    static const char* const net_libs[] = {"/libwhatsapp.so", "/libwhatsappmerged.so"};
    for (size_t i = 0; i < sizeof(net_libs) / sizeof(net_libs[0]); i++) {
        host->hook_loaded_symbol(net_libs[i], "sendto", (void*)hook_sendto, NULL);
        host->hook_loaded_symbol(net_libs[i], "sendmsg", (void*)hook_sendmsg, NULL);
        host->hook_loaded_symbol(net_libs[i], "recvfrom", (void*)hook_recvfrom, NULL);
        host->hook_loaded_symbol(net_libs[i], "recvmsg", (void*)hook_recvmsg, NULL);
    }
    if (host->log_info != NULL) host->log_info("WaTraceNative", "wa_mod_trace_native v0.2.0 registrado");
    return 0;
}
