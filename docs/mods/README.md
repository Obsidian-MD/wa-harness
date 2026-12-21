# WA Harness mods

A mod extends the harness that runs inside WhatsApp. Mods are loaded from disk at runtime, turned on
and off without restarting, and never compiled into the harness APK. A **pack** (`.wapack`) is data a
mod consumes; the loader hands a pack to whichever mod declared its type and never reads its contents.

The harness ships two mods as worked examples: `wa.inspector` (the on-screen inspector) and `wa.theme`
(the visual theme). Read their source under `mods/` alongside this document.

## Where mods live

```
/sdcard/WaHarness/<account>/
  mods/
    <mod-id>/
      manifest.json
      classes.dex            # a dex mod
      lib<name>.so           # or a native mod
      data/                  # the mod's own writable files (survives updates)
  packs/
    <pack-id>/
      manifest.json
      <payload>
```

`<account>` is `WaHarness` for the base install and `WaHarnessN` for a clone `com.wa.harness.cN`.
You can drop a `.wamod`/`.wapack` folder or zip here by hand (then use **Reler a pasta** in the
manager), or install through the manager from anywhere. A mod copied by hand shows up **disabled**;
you enable it yourself.

## Manifests

The loader reads only these fields. Everything else is yours.

```jsonc
// a mod
{
  "kind": "mod",
  "id": "wa.inspector",          // unique, stable; also the folder name
  "name": "Inspetor de tela",
  "version": "1.0.0",            // semver; a higher bundled version replaces an older install
  "author": "WA Harness",
  "api": 1,                       // mod API level (CURRENT_API)
  "entry": "com.wa.mods.inspector.Main",  // class implementing WaMod (dex mods)
  // "entrySo": "libmymod.so",    // or a native mod loaded anonymously
  "packTypes": ["wa.inspector.rules"]      // pack types this mod consumes (optional)
}
```

```jsonc
// a pack
{
  "kind": "pack",
  "id": "blue-bubbles",
  "name": "Bolhas azuis",
  "version": "1.0.0",
  "type": "wa.inspector.rules"    // must match a mod's packTypes entry
}
```

## The entry point

A dex mod's `entry` class implements `com.wa.mods.api.WaMod` and has a public no-arg constructor.

```java
public final class Main implements WaMod {
    @Override public void onEnable(ModContext ctx) {
        ctx.settings().category("personalization", "Personalização", 20);
        ctx.settings().entry("personalization", "home", "Meu mod", "palette",
                () -> Boolean.TRUE,                       // on/off dot, or null for none
                (ui, sub) -> ui.row("info", "Olá").value("v1").add());
        ctx.activities().add(new ActivityListener() {
            @Override public void onResumed(Activity a) { /* attach an overlay, restyle views */ }
        });
    }
    @Override public void onDisable() { /* stop threads / remove windows you added yourself */ }
}
```

The harness undoes every registration (settings entries, activity listeners, resource overrides) when
the mod is disabled, then recreates the open activity so the change shows. `onDisable` only has to drop
references and stop work the mod started on its own.

### `ModContext`

| Call | What it gives |
|------|----------|
| `id()` | the mod id |
| `dataDir()` | `mods/<id>/data`, writable, kept across updates |
| `hostContext()` | WhatsApp's own `Context` (its package, resources, theme) |
| `log()` | writes to the harness log under the mod id |
| `activities()` | `add(ActivityListener)` for WhatsApp activity create/resume/destroy |
| `settings()` | `category(...)` and `entry(...)` in the harness settings |
| `packs()` | `handle(type, h)`, `list(type)`, `exportDir(dir, name)` |
| `resources()` | `setColorOverrides(SparseIntArray)`, `setTypeface(Typeface)`, `waResources()` |
| `publicDir()` | `/sdcard/WaHarness/WaHarness[N]/<id>`, for files the user should find (exports, dumps); N is the copy number, none for the original; falls back to the app's external files dir without all-files access |
| `hooks()` | ART method hooks (see below) |
| `natives()` | events and controls of the harness's native layer (see below) |
| `wa()` | the hosted WhatsApp: `classLoader()`, `apkPath()`, `versionCode()`, `context()` (null before it starts) |

