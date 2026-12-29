import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

fun git(vararg args: String): String? = try {
    providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim().ifEmpty { null }
} catch (e: Exception) {
    null
}

// versionCode = number of commits on HEAD, versionName contains the short sha,
// so every published build is identifiable on the phone.
val gitCommitCount = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 1
val gitShortSha = git("rev-parse", "--short=8", "HEAD") ?: "unknown"
val gitDirty = git("status", "--porcelain", "--untracked-files=no") != null

// Upload key for Google Play (see docs/play-release.md): from the environment, or from the
// gitignored upload-key.properties (same names as keys). Without one, release builds are signed
// with the public debug key like before. -Praumlicht.debugSigning=true forces the debug key (the
// Forgejo APK), -Praumlicht.requireUploadKey=true fails without an upload key (the Play bundle).
val uploadKeyProperties = Properties().apply {
    val f = rootProject.file("upload-key.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
fun uploadKeySetting(name: String): String? =
    providers.environmentVariable(name).orNull?.ifBlank { null } ?: uploadKeyProperties.getProperty(name)?.ifBlank { null }
val uploadKeystore = uploadKeySetting("RAUMLICHT_UPLOAD_KEYSTORE")
val forceDebugSigning = providers.gradleProperty("raumlicht.debugSigning").orNull == "true"
val requireUploadKey = providers.gradleProperty("raumlicht.requireUploadKey").orNull == "true"
val useUploadKey = uploadKeystore != null && !forceDebugSigning
if (requireUploadKey && !useUploadKey) {
    throw GradleException("No upload key: set RAUMLICHT_UPLOAD_KEYSTORE, _PASSWORD, _KEY_ALIAS, _KEY_PASSWORD (environment or upload-key.properties)")
}

// Private key of "Raumlicht Dev", the APK published on Forgejo (build type dev, see below and
// README "Signing"): from the environment, in CI from the Forgejo Actions secrets
// RAUMLICHT_DEV_* (.forgejo/workflows/dev-release.yml). Without one, dev builds are signed with
// the public debug key, so anyone can build them locally; such APKs don't install over the
// published ones. -Praumlicht.requireDevKey=true (publishing) fails without it.
fun devKeySetting(name: String): String? = providers.environmentVariable(name).orNull?.ifBlank { null }
val devKeystore = devKeySetting("RAUMLICHT_DEV_KEYSTORE")
val requireDevKey = providers.gradleProperty("raumlicht.requireDevKey").orNull == "true"
if (requireDevKey && devKeystore == null) {
    throw GradleException("No Raumlicht Dev key: set RAUMLICHT_DEV_KEYSTORE, RAUMLICHT_DEV_STORE_PASSWORD, RAUMLICHT_DEV_KEY_ALIAS, RAUMLICHT_DEV_KEY_PASSWORD (in CI: the Forgejo Actions secrets RAUMLICHT_DEV_KEYSTORE_B64, ..., see README \"Signing\")")
}

android {
    namespace = "de.soerface.raumlicht"
    compileSdk = 37
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "de.soerface.raumlicht"
        minSdk = 26
        targetSdk = 37
        versionCode = gitCommitCount
        versionName = "0.1.$gitCommitCount-$gitShortSha" + if (gitDirty) "-dirty" else ""
    }

    signingConfigs {
        // Public key committed to the repo (keystore/README.md), so APKs built on any machine
        // install over each other (and the release build over earlier debug builds). Not a
        // secret, and therefore never used for anything published: not for Google Play, and not
        // for the Raumlicht Dev APK on Forgejo since it was retired for that (dev key above).
        getByName("debug") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (useUploadKey) {
            create("upload") {
                fun required(name: String) = uploadKeySetting(name)
                    ?: throw GradleException("RAUMLICHT_UPLOAD_KEYSTORE is set, but $name is missing")
                storeFile = File(uploadKeystore!!).let { if (it.isAbsolute) it else rootProject.file(uploadKeystore) }
                if (!storeFile!!.isFile) throw GradleException("Upload keystore not found: $storeFile")
                storePassword = required("RAUMLICHT_UPLOAD_PASSWORD")
                keyAlias = required("RAUMLICHT_UPLOAD_KEY_ALIAS")
                keyPassword = required("RAUMLICHT_UPLOAD_KEY_PASSWORD")
            }
        }
        if (devKeystore != null) {
            create("devKey") {
                fun required(name: String) = devKeySetting(name)
                    ?: throw GradleException("RAUMLICHT_DEV_KEYSTORE is set, but $name is missing")
                storeFile = File(devKeystore).let { if (it.isAbsolute) it else rootProject.file(devKeystore) }
                if (!storeFile!!.isFile) throw GradleException("Raumlicht Dev keystore not found: $storeFile")
                storePassword = required("RAUMLICHT_DEV_STORE_PASSWORD")
                keyAlias = required("RAUMLICHT_DEV_KEY_ALIAS")
                keyPassword = required("RAUMLICHT_DEV_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        // The published build: not debuggable (debuggable apps run largely interpreted or
        // deoptimized on recent ART, which made calibration ~50x slower on a Pixel 8a), R8
        // optimized, signed with the same key as the debug builds so it installs over them, or
        // with the upload key for Google Play when one is configured (see above).
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (useUploadKey) "upload" else "debug")
        }
        // "Raumlicht Dev", the APK on our Forgejo release (scripts/publish-apk.sh): the release
        // build as a separate app (de.soerface.raumlicht.dev), so it installs next to the Google
        // Play app with its own data. Label and launcher icon (yellow DEV band) come from
        // src/dev/res. Signed with the private Raumlicht Dev key when one is configured (always
        // in the publishing CI run), otherwise with the public debug key; never with the upload
        // key. The Play bundle (bundleRelease) is not affected by this build type.
        create("dev") {
            initWith(getByName("release"))
            applicationIdSuffix = ".dev"
            signingConfig = signingConfigs.getByName(if (devKeystore != null) "devKey" else "debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    // installs src/main/baseline-prof.txt so the hot paths are AOT compiled
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    implementation(libs.okhttp)
    // WLED over a USB cable (MIT licence)
    implementation(libs.usbserial)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
