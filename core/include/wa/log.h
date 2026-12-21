/*
 * Header: log.h
 * Purpose: Thread-safe logging API with severity thresholds, an optional file sink and an
 *          in-memory history ring.
 */

#pragma once

#include <stdbool.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef enum {
    WA_LOG_LEVEL_NONE = 0,
    WA_LOG_LEVEL_ERROR = 1,
    WA_LOG_LEVEL_WARN = 2,
    WA_LOG_LEVEL_INFO = 3,
    WA_LOG_LEVEL_DEBUG = 4,
    WA_LOG_LEVEL_TRACE = 5
} wa_log_level_t;

/**
 * Initializes the logging subsystem.
 * Reads configuration from environment variable WA_LOG_LEVEL if set
 * (options: error, warn, info, debug, trace). Default level is INFO.
 */
void wa_log_init(void);

/**
 * Sets the active logging threshold.
 * Messages below this severity level are discarded.
 */
void wa_log_set_level(wa_log_level_t level);

/**
 * Parses a string to a log level.
 * Accepts "error", "warn", "warning", "info", "debug", "trace" (case-insensitive).
 * Returns true if parsed successfully.
 */
bool wa_log_parse_level(const char* str, wa_log_level_t* out_level);

/**
 * Returns current logging threshold.
 */
wa_log_level_t wa_log_get_level(void);

/**
 * Configures an optional file output target.
 * When set, logs are written both to standard output/error and to this file.
 */
bool wa_log_set_file(const char* path);

/**
 * Flushes buffers and closes file handles if open.
 */
void wa_log_shutdown(void);

/**
 * Copies the recent log history from the in-memory circular ring buffer
 * into the provided buffer, up to max_lines entries. Returns number of bytes written.
 */
size_t wa_log_dump_recent(char* buffer, size_t max_size, size_t max_lines);

/**
 * Internal log dispatcher. Do not call directly; use macros below.
 */
void wa_log_write(wa_log_level_t level, const char* module, const char* file, int line,
                  const char* fmt, ...) __attribute__((format(printf, 5, 6)));

/* Public logging macros */
#define WA_LOG_ERROR(mod, fmt, ...) \
    wa_log_write(WA_LOG_LEVEL_ERROR, (mod), NULL, 0, (fmt), ##__VA_ARGS__)

#define WA_LOG_WARN(mod, fmt, ...) \
    wa_log_write(WA_LOG_LEVEL_WARN, (mod), NULL, 0, (fmt), ##__VA_ARGS__)

#define WA_LOG_INFO(mod, fmt, ...) \
    wa_log_write(WA_LOG_LEVEL_INFO, (mod), NULL, 0, (fmt), ##__VA_ARGS__)

#define WA_LOG_DEBUG(mod, fmt, ...) \
    wa_log_write(WA_LOG_LEVEL_DEBUG, (mod), __FILE__, __LINE__, (fmt), ##__VA_ARGS__)

#define WA_LOG_TRACE(mod, fmt, ...) \
    wa_log_write(WA_LOG_LEVEL_TRACE, (mod), __FILE__, __LINE__, (fmt), ##__VA_ARGS__)

#ifdef __cplusplus
}
#endif
