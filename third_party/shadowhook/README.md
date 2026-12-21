shadowhook 2.0.0 (MIT), vendored for ARM-only linking.
Upstream: https://github.com/bytedance/android-inline-hook (com.bytedance.android:shadowhook:2.0.0).
The AGP prefab resolver rejects any ABI a dependency lacks a library for, and shadowhook ships only
arm64-v8a and armeabi-v7a; vendoring it keeps the x86 / x86_64 builds (which do not use it) working.
