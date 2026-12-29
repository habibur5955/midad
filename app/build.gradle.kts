import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

/**
 * The app was called Qalam, id app.qalam, until it was first shared. `-Pformer` still builds an
 * update for tablets that have it, so their artwork can be backed up and taken to the new one.
 */
val former = providers.gradleProperty("former").isPresent

/** The key that proves an update comes from us. It is kept outside the source, and must never be lost or shared. */
val keyFile = rootProject.file("../Signing/keystore.properties")
val key = Properties().apply { if (keyFile.exists()) keyFile.inputStream().use(::load) }

android {
    namespace = "app.qalam"
    compileSdk { version = release(36) { minorApiLevel = 1 } }
    buildToolsVersion = "36.1.0"

    defaultConfig {
        applicationId = if (former) "app.qalam" else "com.slashpie.midad"
        manifestPlaceholders["label"] = if (former) "Midad (old)" else "Midad"
        minSdk = 30
        // 35, not 36: Android 16 ignores the landscape lock on tablets for apps targeting 36.
        targetSdk = 35
        versionCode = 12
        versionName = "3.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (key.isNotEmpty()) create("own") {
            storeFile = rootProject.file("../Signing/${key["file"]}")
            storePassword = key["password"] as String
            keyAlias = key["alias"] as String
            keyPassword = key["password"] as String
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // The former app was signed with this PC's debug key, and only the same key can update it.
            signingConfig = if (former) signingConfigs.getByName("debug") else signingConfigs.findByName("own")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.11.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.graphics:graphics-core:1.0.4")
    implementation("androidx.input:input-motionprediction:1.0.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
