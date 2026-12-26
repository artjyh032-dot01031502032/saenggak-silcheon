plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.saenggak.silcheon"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.saenggak.silcheon"
        minSdk = 26
        targetSdk = 35
        versionCode = 16
        versionName = "1.5.2"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 플레이스토어용: 본인 서명 키로 signingConfig 를 지정하세요.
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
}
