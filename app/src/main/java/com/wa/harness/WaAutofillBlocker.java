package com.wa.harness;

import android.content.Context;
import android.view.autofill.AutofillManager;

import java.lang.reflect.Field;

/**
 * Disables Android Autofill on WhatsApp contexts/activities so focused inputs (e.g. MentionableEntry)
 * do not pass ComponentInfo{com.whatsapp/...} under the Host UID to AutofillManagerService,
 * which otherwise rejects the UID without completing SyncResultReceiver and freezes the UI thread for 5000ms.
 */
public final class WaAutofillBlocker {
    private static volatile Field sServiceField;
    private static volatile Field sEnabledField;
    private static volatile boolean sFieldsResolved = false;

    private WaAutofillBlocker() {}

    @SuppressWarnings({"JavaReflectionMemberAccess", "PrivateApi"})
    private static synchronized void ensureFields() {
        if (sFieldsResolved) {
            return;
        }
        try {
            sServiceField = AutofillManager.class.getDeclaredField("mService");
            sServiceField.setAccessible(true);
            sEnabledField = AutofillManager.class.getDeclaredField("mEnabled");
            sEnabledField.setAccessible(true);
        } catch (Throwable ignored) {
        }
        sFieldsResolved = true;
    }

    public static AutofillManager disable(AutofillManager afm) {
        if (afm == null) {
            return null;
        }
        ensureFields();
        try {
            if (sServiceField != null) {
                sServiceField.set(afm, null);
            }
            if (sEnabledField != null) {
                sEnabledField.setBoolean(afm, false);
            }
        } catch (Throwable ignored) {
        }
        return afm;
    }

    public static AutofillManager disableForContext(Context context) {
        if (context == null) {
            return null;
        }
        AutofillManager afm = context.getSystemService(AutofillManager.class);
        return disable(afm);
    }
}
