plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "app.channelplayer"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.channelplayer"
        minSdk = 26
        targetSdk = 36
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"

        // Built-in Telegram API keys, injected by CI from repository secrets. Never put them in code.
        val apiId = (System.getenv("TG_API_ID") ?: "").trim().toIntOrNull() ?: 0
        val apiHash = (System.getenv("TG_API_HASH") ?: "").trim().filter { it.isLetterOrDigit() }
        buildConfigField("int", "TG_API_ID", apiId.toString())
        buildConfigField("String", "TG_API_HASH", "\"$apiHash\"")
        // Telegram channel where CI posts new versions (chat id like -1001234567890).
        val updateChat = (System.getenv("TG_UPDATE_CHAT") ?: "").trim().toLongOrNull() ?: 0L
        buildConfigField("long", "TG_UPDATE_CHAT", "${updateChat}L")
    }

    signingConfigs {
        // A fixed key kept in the repo so every CI build can be installed over the previous one.
        create("shared") {
            storeFile = rootProject.file("keystore/channelplayer.jks")
            storePassword = "channelplayer"
            keyAlias = "channelplayer"
            keyPassword = "channelplayer"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // Media3 marks parts of its API as "unstable"; this app uses them on purpose.
        disable += "UnsafeOptInUsageError"
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        jniLibs.useLegacyPackaging = false
    }
}

kotlin {
    jvmToolchain(17)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    // Telegram client (TDLib with prebuilt native libraries)
    implementation("dev.g000sha256:tdl-coroutines-android:19.0.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.lifecycle:lifecycle-process:2.9.2")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")

    val composeBom = platform("androidx.compose:compose-bom:2025.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    debugImplementation("androidx.compose.ui:ui-tooling")

    val media3 = "1.8.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3")

    val room = "2.7.2"
    implementation("androidx.room:room-runtime:$room")
    implementation("androidx.room:room-ktx:$room")
    ksp("androidx.room:room-compiler:$room")

    // Writes tags and covers into songs before they are put back into their Telegram posts.
    implementation("net.jthink:jaudiotagger:3.0.1")
}
