plugins {
    id("com.android.application")
}

android {
    namespace = "io.familytime.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.familytime.launcher"
        minSdk = 26
        // targetSdk is set per flavor below: see the W^X note in docs/RUNTIME_PACK.md.
        versionCode = 1
        versionName = "0.1.0"
        // The whole point of this app is 64-bit ARM emulation. Never ship other ABIs.
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    flavorDimensions += "exec"

    productFlavors {
        // Sideload/CI default: modern target, can inspect but cannot exec guest binaries
        // from app storage. Useful as a diagnostic front-end.
        create("shell") {
            dimension = "exec"
            targetSdk = 35
            versionNameSuffix = "-shell"
        }
        // The exec-capable build. targetSdk 28 keeps legacy W^X semantics, which is what
        // proot needs to execve() the glibc binaries inside files/work/rootfs.
        // (Same trade-off Termux and Winlator make. Play Store would reject it.)
        create("legacy") {
            dimension = "exec"
            targetSdk = 28
            versionNameSuffix = "-legacy"
        }
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
        }
        getByName("release") {
            isMinifyEnabled = false
            isShrinkResources = false
            // Signed with the local debug key so `assembleRelease` yields a sideloadable APK
            // without needing secrets in the repo. Replace with your own keystore for real distribution.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module")
        jniLibs {
            // CRITICAL for an emulation layer: this sets android:extractNativeLibs="true", so the
            // .so files land in a real, read-only, exec-mounted nativeLibraryDir at install time.
            // Apps targeting API 29+ cannot execve() files from their own writable data dir, so
            // proot/box64/wine must be shipped as lib*.so and executed from nativeLibraryDir.
            useLegacyPackaging = true
        }
    }

    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("generated/jniLibs"))
}

/**
 * Stages the (external, not committable) emulation binaries from runtime-pack/arm64-v8a/*.so
 * into jniLibs. Missing pack => build still succeeds, APK reports "shell-only" at runtime.
 */
val stageRuntimePack by tasks.registering(Copy::class) {
    description = "Copies runtime-pack/arm64-v8a/*.so into the generated jniLibs directory."
    val src = rootProject.layout.projectDirectory.dir("runtime-pack/arm64-v8a")
    from(src) { include("*.so") }
    into(layout.buildDirectory.dir("generated/jniLibs/arm64-v8a"))
    doFirst {
        val dir = src.asFile
        val count = dir.listFiles { f -> f.name.endsWith(".so") }?.size ?: 0
        if (count == 0) {
            logger.lifecycle(
                "[runtime-pack] No *.so found in ${dir.path} — building a SHELL-ONLY APK. " +
                    "See docs/RUNTIME_PACK.md to bundle the emulation stack."
            )
        } else {
            logger.lifecycle("[runtime-pack] Staging $count native runtime libraries.")
        }
    }
}

tasks.named("preBuild") { dependsOn(stageRuntimePack) }
