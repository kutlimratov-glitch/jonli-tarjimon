import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "uz.jonibek.tarjimon"
    compileSdk = 35

    defaultConfig {
        applicationId = "uz.jonibek.tarjimon"
        minSdk = 29          // Android 10: boshqa ilovalar ovozini ushlash shu versiyadan boshlanadi
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    androidResources {
        noCompress += listOf("onnx")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // sherpa-onnx va onnxruntime ikkalasida ham shu kutubxona bor
            pickFirsts += "**/libonnxruntime.so"
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // Nutqni aniqlash va ovoz faolligini aniqlash (Whisper + Silero VAD)
    implementation(files("libs/sherpa-onnx.aar"))
    // Tarjima (NLLB) va o'zbekcha ovoz (MMS) modellarini ishga tushirish
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.27.0")
}
