// SPDX-License-Identifier: GPL-2.0-or-later

import java.net.URI
import java.security.MessageDigest
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

/* The ABIs the core is built for: -Pxcsoar.abis=arm64-v8a,x86_64
   (arm64 covers phones and Apple Silicon emulators) */
val coreAbis = (findProperty("xcsoar.abis") as String? ?: "arm64-v8a").split(",")

android {
    // the code's package, not the app's identity (D8, D23)
    namespace = "org.xcsoar.mobile"
    // Android 17 platforms have minor versions (SDK package android-37.2)
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        // Buteo, an app of its own beside XCSoar (mobile/docs/DECISIONS.md
        // D8, D23); fixed for good once uploaded to a store
        applicationId = "app.corentin.buteo"
        minSdk = 26
        targetSdk = 37
        // a release's come from its tag v<major>.<minor>.<patch>
        // (.github/workflows/mobile-release.yml, D24)
        versionCode = (findProperty("buteoVersionCode") as String?)?.toInt() ?: 1
        versionName = findProperty("buteoVersionName") as String? ?: "dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // only those: a library's own native code (androidx.graphics.path)
        // made the APK and the Play bundle claim 32-bit and x86 phones,
        // where the core is missing and the app cannot start
        ndk { abiFilters += coreAbis }
        /* the vector map's regions (D31): the index of Buteo's map server;
           a test build may name another, e.g. a server on the computer
           through adb reverse, -Pbuteo.mapRegionsUrl=http://127.0.0.1:8765/regions.json */
        val mapRegionsUrl = findProperty("buteo.mapRegionsUrl") as String?
            ?: "https://github.com/CorentinGrard/buteo/releases/download/maps/regions.json"
        buildConfigField("String", "MAP_REGIONS_URL", "\"$mapRegionsUrl\"")
        /* the terrain tiles (D44), listed in an index beside the regions' */
        val terrainTilesUrl = findProperty("buteo.terrainTilesUrl") as String?
            ?: "https://github.com/CorentinGrard/buteo/releases/download/maps/terrain-tiles.json"
        buildConfigField("String", "TERRAIN_TILES_URL", "\"$terrainTilesUrl\"")
    }

    // the overview's tiles are read where they are in the APK
    androidResources { noCompress += "pmtiles" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // a text without a translation shows in English (D28)
        disable += "MissingTranslation"
    }

    /* The release key (D24): its path and passwords come from
       ~/.gradle/gradle.properties, or from the release workflow's
       secrets.  Without them, release builds are signed with the debug
       key, to install and measure on a phone (never for a store). */
    signingConfigs {
        findProperty("buteoKeystore")?.let { keystore ->
            create("release") {
                storeFile = file(keystore as String)
                storePassword = findProperty("buteoKeystorePassword") as String
                keyAlias = findProperty("buteoKeyAlias") as String
                keyPassword = findProperty("buteoKeyPassword") as String
            }
        }
    }

    buildTypes {
        release {
            // R8 would need keep rules for the classes JNI uses
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
        }
        /* L5 end-to-end tests: the release core (optimised as it flies)
           in an app of its own, so installing and uninstalling it never
           touches the pilot's app and its data (flights, maps, profile) */
        create("l5") {
            initWith(getByName("release"))
            applicationIdSuffix = ".l5"
            matchingFallbacks += "release"
        }
    }
    testBuildType = "l5"

    testOptions {
        // Robolectric needs the resources (fonts) for screenshot tests
        unitTests.isIncludeAndroidResources = true
        // Robolectric reaches into FileDescriptor on JDK 17+
        unitTests.all {
            it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
                       "--add-opens=java.base/java.io=ALL-UNNAMED")
        }
    }

    // the core's recorded data (e.g. analysis.json) for screenshot tests
    sourceSets["test"].resources.srcDir("../core/src/test/resources")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.maplibre.android)
    implementation(libs.okhttp)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    // Compose's test library brings Espresso 3.5, which fails on Android 17
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
}

/* L4 screenshot tests: reference images live next to the tests (verify
   with :app:verifyRoborazziDebug, update with :app:recordRoborazziDebug) */
roborazzi {
    outputDir.set(layout.projectDirectory.dir("src/test/screenshots"))
}

/* ---- inputs from the XCSoar tree (built, not copied into git) ---- */

val xcsoarRoot = rootProject.layout.projectDirectory.dir("..")

/** Copies files into a generated source/asset directory. */
abstract class CopyIntoGenerated : DefaultTask() {
    @get:InputFiles
    abstract val sources: ConfigurableFileCollection

