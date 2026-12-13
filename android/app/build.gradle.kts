// app/build.gradle.kts — módulo do app
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dualaudio.player"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.dualaudio.player"
        // Mi TV Stick 4K = Android TV 11 (API 30); minSdk 30 para usarmos
        // recursos de TV. Libmpv do AAR suporta API 25+.
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            // Mi TV Stick 4K = armeabi-v7a; mantemos arm64-v8a também
            // (o .so do rivulet existe para ambas).
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        viewBinding = true
    }

    // Compila o glue JNI (rivulet_jni.c) com o NDK.
    // O librivulet-engine.so em si vem empacotado em src/main/jniLibs/<abi>/.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // AAR local do libmpv (baixado de edde746/mpv-build binaries-android)
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // AAR local do libmpv (android/libs — raiz do projeto Android)
    implementation(files("${rootProject.projectDir}/libs/mpv-android.aar"))

    // (libtorrent4j foi substituído pelo rivulet-engine embutido — ver
    // com.dualaudio.player.rivulet. O rivulet tem cache 100% em RAM.)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.github.bumptech.glide:glide:4.16.0")
    implementation("org.json:json:20240303")
}
