plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ciVersion = (System.getenv("VERSION_CODE") ?: "1").toInt()

android {
    namespace = "com.abyal3.scrollshot"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.abyal3.scrollshot"
        minSdk = 30
        targetSdk = 35
        versionCode = ciVersion
        versionName = "1.0.$ciVersion"
    }

    signingConfigs {
        create("release") {
            storeFile = file("scrollshot.jks")
            storePassword = "scrollshot"
            keyAlias = "scrollshot"
            keyPassword = "scrollshot"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures { buildConfig = true }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
