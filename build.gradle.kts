plugins {
    id("com.android.application") version "9.1.0"
}

android {
    namespace = "com.lapp.unlockai"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.lapp.unlockai"
        minSdk = 34
        targetSdk = 36
        versionCode = 36
        versionName = "1.11.1-release.1"
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    androidResources {
        localeFilters += listOf("zh", "zh-rCN", "en")
    }

    lint {
        checkReleaseBuilds = false
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("AndroidManifest.xml")
            java.directories.add("src")
            kotlin.directories.add("src")
            res.directories.add("res")
            assets.directories.add("assets")
        }
    }

    signingConfigs {
        getByName("debug") {
            val localDebugKeystore = file("debug.keystore")
            if (localDebugKeystore.exists()) {
                storeFile = localDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources {
            excludes += listOf(
                "DebugProbesKt.bin",
                "kotlin/**",
                "META-INF/*.version",
                "META-INF/proguard/**",
                "META-INF/com.android.tools/**",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "play-services-*.properties",
                "firebase-*.properties",
                "transport-*.properties",
                "vision-*.properties",
                "barcode-scanning-*.properties",
                "common.properties",
                "image.properties"
            )
        }
        jniLibs {
            excludes += listOf(
                "**/libimage_processing_util_jni.so",
                "**/libsurface_util_jni.so"
            )
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

configurations.configureEach {
    exclude(group = "androidx.core", module = "core")
    exclude(group = "androidx.core", module = "core-ktx")
    exclude(group = "androidx.appcompat", module = "appcompat")
    exclude(group = "com.google.android.material", module = "material")
    exclude(group = "androidx.fragment", module = "fragment")
    exclude(group = "androidx.preference", module = "preference")
    exclude(group = "androidx.recyclerview", module = "recyclerview")
    exclude(group = "androidx.drawerlayout", module = "drawerlayout")
    exclude(group = "androidx.viewpager", module = "viewpager")
    exclude(group = "androidx.viewpager2", module = "viewpager2")
    exclude(group = "androidx.swiperefreshlayout", module = "swiperefreshlayout")
    exclude(group = "androidx.slidingpanelayout", module = "slidingpanelayout")
    exclude(group = "androidx.coordinatorlayout", module = "coordinatorlayout")
    exclude(group = "androidx.picker", module = "picker")
}

dependencies {
    compileOnly(project(":xposed-stub"))
    implementation("io.github.tribalfs:oneui-design:0.9.20+oneui8")
}
