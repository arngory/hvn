plugins {
    id("com.android.library")
}

android {
    namespace = "hvn.api"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    defaultConfig { minSdk = 37 }
    buildFeatures { aidl = true }
}
