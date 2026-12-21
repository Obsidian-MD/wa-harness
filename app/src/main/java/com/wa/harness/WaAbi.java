package com.wa.harness;

import android.os.Build;
import android.os.Process;

/** Primary ABI of the current process, used to pick the right lib/<abi> entry in an APK. */
public final class WaAbi {
    private WaAbi() {}

    /** e.g. "arm64-v8a". The hosted WhatsApp shares the process, so this is its ABI too. */
    public static String current() {
        String[] abis = Process.is64Bit() ? Build.SUPPORTED_64_BIT_ABIS : Build.SUPPORTED_32_BIT_ABIS;
        return (abis != null && abis.length > 0) ? abis[0] : Build.CPU_ABI;
    }

    /** The same ABI as a split-config name component, e.g. "arm64_v8a". */
    public static String splitSuffix() {
        return current().replace('-', '_');
    }
}
