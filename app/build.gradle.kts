plugins {
    id("com.android.application")
}

android {
    namespace = "com.kai.moon"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.kai.moon"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}
