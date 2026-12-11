import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    jvmToolchain(17)
}

val desktopArch: String = (findProperty("desktopArch") as String?)?.lowercase() ?: "current"
val hostOsName: String = System.getProperty("os.name").orEmpty().lowercase()
val hostOsArch: String = System.getProperty("os.arch").orEmpty().lowercase()
val hostNormalizedArch: String = when {
    hostOsArch.contains("aarch64") || hostOsArch.contains("arm64") -> "arm64"
    hostOsArch.contains("64") -> "x64"
    else -> hostOsArch
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.cmp.material3)

    when (desktopArch) {
        "arm64", "windows-arm64", "windows_arm64" -> implementation(libs.cmp.desktop.windows.arm64)
        "x64", "x86_64", "windows-x64", "windows_x64" -> implementation(libs.cmp.desktop.windows.x64)
        "current" -> {
            if (hostOsName.contains("win")) {
                if (hostNormalizedArch == "arm64") {
                    implementation(libs.cmp.desktop.windows.arm64)
                } else {
                    implementation(libs.cmp.desktop.windows.x64)
                }
            } else {
                @Suppress("DEPRECATION")
                implementation(compose.desktop.currentOs)
            }
        }
        else -> error("Unsupported desktopArch='$desktopArch'. Use 'current', 'arm64', or 'x64'.")
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Guard runtime/packaging tasks against bundling a mismatched JDK arch with Skiko DLLs.
val requestedCanonicalArch: String? = when (desktopArch) {
    "arm64", "windows-arm64", "windows_arm64" -> "arm64"
    "x64", "x86_64", "windows-x64", "windows_x64" -> "x64"
    else -> null
}
if (requestedCanonicalArch != null && hostOsName.contains("win") && requestedCanonicalArch != hostNormalizedArch) {
    tasks.matching {
        it.name == "run" ||
            it.name.startsWith("createDistributable") ||
            it.name.startsWith("createReleaseDistributable") ||
            it.name.startsWith("package")
    }.configureEach {
        doFirst {
            error(
                "Architecture mismatch: -PdesktopArch=$desktopArch requires a $requestedCanonicalArch JDK, " +
                    "but Gradle is running on $hostOsArch ($hostNormalizedArch). " +
                    "Use a $requestedCanonicalArch JDK for packaging/running, or run compileKotlin for cross-checks.",
            )
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.arcoviewer.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "ArcoViewer"
            packageVersion = "0.5.1"
            description = "ArcoViewer - Visor y anotador de partituras PDF"
            vendor = "ArcoViewer"

            modules(
                "java.sql",
                "java.desktop",
                "java.naming",
                "java.logging",
                "jdk.charsets",
                "jdk.httpserver",
                "jdk.crypto.ec",
                "jdk.unsupported",
            )

            windows {
                menu = true
                shortcut = true
                perUserInstall = true
                dirChooser = true
                menuGroup = "ArcoViewer"
                upgradeUuid = "9f7d4e21-5b3c-4d8a-9c61-2e8a4f7b1d30"
                iconFile.set(project.file("src/main/resources/icon.ico"))
            }

            linux {
                iconFile.set(project.file("src/main/resources/icon.png"))
            }
        }
    }
}
