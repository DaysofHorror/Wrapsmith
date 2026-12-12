plugins {
    id("com.android.application")
}

val appKeystore = rootProject.file("signing/wrapsmith-app.p12")

android {
    namespace = "uk.co.bedroomcode.wrapsmith"
    compileSdk = 35

    defaultConfig {
        applicationId = "uk.co.bedroomcode.wrapsmith"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    // A fixed key for Wrapsmith itself, so new builds install over old ones.
    // (This is NOT the key your generated apps are signed with — that one lives on your phone.)
    signingConfigs {
        if (appKeystore.exists()) {
            create("wrapsmith") {
                storeFile = appKeystore
                storePassword = "wrapsmith"
                keyAlias = "wrapsmith"
                keyPassword = "wrapsmith"
                storeType = "pkcs12"
            }
        }
    }
    buildTypes {
        getByName("debug") {
            if (appKeystore.exists()) signingConfig = signingConfigs.getByName("wrapsmith")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/versions/**",
                "META-INF/DEPENDENCIES",
                "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA"
            )
        }
    }

    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/shell-assets"))
}

dependencies {
    implementation("com.android.tools.build:apksig:8.9.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.79")
}

// Build the shell template and bundle it into Wrapsmith's assets as shell.apk.
val copyShellApk = tasks.register<Copy>("copyShellApk") {
    dependsOn(":shell:assembleDebug")
    from(project(":shell").layout.buildDirectory.file("outputs/apk/debug/shell-debug.apk"))
    into(layout.buildDirectory.dir("generated/shell-assets"))
    rename { "shell.apk" }
}
tasks.named("preBuild") { dependsOn(copyShellApk) }
