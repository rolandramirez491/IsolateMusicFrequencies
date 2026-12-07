import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Firma de la versiÃ³n release (archivo local, no se comparte).
val firma = Properties().apply {
    val f = rootProject.file("firma/firma.properties"); if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.isolatemusic.frequencies"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.isolatemusic.frequencies"
        minSdk = 26
        targetSdk = 37
        versionCode = 11
        versionName = "2.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        create("release") {
            if (firma.containsKey("storeFile")) {
                storeFile = rootProject.file(firma.getProperty("storeFile"))
                storePassword = firma.getProperty("storePassword")
                keyAlias = firma.getProperty("keyAlias")
                keyPassword = firma.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    androidResources {
        // El modelo se lee directo del APK con mmap: no debe ir comprimido.
        noCompress += listOf("onnx", "bin")
    }
    packaging {
        jniLibs { useLegacyPackaging = false }
    }

    // Una versión por equipo: "completa" (celulares), "fiio" (FiiO JM21: Snapdragon 680, 3–4 GB) y
    // "hiby" (HiBy R5 Gen 1: Snapdragon 425, 2 GB, Android 8.1). El modelo de letra precisa (574 MB) solo va en
    // completa y fiio (src/<versión>/assets); la librería Whisper ARMv8.2 no va en fiio ni hiby (sus procesadores no la usan).
    flavorDimensions += "equipo"
    productFlavors {
        create("completa") { dimension = "equipo" }
        create("fiio") { dimension = "equipo"; applicationIdSuffix = ".fiio"; versionNameSuffix = " FiiO JM21" }
        create("hiby") { dimension = "equipo"; applicationIdSuffix = ".hiby"; versionNameSuffix = " HiBy R5" }
    }
}

androidComponents {
    onVariants { v ->
        if (v.flavorName == "fiio" || v.flavorName == "hiby") v.packaging.jniLibs.excludes.add("**/libwhisper_jni.so")
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.onnxruntime.android)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation("junit:junit:4.13.2")
}
