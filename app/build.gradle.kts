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
        versionCode = 3
        versionName = "0.2.1"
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
            // without needing secrets in the repo. Replace with your own keystore for real
            // distribution.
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

    lint {
        // The UI is built programmatically (no XML layouts) and ships English-only strings, so
        // the i18n and touch-accessibility audits do not apply. The remaining checks stay on, and
        // any real error still fails the build: CI runs `lint` next to `assembleDebug`.
        disable += setOf("SetTextI18n", "ClickableViewAccessibility", "ChromeOsAbiSupport")
        abortOnError = true
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests {
            // Pure-logic tests never touch the framework; this keeps android.jar stubs from
            // throwing "not mocked" on code paths the tests do not exercise.
            isReturnDefaultValues = true
        }
    }
}

// Stages the (external, not committable) emulation binaries from runtime-pack/arm64-v8a into
// jniLibs. A missing pack is not an error: the build still succeeds and the APK reports
// "shell-only" at runtime.
//
// NOTE: keep this comment free of glob patterns such as the one above. Kotlin supports NESTED
// block comments, so a literal slash-star inside a KDoc block opens a second comment level and
// silently comments out the rest of the build script.
val stageRuntimePack = tasks.register<Copy>("stageRuntimePack") {
    description = "Copies runtime-pack/arm64-v8a native libraries into the generated jniLibs."
    val src = rootProject.layout.projectDirectory.dir("runtime-pack/arm64-v8a")
    from(src) { include("*.so") }
    into(layout.buildDirectory.dir("generated/jniLibs/arm64-v8a"))
    doFirst {
        val dir = src.asFile
        val count = dir.listFiles { f -> f.name.endsWith(".so") }?.size ?: 0
        if (count == 0) {
            logger.lifecycle(
                "[runtime-pack] No .so files in ${dir.path} - building a SHELL-ONLY APK. " +
                    "See docs/RUNTIME_PACK.md to bundle the emulation stack."
            )
        } else {
            logger.lifecycle("[runtime-pack] Staging $count native runtime libraries.")
        }
    }
}

tasks.named("preBuild") { dependsOn(stageRuntimePack) }

// The module has two product flavors (`shell`, `legacy`), so AGP writes the APKs to
// <module>/build/outputs/apk/<flavor>/debug/. Some consumers -- including CI configurations
// written before the flavors existed -- look for the flavor-less path
// <module>/build/outputs/apk/debug/*.apk and then find nothing. Mirror every flavor's debug
// APK into that path so both conventions see the APKs; the canonical outputs stay untouched.
//
// Deliberately a plain doLast with filesystem copies rather than a Copy task: a Copy task
// reading AGP's output directory would create an implicit-dependency relationship between
// two tasks that both own build/outputs/apk, which Gradle 8 rejects as an overlapping-outputs
// error. The explicit dependsOn below keeps the ordering deterministic without that coupling.
val collectDebugApks = tasks.register("collectDebugApks") {
    group = "build"
    description = "Mirrors every flavor's debug APK into build/outputs/apk/debug/."
    dependsOn("assembleShellDebug", "assembleLegacyDebug")
    val apkRoot = layout.buildDirectory.dir("outputs/apk")
    doLast {
        val root = apkRoot.get().asFile
        val dest = root.resolve("debug").apply { mkdirs() }
        val flavors = root.listFiles { f -> f.isDirectory && f.name != "debug" } ?: return@doLast
        for (flavor in flavors) {
            val apks = flavor.resolve("debug").listFiles { f -> f.name.endsWith(".apk") } ?: continue
            for (apk in apks) {
                apk.copyTo(dest.resolve(apk.name), overwrite = true)
                logger.lifecycle("[collect-debug-apks] ${apk.name} -> build/outputs/apk/debug/")
            }
        }
    }
}

// AGP registers the per-flavor and aggregate assemble tasks late, so match lazily instead of
// resolving the name during configuration.
tasks.matching { it.name == "assembleDebug" }.configureEach { finalizedBy(collectDebugApks) }


dependencies {
    // JVM-only verification of the launch/decision logic (what to launch, whether it may launch).
    // Deliberately no AndroidX: the app itself ships zero runtime dependencies.
    testImplementation("junit:junit:4.13.2")
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "768m"
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
