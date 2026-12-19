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
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("net.java.dev.jna:jna:5.15.0")
    implementation("com.github.Adonai:jaudiotagger:2.3.15")
    implementation("com.github.hypfvieh:dbus-java-core:5.1.1")
    implementation("com.github.hypfvieh:dbus-java-transport-native-unixsocket:5.1.1")
    implementation("org.slf4j:slf4j-nop:2.0.16")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}

compose.desktop {
    application {
        mainClass = "com.savewave.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            appResourcesRootDir.set(project.layout.projectDirectory.dir("appResources"))
            packageName = "TuneArk"
            packageVersion = "1.7.1"
            description = "TuneArk — Offline Music Player, Library Restorer & LAN Sync"
            vendor = "TuneArk"

            modules(
                "java.desktop",
                "java.instrument",
                "java.logging",
                "java.management",
                "java.naming",
                "java.sql",
                "java.xml",
                "jdk.crypto.ec",
                "jdk.net",
                "jdk.unsupported"
            )

            windows {
                menuGroup = "TuneArk"
                shortcut = true
                upgradeUuid = "8d3e4f1a-6a12-49d0-94c3-5f20b7c21090"
                iconFile.set(project.file("src/main/resources/icons/tuneark.ico"))
            }
            macOS {
                bundleID = "com.savewave.desktop"
                iconFile.set(project.file("src/main/resources/icons/tuneark.icns"))
                infoPlist {
                    extraKeysRawXml = """
                        <key>NSLocalNetworkUsageDescription</key>
                        <string>TuneArk использует локальную сеть для поиска Яндекс Станций, колонок Google Cast/DLNA и синхронизации библиотеки.</string>
                        <key>NSBonjourServices</key>
                        <array>
                            <string>_yandexio._tcp</string>
                            <string>_googlecast._tcp</string>
                        </array>
                    """.trimIndent()
                }
            }
            linux {
                packageName = "tuneark"
                iconFile.set(project.file("src/main/resources/icons/tuneark.png"))
            }
        }
    }
}
