@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.androidx.room)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    android {
        namespace = "com.arcoviewer.shared"
        compileSdk {
            version = release(37) {
                minorApiLevel = 2
            }
        }
        minSdk = 29

        withHostTest {}
    }

    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                api(libs.kotlinx.coroutines.core)
                api(libs.kotlinx.serialization.json)
                api(libs.androidx.room.runtime)
                implementation(libs.cmp.runtime)
                implementation(libs.cmp.foundation)
                implementation(libs.cmp.material3)
                implementation(libs.cmp.ui)
                implementation(libs.cmp.material.icons.extended)
                implementation(libs.reorderable)
            }
        }

        val jvmCommonMain = create("jvmCommonMain") {
            dependsOn(commonMain)
            dependencies {
                implementation(libs.okhttp)
            }
        }

        getByName("androidMain") {
            dependsOn(jvmCommonMain)
        }

        getByName("desktopMain") {
            dependsOn(jvmCommonMain)
            // Share Bravura.otf and music_symbols.tflite directly from Android assets (single source of truth).
            resources.srcDir(rootProject.file("app/src/main/assets"))
            dependencies {
                implementation(libs.sqlite.jdbc)
                implementation(libs.pdfbox)
                implementation(libs.jbig2.imageio)
                implementation(libs.jai.imageio.jpeg2000)
                implementation(libs.jna.platform)
                implementation(libs.kotlinx.coroutines.swing)
            }
        }

        val commonTest = getByName("commonTest") {
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotlinx.coroutines.test)
            }
        }

        val jvmCommonTest = create("jvmCommonTest") {
            dependsOn(commonTest)
            dependencies {
                implementation(libs.junit)
            }
        }

        getByName("androidHostTest") {
            dependsOn(jvmCommonTest)
        }

        getByName("desktopTest") {
            dependsOn(jvmCommonTest)
        }
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    add("kspAndroid", libs.androidx.room.compiler)
    add("kspDesktop", libs.androidx.room.compiler)
}
