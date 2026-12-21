package com.wa.mods.inspector;

import android.app.Activity;

import com.wa.mods.api.ActivityListener;
import com.wa.mods.api.ModContext;
import com.wa.mods.api.PackInfo;
import com.wa.mods.api.WaMod;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * The on-screen inspector, as a mod. Shows a floating bubble on WhatsApp screens to pick any element,
 * edit its colors/size/opacity/visibility as persistent rules, and manage those rules. Rules live in
 * {@code data/rules.json} and can be shared as {@code .wapack} packs of type {@code wa.inspector.rules}.
 */
public final class Main implements WaMod {
    private static ModContext ctx;

    @Override
    public void onEnable(ModContext context) {
        ctx = context;
        reloadRules();

        ctx.activities().add(new ActivityListener() {
            @Override public void onResumed(Activity a) {
                RuleEngine.applyToActivity(a);
                // the harness's own settings screens carry this extra (WaSettingsHost.EXTRA_SCREEN); no bubble over them
                boolean settings = a.getIntent() != null && a.getIntent().hasExtra("wa_harness_screen");
                if (!settings && Config.bubbleEnabled(ctx.dataDir())) {
                    InspectorOverlay.attachBubble(a);
                }
            }
        });

        ctx.settings().category("personalization", "Personalização", 20);
        ctx.settings().entry("personalization", "home", "Inspetor de tela", "eye",
                () -> Config.bubbleEnabled(ctx.dataDir()), new InspectorSettings());

        ctx.packs().handle("wa.inspector.rules", enabled -> reloadRules());
    }

    @Override
    public void onDisable() {
        ctx = null;
    }

    static ModContext ctx() {
        return ctx;
    }

    static File dataDir() {
        return ctx.dataDir();
    }

    static void reloadRules() {
        if (ctx == null) return;
        RuleEngine.loadUser(ctx.dataDir());
        List<File> packFiles = new ArrayList<>();
        for (PackInfo p : ctx.packs().list("wa.inspector.rules")) {
            if (p.enabled()) {
                File f = new File(p.dir(), "rules.json");
                if (f.isFile()) packFiles.add(f);
            }
        }
        RuleEngine.setPackRules(packFiles);
    }
}
