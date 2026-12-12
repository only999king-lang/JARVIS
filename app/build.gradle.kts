plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Normal build:   gradle assembleDebug                  (offline engine is a stub, nothing extra downloaded)
// Offline build:  gradle assembleDebug -Poffline=true   (adds the on-device LLM runtime)
val offlineBuild = project.findProperty("offline") == "true"

android {
    namespace = "com.jarvis.assistant"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.jarvis.assistant"
        minSdk = 26
        targetSdk = 33
        versionCode = 1
        versionName = "0.4.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    sourceSets {
        getByName("main") {
            java.srcDir(if (offlineBuild) "src/offline/java" else "src/stub/java")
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

dependencies {
    if (offlineBuild) {
        implementation("com.google.ai.edge.litertlm:litertlm-android:latest.release")
    }
}