### Settings screens

`entry(...)` takes a `Screen`; its `build(ScreenUi, sub)` fills a list screen with the same look as the
built-in settings: `row(icon, label)` then one of `chevron()`, `value()`, `swatch()`, `toggle()`, plus
`state()`, `mono()`, `danger()`, `onClick()`, and `add()` to append. Also `scope()`, `divider()`,
`note()`, `custom(view)`, `open(sub)` (a subscreen, passed back as `sub`), `rebuild()`, `back()`,
`pickFile()`, `exportFile()` and `confirm()`. Icons are named from the harness set (e.g. `palette`,
`extension`, `pack`, `folder`, `download`); an unknown name draws blank. Rich overlays (the inspector's
bubble, spotlight and color picker) are drawn by the mod on the activity window, not through `ScreenUi`.

### Packs

A mod declares `packTypes` and calls `ctx.packs().handle(type, handler)`. The handler fires once now and
again whenever the enabled set changes (install, removal, toggle), receiving the enabled packs of that
type. `list(type)` returns all of them, enabled or not. The mod reads each pack's files under
`PackInfo.dir()`; `exportDir(dir, name)` zips a folder into a `.wapack` the user can save.

### Resources

`setColorOverrides` maps WhatsApp color resource ids to ARGB; `setTypeface` replaces its fonts. The
harness merges the overrides of all enabled mods and drops a mod's when it is disabled.

### Hooks

`hooks().hook(target, callback)` replaces a method of WhatsApp or the framework and returns the backup
`Method` that runs the original (`backup.invoke(thisObject, params)`); `callback.call(args)` gets `this`
first for instance methods. `ready()` starts the engine on first use; `error()` says why it cannot run.
A method holds one callback at a time: hooking a method another mod already holds returns null.

`unhook(target)` detaches the callback and calls go straight to the original again. The native hook stays
in place for the life of the process, because removing it while a thread is inside the method corrupts
the heap; hooking the same method again reuses it. Hooks a mod leaves are detached when it is disabled.

### Natives

`natives()` reaches the native layer the harness ships. `loadBuiltin(soName)` loads a native mod from the
harness APK anonymously (no file mapping); its events, emitted through `trace_emit`, arrive at the
`Listener` set with `setListener` once `setEventsEnabled(true)`, on the native thread. `applyPendingHooks()`
retries native hooks whose library was not loaded yet, and `hookSummary()` describes them for a status
screen. The listener is cleared on disable.

## Building a `.wamod`

The built-in mods are built by the `packageWamod` Gradle task: it runs d8 over the mod's classes and
zips `manifest.json` + `classes.dex` (plus any `data/`) into `build/<id>.wamod`. Debug and perf builds
bundle a copy; release builds do not, and the release publishes the `.wamod` files instead. Compile against the
contract with `compileOnly(project(":mod-api"))` — the harness already ships those classes, so they
must not be in your dex.

## Anonymity (required)

WhatsApp wipes the app when it finds strange native libraries in its process, so a mod must stay
invisible:

- No `System.loadLibrary` of your own libraries, and nothing left mapped from a file you shipped.
- Dex mods are loaded with `InMemoryDexClassLoader` (the harness reads `classes.dex` into memory); the
  dex file itself is never mapped.
- Native mods must be loaded the harness's anonymous way (the loader handles `entrySo`); a plain
  `.so` on disk that maps under the app name is what gets the app cleaned.

After each load the loader scans `/proc/self/maps` for the mod's id, folder name and the `.wamod`/
`.wapack` extensions; if any appears, it logs the leak. A mod that needs native code should ship it as
`entrySo` and nothing else.

## Security

On enable the loader records the SHA-256 of `classes.dex`. If the file changes afterwards, the mod is
turned off and asks to be enabled again, so another app with storage access cannot swap code into the
WhatsApp process unnoticed.
