/*
 * Module: log.c
 * Purpose: Thread-safe logging with stderr/stdout, file and history-ring sinks.
 *
 * - Output format is strictly parseable: [HH:MM:SS.mmm] [LEVEL] [module] message.
 * - ERROR and WARN levels stream to stderr; INFO, DEBUG, and TRACE stream to stdout.
 * - Thread-safe synchronization via pthread_mutex prevents log line interleaving.
 * - Supports optional simultaneous file logging via WA_LOG_FILE or wa_log_set_file().
 */

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include "wa/log.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdarg.h>
#include <time.h>
#include <pthread.h>
#include <ctype.h>

#ifdef __ANDROID__
#include <android/log.h>
#endif

static wa_log_level_t s_log_level = WA_LOG_LEVEL_INFO;
static FILE* s_file_target = NULL;
static pthread_mutex_t s_log_mutex = PTHREAD_MUTEX_INITIALIZER;
static bool s_initialized = false;

#define WA_LOG_RING_CAPACITY 512
#define WA_LOG_LINE_MAX 512
static char s_log_ring[WA_LOG_RING_CAPACITY][WA_LOG_LINE_MAX];
static size_t s_log_ring_head = 0;
static size_t s_log_ring_total = 0;

static const char* level_to_string(wa_log_level_t level) {
    switch (level) {
        case WA_LOG_LEVEL_ERROR:
            return "ERROR";
        case WA_LOG_LEVEL_WARN:
            return "WARN ";
        case WA_LOG_LEVEL_INFO:
            return "INFO ";
        case WA_LOG_LEVEL_DEBUG:
            return "DEBUG";
        case WA_LOG_LEVEL_TRACE:
            return "TRACE";
        default:
            return "UNKWN";
    }
}

bool wa_log_parse_level(const char* str, wa_log_level_t* out_level) {
    if (!str || !out_level)
        return false;

    char buf[16] = {0};
    size_t len = strlen(str);
    if (len >= sizeof(buf))
        len = sizeof(buf) - 1;
    for (size_t i = 0; i < len; i++) {
        buf[i] = (char)tolower((unsigned char)str[i]);
    }

    if (strcmp(buf, "error") == 0) {
        *out_level = WA_LOG_LEVEL_ERROR;
        return true;
    }
    if (strcmp(buf, "warn") == 0 || strcmp(buf, "warning") == 0) {
        *out_level = WA_LOG_LEVEL_WARN;
        return true;
    }
    if (strcmp(buf, "info") == 0) {
        *out_level = WA_LOG_LEVEL_INFO;
        return true;
    }
    if (strcmp(buf, "debug") == 0) {
        *out_level = WA_LOG_LEVEL_DEBUG;
        return true;
    }
    if (strcmp(buf, "trace") == 0) {
        *out_level = WA_LOG_LEVEL_TRACE;
        return true;
    }
    return false;
}

void wa_log_init(void) {
    pthread_mutex_lock(&s_log_mutex);
    if (s_initialized) {
        pthread_mutex_unlock(&s_log_mutex);
        return;
    }

    const char* env_level = getenv("WA_LOG_LEVEL");
    if (env_level && env_level[0] != '\0') {
        wa_log_level_t lvl;
        if (wa_log_parse_level(env_level, &lvl)) {
            s_log_level = lvl;
        }
    }

    const char* env_file = getenv("WA_LOG_FILE");
    if (env_file && env_file[0] != '\0') {
        s_file_target = fopen(env_file, "a");
    }

    s_initialized = true;
    pthread_mutex_unlock(&s_log_mutex);
}

void wa_log_set_level(wa_log_level_t level) {
    pthread_mutex_lock(&s_log_mutex);
    s_log_level = level;
    pthread_mutex_unlock(&s_log_mutex);
}

wa_log_level_t wa_log_get_level(void) {
    pthread_mutex_lock(&s_log_mutex);
    wa_log_level_t lvl = s_log_level;
    pthread_mutex_unlock(&s_log_mutex);
    return lvl;
}

bool wa_log_set_file(const char* path) {
    pthread_mutex_lock(&s_log_mutex);
    if (s_file_target && s_file_target != stdout && s_file_target != stderr) {
        fclose(s_file_target);
        s_file_target = NULL;
    }
    if (path && path[0] != '\0') {
        s_file_target = fopen(path, "a");
        if (!s_file_target) {
            pthread_mutex_unlock(&s_log_mutex);
            return false;
        }
    }
    pthread_mutex_unlock(&s_log_mutex);
    return true;
}

void wa_log_shutdown(void) {
    pthread_mutex_lock(&s_log_mutex);
    if (s_file_target && s_file_target != stdout && s_file_target != stderr) {
        fclose(s_file_target);
        s_file_target = NULL;
    }
    s_initialized = false;
    pthread_mutex_unlock(&s_log_mutex);
}

