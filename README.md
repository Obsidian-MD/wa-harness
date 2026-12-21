# WA Harness

A runtime harness that runs inside WhatsApp and loads **mods** — code and resource packs kept on disk,
toggled without restarting and never compiled into the APK. It is a research and personalization tool:
an on-screen inspector, a visual theme and an event-capture mod ship as worked examples under `mods/`.

## Layout

| Path | What it is |
|------|------------|
| `app/` | the harness Android app (Java) and its native glue |
| `core/` | the native core: standalone ELF loader/linker and the JNI bridge (C) |
| `mod-api/` | the contract mods compile against (`:mod-api`) |
| `mods/` | the built-in mods (`capture`, `inspector`, `theme`) and the native probe |
| `third_party/` | the local Maven repo with LSPlant (see its README for the license notice) |
| `design/icons/` | the icon presets used for the side-by-side copies |
| `docs/` | user and mod-author documentation |
| `scripts/` | the release-manifest generator |

## Building

Needs a JDK 17, the Android SDK with `compileSdk` 35, NDK `29.0.14206865` and CMake `3.22.1`.

```bash
./gradlew :app:assembleDebug
```

The build produces one universal APK carrying all four ABIs
(`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`). Method hooks rely on ShadowHook, which ships only ARM
targets, so they run on `arm64-v8a` and `armeabi-v7a`; on the other ABIs the harness still loads and
traces but reports method hooks as unavailable.

The version comes from git: `versionCode` is the commit count and `versionName` is `0.<count>.0+<hash>`.

## Releases

Pushing a tag `vX.Y.Z` runs `.github/workflows/release.yml`: it builds, signs the APK with a release
key taken from repository secrets, and publishes the APK, the built-in mods' `.wamod` files and a
`manifest.json` (version, commit, date, sha256 of each file) to the GitHub release. The release APK
carries no mods: they are installed from the in-app store. Debug and perf builds bundle them for
local testing.

Signing secrets: `WA_KEYSTORE_BASE64`, `WA_KEYSTORE_PASSWORD`, `WA_KEY_ALIAS`, `WA_KEY_PASSWORD`.

## Mods

See [docs/mods/README.md](docs/mods/README.md) for the mod format, the `ModContext` API and how to build
a `.wamod`.

## License

GPL-3.0-only (see [LICENSE](LICENSE)). LSPlant is bundled under LGPL-3.0 as a separate shared library;
see [third_party/maven/README.md](third_party/maven/README.md).
