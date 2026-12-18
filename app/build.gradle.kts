import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

fun quoteBuildConfig(v: String): String =
    "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.savewave.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.savewave.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 24
        versionName = "1.7.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "VPN_SUBSCRIPTION_URL", quoteBuildConfig(localProps.getProperty("vpn.subscriptionUrl", "")))
        buildConfigField("String", "VPN_FALLBACK_URL", quoteBuildConfig(localProps.getProperty("vpn.fallbackUrl", "")))
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    androidResources {
        ignoreAssetsPattern = "!*.dat:!.svn:!.git:!.ds_store:!*.scc:.*:!CVS:!thumbs.db:!picasa.ini:!*~"
    }

    buildTypes {
        val releaseStorePath = System.getenv("KEYSTORE_FILE") ?: keystoreProps.getProperty("storeFile", "")
        if (releaseStorePath.isNotBlank()) {
            val releaseStoreFile = rootProject.file(releaseStorePath)
            if (!releaseStoreFile.isFile) {
                throw org.gradle.api.GradleException("Configured release keystore not found: ${releaseStoreFile.absolutePath}")
            }
            val storePass = System.getenv("KEYSTORE_PASSWORD") ?: keystoreProps.getProperty("storePassword", "")
            val alias = System.getenv("KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias", "")
            val keyPass = System.getenv("KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword", "")
            if (storePass.isBlank() || alias.isBlank() || keyPass.isBlank()) {
                throw org.gradle.api.GradleException("Release keystore credentials (password/alias) must not be blank when storeFile is configured")
            }
            signingConfigs {
                create("release") {
                    storeFile = releaseStoreFile
                    storePassword = storePass
                    keyAlias = alias
                    keyPassword = keyPass
                }
            }
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(files("libs/libv2ray.aar"))
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.4")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation(platform("androidx.compose:compose-bom:2024.11.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    implementation("androidx.media3:media3-common:1.4.1")
    implementation("androidx.concurrent:concurrent-futures-ktx:1.2.0")

    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.1")
    implementation("com.github.Adonai:jaudiotagger:2.3.15")
    implementation("com.github.hitenpatel:songprint:0.1.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
