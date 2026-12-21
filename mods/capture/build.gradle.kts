import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.library")
}

// A mod compiles against the contract only; its classes are dexed and zipped into a .wamod, never
// linked into the harness. See packageWamod below and docs/mods/README.md.
android {
    namespace = "com.wa.mods.capture"
    compileSdk = 35

    defaultConfig {
        minSdk = 31
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly(project(":mod-api"))
}

// Build <module>/build/<id>.wamod and drop a copy into the assets that debug and perf builds bundle.
// Dexes the library's own classes only (the contract stays in the harness), then zips manifest + dex.
val wamodId = "wa.capture"
val sdkDir: File = run {
    val props = File(rootDir, "local.properties")
    val fromProps = if (props.exists())
        props.readLines().firstOrNull { it.startsWith("sdk.dir=") }?.substringAfter("=")?.trim() else null
    val path = fromProps ?: System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
        ?: error("Android SDK not found (set sdk.dir in local.properties or ANDROID_HOME)")
    File(path)
}

val packageWamod by tasks.registering {
    dependsOn("assembleRelease", ":mod-api:assembleRelease")
    val aar = layout.buildDirectory.file("outputs/aar/capture-release.aar")
    val manifestJson = layout.projectDirectory.file("src/main/wamod/manifest.json")
    val outWamod = layout.buildDirectory.file("$wamodId.wamod")
    val assetCopy = rootProject.layout.projectDirectory.file("app/src/bundled/assets/mods/$wamodId.wamod")
    val modApiAar = project(":mod-api").layout.buildDirectory.file("outputs/aar/mod-api-release.aar")
    val sdk: File = sdkDir
    inputs.file(aar)
    inputs.file(manifestJson)
    val hookPacks = layout.projectDirectory.dir("src/main/hooks")
    inputs.dir(hookPacks)
    outputs.file(outWamod)

    doLast {
        val buildToolsDir: File = File(sdk, "build-tools").listFiles()
            ?.filter { it.isDirectory }?.maxByOrNull { it.name }
            ?: error("No build-tools found in $sdk")
        val d8bin: File = File(buildToolsDir, "d8").let { if (it.exists()) it else File(buildToolsDir, "d8.bat") }
        val androidJar = File(sdk, "platforms/android-35/android.jar")

        val work = temporaryDir
        work.deleteRecursively(); work.mkdirs()
        val modClasses = unzipEntry(aar.get().asFile, "classes.jar", File(work, "mod.jar"))
        val apiClasses = unzipEntry(modApiAar.get().asFile, "classes.jar", File(work, "api.jar"))
        val dexDir = File(work, "dex").apply { mkdirs() }

        val cmd = listOf(
            d8bin.absolutePath,
            "--min-api", "31",
            "--output", dexDir.absolutePath,
            "--lib", androidJar.absolutePath,
            "--classpath", apiClasses.absolutePath,
            modClasses.absolutePath
        )
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val log = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        if (code != 0) error("d8 failed ($code):\n$log")

        val dex = File(dexDir, "classes.dex")
        require(dex.exists()) { "d8 produced no classes.dex" }
        val out = outWamod.get().asFile
        // Built-in hook packs ride inside the .wamod; WaMethodHooks reads them from the installed mod folder.
        val entries = linkedMapOf("manifest.json" to manifestJson.asFile, "classes.dex" to dex)
        hookPacks.asFile.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }
            ?.forEach { entries["hooks/${it.name}"] = it }
        zipFiles(out, entries)
        val asset = assetCopy.asFile
        asset.parentFile.mkdirs()
        out.copyTo(asset, overwrite = true)
        println("packaged $wamodId.wamod (${out.length()} bytes) -> ${asset.relativeTo(rootProject.projectDir)}")
    }
}

fun unzipEntry(zip: File, entryName: String, dest: File): File {
    ZipFile(zip).use { zf ->
        val entry = zf.getEntry(entryName) ?: error("$entryName not in ${zip.name}")
        zf.getInputStream(entry).use { input -> dest.outputStream().use { input.copyTo(it) } }
    }
    return dest
}

fun zipFiles(out: File, files: Map<String, File>) {
    out.parentFile.mkdirs()
    ZipOutputStream(out.outputStream()).use { zos ->
        for ((name, file) in files) {
            zos.putNextEntry(ZipEntry(name))
            file.inputStream().use { it.copyTo(zos) }
            zos.closeEntry()
        }
    }
}
