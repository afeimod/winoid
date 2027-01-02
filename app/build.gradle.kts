plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val bundlePvz = providers.gradleProperty("bundlePvz").orNull == "true"
val syncApeShop by tasks.registering(Sync::class) {
    from(rootProject.file("apeshop")) {
        include("bundled.json", "widgets/winoid.clock.ape", "tools/winoid.html.ape")
        if (bundlePvz) include("games/植物大战僵尸.ape", "games/植物大战僵尸.ape.*")
        rename("bundled.json", "index.json")
    }
    from(rootProject.file("apeshop/index.json")) { rename { "release.json" } }
    into(layout.buildDirectory.dir("ape-assets/www/apeshop"))
    if (bundlePvz) doLast {
        val folder = destinationDir.resolve("games")
        val entry = (groovy.json.JsonSlurper().parse(destinationDir.resolve("release.json")) as Map<*, *>)["apps"] as List<*>
        val game = entry.filterIsInstance<Map<*, *>>().single { it["id"] == "winoid.pvz" }
        val parts = game["parts"] as List<*>
        val bytes = (0..parts.size).sumOf { i ->
            val part = folder.resolve("植物大战僵尸.ape" + if (i == 0) "" else ".$i")
            check(part.isFile) { "Missing offline game part $part" }
            part.length()
        }
        check(bytes == (game["size"] as Number).toLong()) { "Incomplete offline game" }
    }
}
tasks.named("preBuild").configure { dependsOn(syncApeShop) }

val packWineGlobal by tasks.registering(Exec::class) {
    inputs.dir(rootProject.file("opt"))
    inputs.files(rootProject.fileTree("tools/wine-global") { include("*.py", "*.sh") })
    inputs.files(rootProject.fileTree("tools/wine-arm64ec") { include("*.sh", "dxvk.reg") })
    outputs.dir(layout.buildDirectory.dir("wine-assets/wine-global"))
    commandLine("python3", rootProject.file("tools/wine-global/pack.py"),
        layout.buildDirectory.dir("wine-assets/wine-global").get().asFile)
}
tasks.named("preBuild").configure { dependsOn(packWineGlobal) }

