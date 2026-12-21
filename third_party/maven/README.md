# third_party/maven

Local Maven repository used only by the `org.lsposed.lsplant` group (see `settings.gradle.kts`).

## LSPlant `6.5.0-afa9007`

- **Why:** the latest build published to Maven Central (`6.4`, April 2024) fails `lsplant::Init` on
  Android 17 (`FixupStaticTrampolines` is gone from `libart.so`). The current code handles that case.
- **Source:** https://github.com/LSPosed/LSPlant, commit `afa9007` (2026-12-04), with recursive
  submodules (`dex_builder` at `ac7fb22`, `parallel_hashmap` at `0cd57d2`).
- **License:** LGPL-3.0. The library ships in the APK as a separate `.so` (`liblsplant.so`) and can be
  swapped without recompiling the harness.
- **Rebuilding:**
  ```bash
  git clone https://github.com/LSPosed/LSPlant && cd LSPlant
  git checkout afa9007 && git submodule update --init --recursive
  git tag v6.5.0-afa9007
  ./gradlew :lsplant:publishToMavenLocal -Dmaven.repo.local=<repo>/third_party/maven
  ```
  LSPlant's own Gradle `8.14.2` needs a JDK 21 (`JAVA_HOME`), does not run on Java 25, and the build
  downloads NDK `30.0.16248370` on its own.
