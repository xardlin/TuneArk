import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    kotlin("plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("net.java.dev.jna:jna:5.15.0")
    implementation("com.github.Adonai:jaudiotagger:2.3.15")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}

compose.desktop {
    application {
        mainClass = "com.savewave.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "TuneArk"
            // jpackage requires MAJOR > 0 for MSI/DMG installers (corresponds to app v0.9.0)
            packageVersion = "1.0.9"
            description = "TuneArk — Offline Music Player, Library Restorer & LAN Sync"
            vendor = "TuneArk"

            modules(
                "java.instrument",
                "java.logging",
                "java.management",
                "java.naming",
                "java.sql",
                "jdk.crypto.ec",
                "jdk.unsupported"
            )

            windows {
                menuGroup = "TuneArk"
                upgradeUuid = "8d3e4f1a-6a12-49d0-94c3-5f20b7c21090"
            }
            macOS {
                bundleID = "com.savewave.desktop"
            }
            linux {
                packageName = "tuneark"
            }
        }
    }
}
