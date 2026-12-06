plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.pdf360.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pdf360.app"
        minSdk = 26
        targetSdk = 35
        // Increment versionCode by +1 for every future update so Android installs on top cleanly
        versionCode = 5
        versionName = "5.0.0"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // Permanent signing key so every GitHub Actions build updates on top of your existing app
    signingConfigs {
        create("pdf360") {
            storeFile = file("pdf360-signing.jks")
            storePassword = "pdf360_update_key"
            keyAlias = "pdf360"
            keyPassword = "pdf360_update_key"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("pdf360")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("pdf360")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
                "META-INF/*.SF",
                "META-INF/*.DSA",
                "META-INF/*.RSA"
            )
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Background splitting for 4-10 GB books
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Disk-backed PDF outline, splitting, merging & page editing
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