    /** Sub-directory inside [outputDir], e.g. a Java package path. */
    @get:Input
    abstract val subDirectory: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile
        out.deleteRecursively()
        val target = out.resolve(subDirectory.get()).apply { mkdirs() }
        sources.forEach { it.copyTo(target.resolve(it.name)) }
    }
}

/**
 * Upstream Java classes whose JNI counterparts are in libxcsoar_core.so;
 * reused unchanged in package org.xcsoar (mobile/docs/DECISIONS.md D13).
 */
val upstreamJava = tasks.register<CopyIntoGenerated>("upstreamJava") {
    sources.from(listOf(
        "InternalGPS", "NonGPSSensors", "NativeSensorListener",
        "SensorListener", "AndroidSensor", "PermissionManager", "SafeDestruct",
        // the map's text and textures
        "TextUtil", "BitmapUtil",
        // system CA certificates for curl (WeGlide)
        "CertificateUtil",
        // the phone's battery for the Battery InfoBox
        "BatteryReceiver",
    ).map { xcsoarRoot.file("android/src/$it.java") })
    subDirectory.set("org/xcsoar")
}

/**
 * A map file of the app's (mobile/docs/DECISIONS.md D43, D49), too big
 * for git: downloaded once into Gradle's caches, checked by its SHA-256.
 */
abstract class MapAsset : DefaultTask() {
    /** The file's name in the app. */
    @get:Input
    abstract val assetName: Property<String>

    @get:Input
    abstract val url: Property<String>

    @get:Input
    abstract val sha256: Property<String>

    @get:Internal
    abstract val cacheDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @TaskAction
    fun fetch() {
        val cache = cacheDir.get().asFile.apply { mkdirs() }
        val kept = cache.resolve(url.get().substringAfterLast('/'))
        if (!kept.exists() || hash(kept) != sha256.get()) {
            val part = cache.resolve(kept.name + ".part")
            val connection = URI(url.get()).toURL().openConnection()
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            connection.getInputStream().use { input ->
                part.outputStream().use { input.copyTo(it) }
            }
            val found = hash(part)
            if (found != sha256.get()) {
                part.delete()
                throw GradleException("${url.get()}: SHA-256 $found, not ${sha256.get()}")
            }
            kept.delete()
            check(part.renameTo(kept)) { "$part: cannot rename" }
        }
        kept.copyTo(outputDir.get().asFile.resolve(assetName.get()), overwrite = true)
    }
}

/* made by "map_regions.py overview"; a new one gets a new name */
val worldOverview = tasks.register<MapAsset>("worldOverview") {
    assetName.set("overview.pmtiles")
    url.set("https://github.com/CorentinGrard/buteo/releases/download/maps/overview-20261202.pmtiles")
    sha256.set("ea0dd06602de91829289081a1ecc922bfcee9c21dd0a4190ad507f14ddb64bdf")
    cacheDir.set(gradle.gradleUserHomeDir.resolve("caches/buteo"))
}

/* made by tools/runways.py; a new one gets a new name */
val worldRunways = tasks.register<MapAsset>("worldRunways") {
    assetName.set("runways.pmtiles")
    url.set("https://github.com/CorentinGrard/buteo/releases/download/maps/runways-20261203.pmtiles")
    sha256.set("372a187168519084dae2e4c0e91f59f034a5e1b89159ce13e8abc4dafe95a6a5")
    cacheDir.set(gradle.gradleUserHomeDir.resolve("caches/buteo"))
}

/** A recorded flight for the end-to-end tests to replay (the l5 app only). */
val demoFlight = tasks.register<CopyIntoGenerated>("demoFlight") {
    sources.from(xcsoarRoot.file("test/data/01lz1hq1.igc"))
    subDirectory.set("")
}

/**
 * Builds libxcsoar_core.so with XCSoar's Makefile (mobile/docs/DECISIONS.md
 * D7) for each ABI and puts it where Gradle packages native libraries.
 * make decides what is out of date, so this task always runs.
 */
abstract class NativeCoreLibrary : DefaultTask() {
    @get:Input
    abstract val abis: ListProperty<String>

    /** XCSoar's DEBUG=y (assertions, -Og) or DEBUG=n (-Os, NDEBUG). */
    @get:Input
    abstract val debug: Property<Boolean>

    @get:Internal
    abstract val repoRoot: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun build() {
        val root = repoRoot.get().asFile
        val targets = mapOf("arm64-v8a" to "ANDROIDAARCH64", "x86_64" to "ANDROIDX64")
        val (flag, dir) = if (debug.get()) "y" to "dbg" else "n" to "opt"
        // only the ABIs asked for: no stale core of an earlier build
        outputDir.get().asFile.deleteRecursively()
        for (abi in abis.get()) {
            val target = targets[abi] ?: error("unsupported ABI $abi")
            exec.exec {
                workingDir = root
                commandLine("bash", "-c",
                    "source mobile/tools/env.sh >/dev/null && " +
                        "xmake TARGET=$target DEBUG=$flag core")
            }
            val lib = root.resolve("output/ANDROID/$abi/$dir/bin/libxcsoar_core.so")
            lib.copyTo(outputDir.get().asFile.resolve("$abi/libxcsoar_core.so"), overwrite = true)
        }
    }
}

