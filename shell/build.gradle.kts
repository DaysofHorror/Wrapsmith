plugins {
    id("com.android.application")
}

// The template that every generated app is made from. Built as a debug APK so that
// resource file names stay readable (Wrapsmith finds the icon PNGs by name) and so
// generated apps can be inspected with chrome://inspect.
android {
    namespace = "uk.co.bedroomcode.shell"
    compileSdk = 35

    defaultConfig {
        applicationId = "uk.co.bedroomcode.shell"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    androidResources {
        // Keep web assets as-is.
        noCompress += listOf("png", "jpg", "jpeg", "webp", "mp3", "ogg", "mp4")
    }
}
