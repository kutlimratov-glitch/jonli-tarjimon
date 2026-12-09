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
        // GitHub Actions'da yig'ish raqami (build-N) versiya bo'ladi — ilova yangilanishni shu orqali taniydi
        val buildNo = (project.findProperty("buildNumber") as String?)?.toIntOrNull() ?: 1
        versionCode = buildNo
        versionName = "0.$buildNo"
        ndk { abiFilters += "arm64-v8a" }
    }

    // Doimiy imzo: yangi versiyalar eskisining ustiga o'rnatiladi, yuklangan modellar saqlanib qoladi
    signingConfigs {
        create("tarjimon") {
            storeFile = file("tarjimon.jks")
            storePassword = "tarjimon123"
            keyAlias = "tarjimon"
            keyPassword = "tarjimon123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("tarjimon")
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
    // Tarjima (NLLB) va o'zbekcha ovoz (MMS) modellarini ishga tushirish.
    // Versiya sherpa-onnx ichidagi onnxruntime (1.17.1) bilan bir xil bo'lishi SHART,
    // aks holda "cannot locate symbol OrtGetApiBase" xatosi chiqadi.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.17.1")
    // Ilova ichidagi internet qo'ng'iroq (ovoz) va ulanish serveri bilan aloqa
    implementation("io.github.webrtc-sdk:android:125.6422.07")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
