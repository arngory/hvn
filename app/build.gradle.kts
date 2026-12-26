plugins {
    id("com.android.application")
}

android {
    namespace = "app.hvn.terminal"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "app.hvn.terminal"
        minSdk = 37
        targetSdk = 37
        versionCode = 2
        versionName = "2"
    }
    buildTypes { release { isMinifyEnabled = false } }
    lint { abortOnError = true }
}

dependencies {
    implementation(project(":api"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.google.truth:truth:1.4.5")
}
