package com.wa.mods.theme;

import android.app.Activity;
import android.content.res.Resources;

import com.wa.mods.api.ActivityListener;
import com.wa.mods.api.ModContext;
import com.wa.mods.api.PackInfo;
import com.wa.mods.api.WaMod;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The visual theme, as a mod. Reads {@code theme.json} from its data dir (overlaid by enabled
 * {@code wa.theme} packs), overrides WhatsApp's WDS colors and font through the harness resources, and
 * restyles toolbar/FAB/wallpaper/bubbles/text per activity. Contributes the "Aparência" settings entry.
 */
public final class Main implements WaMod {
    private ModContext ctx;

    @Override
    public void onEnable(ModContext ctx) {
        this.ctx = ctx;
        reapply();

        ctx.activities().add(new ActivityListener() {
            @Override public void onResumed(Activity a) {
                ThemeHook.applyToActivity(a);
            }
        });

        ctx.settings().category("personalization", "Personalização", 20);
        ctx.settings().entry("personalization", "home", "Aparência", "palette",
                () -> ThemeState.active.enabled,
                new ThemeSettings(this));

        ctx.packs().handle("wa.theme", enabled -> reapply());
    }

    @Override
    public void onDisable() {
        ThemeState.active = ThemeConfig.DISABLED;
        ctx = null;
    }

    ModContext ctx() {
        return ctx;
    }

    File themeFile() {
        return new File(ctx.dataDir(), "theme.json");
    }

    /** Re-resolve the theme and push it to the harness; the harness recreates the open activity. */
    void reapply() {
        Resources base = ctx.resources().waResources();
        int rootTheme = 0;
        try {
            rootTheme = ctx.hostContext().getApplicationInfo().theme;
        } catch (Throwable ignored) {
        }
        List<File> packThemes = new ArrayList<>();
        for (PackInfo p : ctx.packs().list("wa.theme")) {
            if (p.enabled()) {
                File f = new File(p.dir(), "theme.json");
                if (f.isFile()) packThemes.add(f);
            }
        }
        ThemeConfig cfg = ThemeResolver.resolve(ctx.dataDir(), packThemes, base, rootTheme);
        ThemeState.active = cfg;
        ctx.resources().setColorOverrides(cfg.enabled ? cfg.colorOverrides : null);
        ctx.resources().setTypeface(cfg.enabled ? cfg.customTypeface : null);
    }
}
