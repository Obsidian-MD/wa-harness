package com.wa.harness;

import android.content.ContentProvider;
import android.content.Context;
import android.content.pm.ProviderInfo;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Instantiates and attaches essential WhatsApp ContentProviders between
 * AppShell.attachBaseContext() and AppShell.onCreate(), isolating :npci providers.
 */
public final class WaVirtualProviders {
    private static final class ProviderSpec {
        final String className;
        final String authority;

        ProviderSpec(String className, String authority) {
            this.className = className;
            this.authority = authority;
        }
    }

    private static final ProviderSpec[] BOOT_PROVIDERS = {
            new ProviderSpec(
                    "com.google.firebase.provider.FirebaseInitProvider",
                    "com.whatsapp.firebaseinitprovider"),
            new ProviderSpec(
                    "com.whatsapp.accountswitching.AccountSwitchingContentProvider",
                    "com.whatsapp.accountswitching.AccountSwitchingContentProvider"),
            new ProviderSpec(
                    "com.whatsapp.backup.google.restart.RestartAppContentProvider",
                    "com.whatsapp.backup.google.restart.RestartAppContentProvider"),
            new ProviderSpec(
                    "com.whatsapp.media.contentprovider.MediaProvider",
                    "com.whatsapp.provider.media"),
            new ProviderSpec(
                    "com.whatsapp.instrumentation.product.api.InstrumentationProvider",
                    "com.whatsapp.provider.instrumentation")
    };

    private static final Map<String, ContentProvider> sProviders = new LinkedHashMap<>();

    private WaVirtualProviders() {}

    public static void installBootProviders(
            Context waContext,
            ClassLoader waClassLoader,
            WaRuntime.LogSink sink) {
        for (ProviderSpec spec : BOOT_PROVIDERS) {
            if (sProviders.containsKey(spec.authority)) {
                continue;
            }
            try {
                Class<?> cls = Class.forName(spec.className, true, waClassLoader);
                ContentProvider provider = (ContentProvider) cls.getDeclaredConstructor().newInstance();

                ProviderInfo info = new ProviderInfo();
                info.name = spec.className;
                info.packageName = waContext.getPackageName();
                info.authority = spec.authority;
                info.applicationInfo = waContext.getApplicationInfo();
                info.enabled = true;
                info.exported = false;

                provider.attachInfo(waContext, info);
                sProviders.put(spec.authority, provider);
                if (sink != null) {
                    sink.log("    [Provider OK] " + spec.className + " (" + spec.authority + ")");
                }
            } catch (Throwable t) {
                if (sink != null) {
                    sink.log("    [Provider WARN] " + spec.className + " falhou: " + t);
                }
            }
        }
    }

    public static ContentProvider getByAuthority(String authority) {
        return sProviders.get(authority);
    }
}
