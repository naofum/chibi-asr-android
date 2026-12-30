plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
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
    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

group = "io.github.naofum"
version = "0.4.2"

// JitPack sets JITPACK=true and VERSION (a tag, commit or branch-SNAPSHOT). When
// Gradle is called with -Pversion=... (JitPack's default command), prefer it;
// otherwise read VERSION. Local builds publish the project version under the
// com.github.naofum group used by JitPack.
val releaseVersion: String = providers.gradleProperty("version").orNull?.takeIf { it.isNotBlank() }
    ?: System.getenv("VERSION")?.takeIf { System.getenv("JITPACK") == "true" && it.isNotBlank() }
    ?: version.toString()

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                groupId = "com.github.naofum"
                artifactId = "chibi-runtime-android"
                version = releaseVersion
                pom {
                    name.set("chibi-runtime-android")
                    description.set(
                        "Unofficial Android native port of chibi-runtime (ASR, yomi, TTS and LLM) " +
                            "for arm64-v8a (NEON), armeabi-v7a and x86_64",
                    )
                    url.set("https://github.com/naofum/chibi-runtime-android")
                    licenses {
                        license {
                            name.set("Apache License, Version 2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                        }
                    }
                    developers {
                        developer {
                            id.set("naofum")
                            name.set("naofum")
                        }
                    }
                    scm {
                        connection.set("scm:git:https://github.com/naofum/chibi-runtime-android.git")
                        developerConnection.set("scm:git:ssh://git@github.com/naofum/chibi-runtime-android.git")
                        url.set("https://github.com/naofum/chibi-runtime-android")
                    }
                }
            }
        }
    }
}

dependencies {
    // JNA supplies libjnidispatch.so for Android; the bridge itself is in jniLibs.
    api("net.java.dev.jna:jna:5.18.1@aar")
    testImplementation(libs.junit)
    testImplementation(libs.json)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