android {
    namespace = "com.winoid.desktop"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.winoid"
        minSdk = 26
        // Termux executes packages from the private prefix; Android's W^X policy
        // denies this for targetSdk >= 29. Match the supplied Linbox runtime.
        targetSdk = 28
        versionCode = 78
        buildConfigField("boolean", "BUNDLE_PVZ", bundlePvz.toString())
        versionName = "0.7.41"
        testInstrumentationRunner = "com.winoid.desktop.CameraPreviewInstrumentation"
        resConfigs("zh", "en")
    }

    packaging {
        jniLibs.useLegacyPackaging = true
    }

    androidResources {
        noCompress += listOf("zip", "gz", "tgz", "txz", "tar", "zst", "tzst", "xz")
    }

    sourceSets {
        getByName("main") {
            assets.srcDir(layout.buildDirectory.dir("ape-assets"))
            assets.srcDir(layout.buildDirectory.dir("wine-assets"))
            jniLibs.srcDir(layout.buildDirectory.dir("terminal-native"))
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        release {
            // No private signing material in the repository: release APK is unsigned.
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        disable += "ExpiredTargetSdkVersion"
    }
}

dependencies {
    implementation(project(":termux-x11"))
    implementation("androidx.preference:preference:1.1.1")
    // Android must package the AAR's bionic JNI libraries; the desktop JAR
    // only supplies glibc binaries and cannot initialize on Android.
    implementation("com.github.luben:zstd-jni:1.5.6-3@aar")
    val composeBom = platform("androidx.compose:compose-bom:2025.11.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.media:media:1.7.0")
    // Android ADB TLS/SPAKE2 pairing (Apache-2.0 option); custom TLS exporter provider.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    // Pure Java archive codecs; RAR is intentionally extraction-only.
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
    implementation("com.github.junrar:junrar:7.5.5")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.2")
    implementation("androidx.activity:activity-compose:1.9.0")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")

    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.room:room-ktx:2.7.2")
    ksp("androidx.room:room-compiler:2.7.2")

    testImplementation("junit:junit:4.13.2")
    // JVM unit tests need the desktop native library instead of Android JNI.
    testImplementation("com.github.luben:zstd-jni:1.5.6-3")
    // Exercise the actual gamepad JSON persistence on the JVM, outside Android's stubs.
    testImplementation("org.json:json:20240303")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

val terminalNativeOutput = layout.buildDirectory.dir("terminal-native")
val linuxNativeOutput = layout.buildDirectory.dir("linux-native")
android.sourceSets.getByName("main").jniLibs.srcDir(linuxNativeOutput)
val linuxNativeBuild = tasks.register<Exec>("buildLinuxNative") {
    inputs.dir(rootProject.file("third_party/linux-arm64"))
    inputs.file(rootProject.file("tools/runtime/build-linux-native.py"))
    outputs.dir(linuxNativeOutput)
    commandLine("python3", rootProject.file("tools/runtime/build-linux-native.py").absolutePath,
        "--output", linuxNativeOutput.get().asFile.absolutePath)
}
tasks.matching { it.name == "preBuild" || (it.name.startsWith("merge") && it.name.contains("JniLib")) }
    .configureEach { dependsOn(linuxNativeBuild) }
val minecraftGpuOutput = layout.buildDirectory.dir("minecraft-native")
val wrapperAssets = layout.buildDirectory.dir("wrapper-assets")
android.sourceSets.getByName("main").assets.srcDir(wrapperAssets)
val wrapperSupportBuild = tasks.register<Exec>("buildWrapperSupport") {
    inputs.dir(rootProject.file("third_party/wrapper-deps"))
    inputs.file(rootProject.file("tools/minecraft/build_wrapper_support.py"))
    outputs.dir(wrapperAssets)
    commandLine("python3", rootProject.file("tools/minecraft/build_wrapper_support.py").absolutePath,
        "--output", wrapperAssets.get().asFile.resolve("gpu-wrapper").absolutePath)
}
tasks.named("preBuild").configure { dependsOn(wrapperSupportBuild) }
val mesaVirglAssets = layout.buildDirectory.dir("mesa-virgl-assets")
android.sourceSets.getByName("main").assets.srcDir(mesaVirglAssets)
val mesaVirglBuild = tasks.register<Exec>("buildMesaVirgl") {
    inputs.dir(rootProject.file("third_party/minecraft-gpu"))
    inputs.files("src/main/cpp/minecraft/egl-context.c", "src/main/cpp/minecraft/egl-context.h")
    inputs.file(rootProject.file("tools/minecraft/build_mesa_virgl.py"))
    inputs.property("androidNdkHome", providers.environmentVariable("ANDROID_NDK_HOME").orElse(""))
    outputs.dir(mesaVirglAssets)
    commandLine("python3", rootProject.file("tools/minecraft/build_mesa_virgl.py").absolutePath,
        "--output", mesaVirglAssets.get().asFile.resolve("linux-mesa-virgl").absolutePath)
}
tasks.matching { it.name == "preBuild" || (it.name.startsWith("merge") && it.name.endsWith("Assets")) }
    .configureEach { dependsOn(mesaVirglBuild) }
android.sourceSets.getByName("main").jniLibs.srcDir(minecraftGpuOutput)
val minecraftGpuBuild = tasks.register<Exec>("buildMinecraftGpu") {
    group = "build"
    description = "Build the pinned ARM64 Bionic Zink/GLES server for Minecraft"
    inputs.dir("src/main/cpp/minecraft")
    inputs.dir(rootProject.file("third_party/minecraft-gpu"))
    inputs.file(rootProject.file("tools/minecraft/build_gpu.py"))
    inputs.file(rootProject.file("tools/minecraft/build_zink.py"))
    inputs.file(rootProject.file("tools/minecraft/build_adrenotools.py"))
    inputs.property("androidNdkHome", providers.environmentVariable("ANDROID_NDK_HOME").orElse(""))
    outputs.dir(minecraftGpuOutput)
    commandLine("python3", rootProject.file("tools/minecraft/build_gpu.py").absolutePath,
        "--output", minecraftGpuOutput.get().asFile.absolutePath)
}
tasks.matching { it.name == "preBuild" || (it.name.startsWith("merge") && it.name.contains("JniLib")) }
    .configureEach { dependsOn(minecraftGpuBuild) }
val terminalNativeBuild = tasks.register<Exec>("buildTerminalNative") {
    group = "build"
    description = "Build Winoid PTY JNI and binary-safe prefix relocation for all ABIs"
    inputs.dir("src/main/cpp/termux")
    inputs.dir("src/main/cpp/gles")
    inputs.file(rootProject.file("tools/terminal/build_native.py"))
    inputs.property("androidNdkHome", providers.environmentVariable("ANDROID_NDK_HOME").orElse(""))
    outputs.dir(terminalNativeOutput)
    commandLine("python3", rootProject.file("tools/terminal/build_native.py").absolutePath,
        "--output", terminalNativeOutput.get().asFile.absolutePath)
}
tasks.matching { it.name == "preBuild" || (it.name.startsWith("merge") && it.name.contains("JniLib")) }
    .configureEach { dependsOn(terminalNativeBuild) }
