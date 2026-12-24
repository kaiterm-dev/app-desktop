import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JvmVendorSpec
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.jetbrains.compose)
}

val appVersionName: String = providers.gradleProperty("appVersion").getOrElse("6.0.0") // -PappVersion overrides

val generateVersionResource = tasks.register("generateVersionResource") {
    val output = layout.buildDirectory.file("generated/resources/kaiterm-version.txt")
    inputs.property("version", appVersionName)
    outputs.file(output)
    val version = appVersionName
    doLast { output.get().asFile.apply { parentFile.mkdirs(); writeText(version) } }
}

val appVersionType = providers.gradleProperty("appVersionType").orElse("dev")

val generatePackageFormatResource = tasks.register("generatePackageFormatResource") {
    val output = layout.buildDirectory.file("generated/resources/kaiterm-package-format.txt")
    val format = appVersionType
    inputs.property("format", format)
    outputs.file(output)
    doLast { output.get().asFile.apply { parentFile.mkdirs(); writeText(format.get()) } }
}

val compileMacWindowControls = tasks.register<Exec>("compileMacWindowControls") {
    val output = layout.buildDirectory.file("generated/resources/macos/libkaiterm-window-controls.dylib")
    inputs.file("src/main/native/macos/window_controls.m")
    outputs.file(output)
    onlyIf { System.getProperty("os.name").startsWith("Mac", ignoreCase = true) }
    doFirst {
        output.get().asFile.parentFile.mkdirs()
        val javaHome = System.getProperty("java.home")
        commandLine(
            "xcrun", "--sdk", "macosx", "clang", "-dynamiclib", "-fobjc-arc",
            "-arch", "arm64", "-arch", "x86_64",
            "-I$javaHome/include", "-I$javaHome/include/darwin",
            "src/main/native/macos/window_controls.m", "-framework", "AppKit", "-framework", "Security", "-o", output.get().asFile
        )
    }
}

kotlin {
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
        vendor.set(JvmVendorSpec.matching("JetBrains"))
    }

    sourceSets.main {
        resources.srcDir("../res")
        resources.srcDir(layout.buildDirectory.dir("generated/resources"))
    }
}

tasks.named<ProcessResources>("processResources") {
    dependsOn(compileMacWindowControls, generateVersionResource, generatePackageFormatResource)
    // The GPL and the licenses of the bundled components must travel with every package.
    from(listOf("../LICENSE", "../LICENSE-EXCEPTION.md", "../THIRD-PARTY-NOTICES.md")) { into("legal") }
    from("../licenses") { into("legal/licenses") }
}

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.material3:material3:1.13.0")
    implementation("org.jetbrains.compose.components:components-splitpane:${libs.versions.compose.get()}")
    // Skiko ships one native jar per arch; the universal macOS dmg needs both on the classpath.
    if (System.getProperty("os.name").startsWith("Mac")) {
        // Version is constrained by compose.desktop.currentOs / skiko-awt.
        runtimeOnly("org.jetbrains.skiko:skiko-awt-runtime-macos-arm64")
        runtimeOnly("org.jetbrains.skiko:skiko-awt-runtime-macos-x64")
    }
    implementation(libs.kotlinx.serialization.json)
    implementation("org.jetbrains.nativecerts:jvm-native-trusted-roots:2.0.8")
    implementation("org.jetbrains.jediterm:jediterm-ui:3.76")
    implementation("org.jetbrains.jediterm:jediterm-core:3.76")
    implementation("org.jetbrains.pty4j:pty4j:0.14.0")
    implementation("com.formdev:flatlaf:3.8")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.20")
    testImplementation(kotlin("test"))
}

compose.desktop {
    application {
        mainClass = "KaiTerm"
        jvmArgs += listOf("--enable-native-access=ALL-UNNAMED")
        buildTypes.release.proguard.isEnabled.set(false)

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Exe, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "KaiTerm"
            packageVersion = appVersionName
            description = "KaiTerm desktop terminal client"
            vendor = "KaiTerm"
            modules("java.instrument", "java.management", "java.naming", "java.net.http", "java.security.jgss", "java.sql", "jdk.net", "jdk.unsupported")
            // jdeps cannot see providers looked up by name: the Windows-ROOT certificate store lives in jdk.crypto.mscapi,
            // which only exists in Windows JDKs (jpackage builds on the target OS).
            if (System.getProperty("os.name").startsWith("Windows")) modules("jdk.crypto.mscapi")

            linux {
                iconFile.set(project.file("../res/icons/512x512.png"))
            }

            macOS {
                iconFile.set(project.file("../icons/KaiTerm.icns"))
            }

            windows {
                iconFile.set(project.file("../icons/KaiTerm.ico"))
                menu = true
                menuGroup = "KaiTerm"
                shortcut = true
                // Without this, jpackage's installer has no wizard: it flashes a progress bar and installs silently.
                dirChooser = true
            }
        }
    }
}

afterEvaluate {
    tasks.named<JavaExec>("run") {
        if (System.getProperty("os.name").startsWith("Mac")) {
            jvmArgs("-Xdock:icon=${project.file("../res/icons/1024x1024.png").absolutePath}")
        }
    }
}
