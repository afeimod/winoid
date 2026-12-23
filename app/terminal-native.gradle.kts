

// Applied by app/build.gradle.kts: apply(from = "terminal-native.gradle.kts")
val terminalNativeOutput = layout.buildDirectory.dir("terminal-native")
val terminalNativeBuild = tasks.register<Exec>("buildTerminalNative") {
    group = "build"
    description = "Build Winoid PTY JNI and binary-safe prefix relocation for all ABIs"
    inputs.dir("src/main/cpp/termux")
    inputs.file(rootProject.file("tools/terminal/build_native.py"))
    outputs.dir(terminalNativeOutput)
    commandLine("python3", rootProject.file("tools/terminal/build_native.py").absolutePath,
        "--output", terminalNativeOutput.get().asFile.absolutePath)
}
tasks.matching { it.name == "preBuild" || (it.name.startsWith("merge") && it.name.contains("JniLib")) }
    .configureEach { dependsOn(terminalNativeBuild) }
