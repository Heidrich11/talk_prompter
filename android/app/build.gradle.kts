plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.will.talkprompter"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.will.talkprompter"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "0.3.0"
    }
    // 고정 서명 키: 빌드마다 서명이 바뀌면 adb install -r 로 업데이트할 수 없음.
    // 개인용 디버그 키라 저장소에 둠 (Play 스토어 배포용 아님)
    signingConfigs {
        getByName("debug") {
            storeFile = file("talkprompter-debug.jks")
            storePassword = "android"
            keyAlias = "talkprompter"
            keyPassword = "android"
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
}
