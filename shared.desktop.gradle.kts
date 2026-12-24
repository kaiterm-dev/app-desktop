import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JvmVendorSpec

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.jetbrains.kotlin.plugin.serialization)
}

// Builds the canonical ssh2-jni.cpp (src/jvmSharedMain/cpp, shared with the Android :native:ssh2
// module's CMake build) for desktop, statically linked against vendored libssh2/OpenSSL (built
// from source, same versions Android vendors) rather than relying on system packages being
// installed. macOS: one dylib per arch under cpp/lib/macos-{arm64,x86_64}/, merged into a universal
// binary via lipo (same approach desktopApp's compileMacWindowControls task uses). Linux: a single
// .so for the build host's own architecture under cpp/lib/linux-{arm64,x86_64}/ -- no lipo
// equivalent exists for ELF, so cross-arch/"fat" Linux binaries aren't supported; run this task on
// (or target) each architecture you need to ship. Windows: x86_64 only, built with MinGW-w64 g++ (from an
// MSYS2 UCRT64 shell, or set MINGW_CXX) against cpp/lib/windows-x86_64/, statically linked. Those vendored libs aren't built by this task --
// see BUILD.md in the shared library to produce them on a matching host.
val compileSsh2Jni = tasks.register("compileSsh2Jni") {
    // Plain local Strings/Files resolved once at configuration time -- doLast below must not
    // capture `layout`/`project`/any top-level script property (config-cache forbids serializing
    // live Gradle script object references), so everything it touches is captured here instead.
    val cppFile = layout.projectDirectory.file("src/jvmSharedMain/cpp/ssh2-jni.cpp").asFile.absolutePath
    val includeDir = layout.projectDirectory.dir("src/jvmSharedMain/cpp/include").asFile.absolutePath
    val libDir = layout.projectDirectory.dir("src/jvmSharedMain/cpp/lib").asFile.absolutePath
    val javaHome: String = System.getProperty("java.home")
    val osName: String = System.getProperty("os.name")
    val hostArch = when (val raw = System.getProperty("os.arch")) {
        "aarch64" -> "arm64"
        "amd64" -> "x86_64"
        else -> raw
    }
    val arm64Dylib = layout.buildDirectory.file("intermediates/ssh2jni/libkaiterm-ssh2-arm64.dylib").get().asFile.absolutePath
    val x86_64Dylib = layout.buildDirectory.file("intermediates/ssh2jni/libkaiterm-ssh2-x86_64.dylib").get().asFile.absolutePath
    val macOutput = layout.buildDirectory.file("generated/resources/macos/libkaiterm-ssh2.dylib").get().asFile.absolutePath
    val linuxOutput = layout.buildDirectory.file("generated/resources/linux/libkaiterm-ssh2.so").get().asFile.absolutePath
    val windowsOutput = layout.buildDirectory.file("generated/resources/windows/libkaiterm-ssh2.dll").get().asFile.absolutePath
    val mingwCxx: String = System.getenv("MINGW_CXX") ?: "g++"
    inputs.file(cppFile)
    inputs.dir(libDir)
    outputs.file(when {
        osName.startsWith("Linux", ignoreCase = true) -> linuxOutput
        osName.startsWith("Windows", ignoreCase = true) -> windowsOutput
        else -> macOutput
    })
    onlyIf {
        osName.startsWith("Mac", ignoreCase = true) || osName.startsWith("Linux", ignoreCase = true) ||
            osName.startsWith("Windows", ignoreCase = true)
    }
    doLast {
        if (osName.startsWith("Windows", ignoreCase = true)) {
            check(hostArch == "x86_64") { "Only Windows x86_64 is supported for ssh2-jni (host arch: $hostArch)." }
            val archLibDir = "$libDir/windows-$hostArch"
            check(File(archLibDir).exists()) {
                "No vendored libssh2/OpenSSL for windows-$hostArch under $archLibDir -- build them from an " +
                    "MSYS2 UCRT64 shell first, as described in the shared library's BUILD.md."
            }
            File(windowsOutput).parentFile.mkdirs()
            val command = listOf(
                mingwCxx, "-shared", "-std=c++17", "-O2",
                "-I$javaHome/include", "-I$javaHome/include/win32", "-I$includeDir",
                cppFile,
                "$archLibDir/libssh2.a", "$archLibDir/libcrypto.a",
                "-lws2_32", "-lcrypt32", "-lbcrypt", "-ladvapi32", "-luser32", "-lgdi32",
                "-static", "-static-libgcc", "-static-libstdc++",
                "-o", windowsOutput
            )
            ProcessBuilder(command).inheritIO().start().waitFor().let { check(it == 0) { "ssh2-jni compile failed (exit $it)" } }
        } else if (osName.startsWith("Linux", ignoreCase = true)) {
            val archLibDir = "$libDir/linux-$hostArch"
            check(File(archLibDir).exists()) {
                "No vendored libssh2/OpenSSL for linux-$hostArch under $archLibDir -- build them on " +
                    "this host first, as described in the shared library's BUILD.md."
            }
            File(linuxOutput).parentFile.mkdirs()
            val command = listOf(
                "g++", "-shared", "-fPIC", "-std=c++17",
                "-I$javaHome/include", "-I$javaHome/include/linux", "-I$includeDir",
                cppFile,
                "$archLibDir/libssh2.a", "$archLibDir/libcrypto.a",
                "-ldl", "-lpthread",
                "-o", linuxOutput
            )
            ProcessBuilder(command).inheritIO().start().waitFor().let { check(it == 0) { "ssh2-jni compile failed (exit $it)" } }
        } else {
            File(macOutput).parentFile.mkdirs()
            File(arm64Dylib).parentFile.mkdirs()
            fun compileArch(arch: String, dylib: String): List<String> {
                val archLibDir = "$libDir/macos-$arch"
                return listOf(
                    "xcrun", "--sdk", "macosx", "clang++", "-dynamiclib", "-std=c++17",
                    "-arch", arch,
                    "-I$javaHome/include", "-I$javaHome/include/darwin", "-I$includeDir",
                    cppFile,
                    "$archLibDir/libssh2.a", "$archLibDir/libcrypto.a",
                    "-o", dylib
                )
            }
            ProcessBuilder(compileArch("arm64", arm64Dylib)).inheritIO().start().waitFor().let {
                check(it == 0) { "arm64 ssh2-jni compile failed (exit $it)" }
            }
            ProcessBuilder(compileArch("x86_64", x86_64Dylib)).inheritIO().start().waitFor().let {
                check(it == 0) { "x86_64 ssh2-jni compile failed (exit $it)" }
            }
            ProcessBuilder("lipo", "-create", arm64Dylib, x86_64Dylib, "-output", macOutput)
                .inheritIO().start().waitFor().let { check(it == 0) { "lipo merge failed (exit $it)" } }
        }
    }
}

kotlin {
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
        vendor.set(JvmVendorSpec.matching("JetBrains"))
    }
    jvm()

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmMain {
            kotlin.srcDir("src/jvmSharedMain/kotlin")
            resources.srcDir(layout.buildDirectory.dir("generated/resources"))
            dependencies { implementation("org.mariadb.jdbc:mariadb-java-client:4.0.0") }
        }
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.core)
            implementation(libs.kotlinx.serialization.json)
        }
    }
}

tasks.named("jvmProcessResources") {
    dependsOn(compileSsh2Jni)
}
