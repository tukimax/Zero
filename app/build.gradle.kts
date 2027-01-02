import java.util.Properties

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// Release signing comes from keystore.properties in the root directory. That
// file and the keystore are ignored by git; CI restores them from secrets.
// Without them the release build fails instead of using a debug key.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.isFile) keystorePropertiesFile.inputStream().use { load(it) }
}
fun signingValue(name: String): String? = keystoreProperties.getProperty(name)?.takeIf { it.isNotBlank() }
// storeFile may be relative to the repository root or to the app module.
val releaseKeystore = signingValue("storeFile")?.let { path ->
    rootProject.file(path).takeIf { it.isFile } ?: file(path).takeIf { it.isFile }
}
val releaseSigningReady = releaseKeystore != null &&
    listOf("storePassword", "keyAlias", "keyPassword").all { signingValue(it) != null }

android {
    namespace = "dev.zero.browser"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.zero.browser"
        minSdk = 24; targetSdk = 35
        versionCode = 84; versionName = "0.10.17"
    }
    signingConfigs {
        create("release") {
            storeFile = releaseKeystore
            storePassword = signingValue("storePassword")
            keyAlias = signingValue("keyAlias")
            keyPassword = signingValue("keyPassword")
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
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

// A clearer message than AGP's own "Keystore file not set for signing config release".
tasks.matching { it.name == "validateSigningRelease" }.configureEach {
    doFirst {
        check(releaseSigningReady) {
            "Release signing is not configured. Create keystore.properties in the root directory " +
                "with storeFile, storePassword, keyAlias and keyPassword for the release keystore."
        }
    }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}