void wa_log_write(wa_log_level_t level, const char* module, const char* file, int line,
                  const char* fmt, ...) {
    if (level > s_log_level || level == WA_LOG_LEVEL_NONE) {
        return;
    }

    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    struct tm tm_buf;
    localtime_r(&ts.tv_sec, &tm_buf);
    int msec = (int)(ts.tv_nsec / 1000000L);

    char time_str[32];
    snprintf(time_str, sizeof(time_str), "%02d:%02d:%02d.%03d", tm_buf.tm_hour, tm_buf.tm_min,
             tm_buf.tm_sec, msec);

    const char* lvl_str = level_to_string(level);
    const char* mod = (module && module[0] != '\0') ? module : "core";

    char message[2048];
    va_list args;
    va_start(args, fmt);
    vsnprintf(message, sizeof(message), fmt, args);
    va_end(args);

    FILE* stream = (level <= WA_LOG_LEVEL_WARN) ? stderr : stdout;

    pthread_mutex_lock(&s_log_mutex);

    /* Store formatted log message in circular history buffer for crash analysis */
    char ring_entry[WA_LOG_LINE_MAX];
    int n = snprintf(ring_entry, sizeof(ring_entry), "[%s] [%s] [%-6s] %.*s", time_str, lvl_str,
                     mod, (int)(sizeof(ring_entry) - 40), message);
    if (n > 0) {
        memcpy(s_log_ring[s_log_ring_head], ring_entry, sizeof(ring_entry));
        s_log_ring[s_log_ring_head][WA_LOG_LINE_MAX - 1] = '\0';
        s_log_ring_head = (s_log_ring_head + 1) % WA_LOG_RING_CAPACITY;
        s_log_ring_total++;
    }

    if (file && line > 0) {
        fprintf(stream, "[%s] [%s] [%-6s] %s (%s:%d)\n", time_str, lvl_str, mod, message, file,
                line);
        if (s_file_target) {
            fprintf(s_file_target, "[%s] [%s] [%-6s] %s (%s:%d)\n", time_str, lvl_str, mod, message,
                    file, line);
            fflush(s_file_target);
        }
#ifdef __ANDROID__
        int prio = ANDROID_LOG_INFO;
        switch (level) {
            case WA_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
            case WA_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
            case WA_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO;  break;
            case WA_LOG_LEVEL_DEBUG: prio = ANDROID_LOG_DEBUG; break;
            case WA_LOG_LEVEL_TRACE: prio = ANDROID_LOG_VERBOSE; break;
            default: prio = ANDROID_LOG_UNKNOWN; break;
        }
        __android_log_print(prio, mod, "%s (%s:%d)", message, file, line);
#endif
    } else {
        fprintf(stream, "[%s] [%s] [%-6s] %s\n", time_str, lvl_str, mod, message);
        if (s_file_target) {
            fprintf(s_file_target, "[%s] [%s] [%-6s] %s\n", time_str, lvl_str, mod, message);
            fflush(s_file_target);
        }
#ifdef __ANDROID__
        int prio = ANDROID_LOG_INFO;
        switch (level) {
            case WA_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
            case WA_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
            case WA_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO;  break;
            case WA_LOG_LEVEL_DEBUG: prio = ANDROID_LOG_DEBUG; break;
            case WA_LOG_LEVEL_TRACE: prio = ANDROID_LOG_VERBOSE; break;
            default: prio = ANDROID_LOG_UNKNOWN; break;
        }
        __android_log_print(prio, mod, "%s", message);
#endif
    }
    fflush(stream);

    pthread_mutex_unlock(&s_log_mutex);
}

size_t wa_log_dump_recent(char* buffer, size_t max_size, size_t max_lines) {
    if (!buffer || max_size == 0 || max_lines == 0) {
        return 0;
    }

    pthread_mutex_lock(&s_log_mutex);

    size_t available = s_log_ring_total < WA_LOG_RING_CAPACITY ? s_log_ring_total : WA_LOG_RING_CAPACITY;
    size_t count = available < max_lines ? available : max_lines;
    size_t start = 0;

    if (s_log_ring_total <= count) {
        start = 0;
    } else {
        start = (s_log_ring_head + WA_LOG_RING_CAPACITY - count) % WA_LOG_RING_CAPACITY;
    }

    size_t written = 0;
    buffer[0] = '\0';

    for (size_t i = 0; i < count; i++) {
        size_t idx = (start + i) % WA_LOG_RING_CAPACITY;
        int len = snprintf(buffer + written, max_size - written, "%s\n", s_log_ring[idx]);
        if (len <= 0 || written + (size_t)len >= max_size) {
            break;
        }
        written += (size_t)len;
    }

    pthread_mutex_unlock(&s_log_mutex);
    return written;
}
