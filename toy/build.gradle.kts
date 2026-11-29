plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 다누 놀이 — 다누 그림 속 친구들을 누르면 웃는 아기 장난감 앱 (쿠비스와 따로 설치)
android {
    namespace = "com.t.danutoy"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.t.danutoy"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("../app/kuvis.keystore")
            storePassword = "jarvis123"
            keyAlias = "jarvis"
            keyPassword = "jarvis123"
        }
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
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false; abortOnError = false }
    androidResources { noCompress += listOf("wav") }
}
