plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.naofum.chibiruntime"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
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
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

group = "io.github.naofum"
version = "0.4.0"

dependencies {
    // JNA supplies libjnidispatch.so for Android; the bridge itself is in jniLibs.
    api("net.java.dev.jna:jna:5.18.1@aar")
    testImplementation(libs.junit)
    testImplementation(libs.json)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
