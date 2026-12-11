import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing: keystore.properties lives OUTSIDE the repo
// (default ~/.panoterm/keystore.properties, or $PANOTERM_KEYSTORE_PROPS).
val signingProps = Properties().apply {
    val path = System.getenv("PANOTERM_KEYSTORE_PROPS")
        ?: "${System.getProperty("user.home")}/.panoterm/keystore.properties"
    val f = file(path)
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "dev.panoterm"
    // 37.2: Compose 1.13 needs at least the 37.1 minor SDK.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.panoterm"
        minSdk = 31
        targetSdk = 37
        // -PvCode / -PvName only for local update testing.
        versionCode = (project.findProperty("vCode") as String?)?.toInt() ?: 10714
        versionName = (project.findProperty("vName") as String?) ?: "1.7.14"
        ndk {
            abiFilters += "arm64-v8a" // Galaxy S25 Ultra
            // -PwithX86 adds the emulator ABI to any build type (local testing only).
            if (project.hasProperty("withX86")) abiFilters += "x86_64"
        }

        // Where the self-updater looks for releases. Overridable for local testing:
        //   ./gradlew assembleRelease -PupdateApi=http://10.0.2.2:8766/latest.json
        val updateApi = (project.findProperty("updateApi") as String?)
            ?: "https://api.github.com/repos/crossback2000/panoterm/releases/latest"
        buildConfigField("String", "UPDATE_API", "\"$updateApi\"")
        // Plain HTTP is only allowed when a local test server is used.
        manifestPlaceholders["cleartext"] = updateApi.startsWith("http://").toString()
    }

    // English (res/values) + Korean (res/values-ko). Generates the locale list for the
    // system's per-app language setting (Android 13+).
    androidResources {
        generateLocaleConfig = true
    }

    // Any lint warning fails the build (CI runs lintDebug). Exceptions live in app/lint.xml or
    // as @SuppressLint / tools:ignore next to the code, each with the reason.
    lint {
        warningsAsErrors = true
    }

    signingConfigs {
        if (signingProps.containsKey("storeFile")) {
            create("release") {
                storeFile = file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // x86_64 lets the debug build run on the emulator (Go code does not run under ARM translation).
            ndk { abiFilters += "x86_64" }
        }
        release {
            // R8 shrinks the Compose/AndroidX dex (~20 MB unshrunk). gomobile's JNI bridge
            // looks classes up by name: proguard-rules.pro keeps those.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // TerminalViewRenderTest loads the bundled font from assets.
        unitTests.isIncludeAndroidResources = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// VT differential fuzzing (see app/src/test/java/dev/panoterm/term/vt/VtDifferentialTest.kt): the
// case directory is a test input, so a new fuzz run is not skipped as up to date.
tasks.withType<Test>().configureEach {
    val fuzzDir = System.getenv("VT_FUZZ_DIR") ?: ""
    inputs.property("vtFuzzDir", fuzzDir)
    if (fuzzDir.isNotEmpty()) inputs.dir(fuzzDir).withPropertyName("vtFuzzCases").optional()
    maxHeapSize = "2g"
}

dependencies {
    // Built by scripts/build-core.ps1 (gomobile bind of ../core)
    implementation(files("libs/core.aar"))

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    // Rounded icon set for bars and menus; R8 keeps only the icons used.
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.fragment:fragment-ktx:1.9.1")
    implementation("androidx.biometric:biometric:1.4.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (android.jar only has stubs): reads the VT test fixtures.
    testImplementation("org.json:json:20260814")
    // Renders TerminalView with Android's real graphics stack on the JVM (TerminalViewRenderTest).
    testImplementation("org.robolectric:robolectric:4.18.1")
    // Independent Argon2id for BackupCryptoTest (cross-checks the Go core's derivation).
    testImplementation("org.bouncycastle:bcprov-jdk18on:1.86")
}
