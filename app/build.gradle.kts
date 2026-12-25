plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseKeystorePath = System.getenv("ANDROID_KEYSTORE_PATH")
val releaseStorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
val releaseKeyAlias = System.getenv("ANDROID_KEY_ALIAS")
val releaseKeyPassword = System.getenv("ANDROID_KEY_PASSWORD")
val hasReleaseSigning = !releaseKeystorePath.isNullOrBlank() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank() &&
    file(releaseKeystorePath).isFile

android {
    namespace = "com.plutana.phone67"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.plutana.phone67"
        minSdk = 26
        targetSdk = 35
        val ciVersionCode = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = ciVersionCode?.coerceAtLeast(1) ?: 1
        versionName = System.getenv("ANDROID_VERSION_NAME")
            ?: "1.0.${ciVersionCode ?: "local"}"
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                storeType = "JKS"
            }
        }
    }

    buildTypes {
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            isShrinkResources = false
            isDebuggable = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// Never silently emit an unsigned "release" APK. A release build must have
// the persistent repository signing key; debug builds remain unaffected.
val verifyReleaseSigning = tasks.register("verifyReleaseSigning") {
    doLast {
        if (!hasReleaseSigning) {
            throw GradleException(
                "Release signing is not configured. Set ANDROID_KEYSTORE_PATH, " +
                    "ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD."
            )
        }
    }
}
tasks.configureEach {
    if ((name.startsWith("assembleRelease") || name.startsWith("packageRelease") ||
            name.startsWith("bundleRelease")) && name != "verifyReleaseSigning") {
        dependsOn(verifyReleaseSigning)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.16.1")
    // The GPU delegate Java API is published as a separate artifact.
    implementation("org.tensorflow:tensorflow-lite-gpu-api:2.16.1")
    // Native ONNX inference for imported .onnx detection models.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    // ExecuTorch runtime for exported .pte programs (XNNPACK CPU backend by default).
    implementation("org.pytorch:executorch-android:1.5.1")
}