/**
 * XCSoar's map icons as Android drawables, generated by its Makefile
 * ("core-drawables"); the core loads them by name (org.xcsoar.CoreGraphics).
 */
abstract class CoreDrawables : DefaultTask() {
    @get:Internal
    abstract val repoRoot: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun build() {
        val root = repoRoot.get().asFile
        exec.exec {
            workingDir = root
            commandLine("bash", "-c",
                "source mobile/tools/env.sh >/dev/null && xmake TARGET=ANDROIDAARCH64 core-drawables")
        }
        val out = outputDir.get().asFile.resolve("drawable")
        out.deleteRecursively()
        out.mkdirs()
        // only the icons: the launcher icons belong to upstream's app
        root.resolve("output/ANDROID/noarch/res/drawable").listFiles { f ->
            f.extension == "png" && f.name != "icon.png" && f.name != "notification_icon.png"
        }?.forEach { it.copyTo(out.resolve(it.name)) }
    }
}

val coreDrawables = tasks.register<CoreDrawables>("coreDrawables") {
    repoRoot.set(xcsoarRoot)
    outputs.upToDateWhen { false }
    // one make at a time in the tree: two write the same generated
    // files (title PNGs, gesture icons) at once, and one copied a
    // half-written PNG (CI, 2026-11-19)
    mustRunAfter("nativeCoreDebug", "nativeCoreRelease")
}

/**
 * The translations (mobile/docs/DECISIONS.md D28): values-<lang>/strings.xml
 * from XCSoar's catalogues (po/) and Buteo's own (mobile/po/).
 */
abstract class TranslatedStrings : DefaultTask() {
    @get:InputFile
    abstract val script: RegularFileProperty

    @get:InputFile
    abstract val english: RegularFileProperty

    @get:InputFiles
    abstract val catalogues: ConfigurableFileCollection

    @get:Internal
    abstract val repoRoot: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun generate() {
        val root = repoRoot.get().asFile
        val out = outputDir.get().asFile
        out.deleteRecursively()
        exec.exec {
            commandLine("python3", script.get().asFile, "res", english.get().asFile, out,
                        "--po-dir", root.resolve("po"),
                        "--app-po-dir", root.resolve("mobile/po"))
        }
    }
}

val translatedStrings = tasks.register<TranslatedStrings>("translatedStrings") {
    script.set(xcsoarRoot.file("mobile/tools/po2strings.py"))
    english.set(layout.projectDirectory.file("src/main/res/values/strings.xml"))
    catalogues.from(xcsoarRoot.dir("po").asFileTree.matching { include("*.po") },
                    xcsoarRoot.dir("mobile/po").asFileTree.matching { include("*.po") })
    repoRoot.set(xcsoarRoot)
}

/** The core for a build type: debug builds keep XCSoar's assertions. */
fun nativeCore(debugBuild: Boolean) =
    tasks.register<NativeCoreLibrary>(if (debugBuild) "nativeCoreDebug" else "nativeCoreRelease") {
        abis.set(coreAbis)
        debug.set(debugBuild)
        repoRoot.set(xcsoarRoot)
        outputs.upToDateWhen { false }
    }

val nativeCoreDebug = nativeCore(true)
val nativeCoreRelease = nativeCore(false)

androidComponents {
    onVariants { variant ->
        variant.sources.java?.addGeneratedSourceDirectory(upstreamJava, CopyIntoGenerated::outputDir)
        if (variant.buildType == "l5")
            variant.sources.assets?.addGeneratedSourceDirectory(demoFlight,
                                                                CopyIntoGenerated::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(worldOverview, MapAsset::outputDir)
        variant.sources.assets?.addGeneratedSourceDirectory(worldRunways, MapAsset::outputDir)
        val core = if (variant.buildType == "debug") nativeCoreDebug else nativeCoreRelease
        variant.sources.jniLibs?.addGeneratedSourceDirectory(core, NativeCoreLibrary::outputDir)
        variant.sources.res?.addGeneratedSourceDirectory(coreDrawables, CoreDrawables::outputDir)
        variant.sources.res?.addGeneratedSourceDirectory(translatedStrings,
                                                         TranslatedStrings::outputDir)
    }
}
