plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.rauf.gloryv2"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.rauf.gloryv2"
        minSdk = 24
        targetSdk = 34
        versionCode = 31
        versionName = "8.1"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        create("raufSign") {
            storeFile = file("rauf.keystore")
            storePassword = "123456"
            keyAlias = "rauf"
            keyPassword = "123456"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("raufSign")
        }
        release {
            signingConfig = signingConfigs.getByName("raufSign")
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

chaquopy {
    defaultConfig {
        version = "3.11"
        pip {
            install("urllib3")
            install("requests")
            install("httpx")
            install("aiohttp")
            install("pycryptodome")
            install("protobuf>=7.35.1,<8")
            install("protobuf-decoder")
            install("google-play-scraper")
            install("colorama")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
