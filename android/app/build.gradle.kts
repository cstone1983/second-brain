import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.cstone1983.homebrain"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.cstone1983.homebrain"
        minSdk = 28
        targetSdk = 35
        // Stone Apps (app-builder) replaces versionCode and appends its run number to
        // versionName, so keep versionName plain dotted numbers.
        versionCode = 1
        versionName = "0.1.0"
        // AppAuth's redirect receiver: io.github.cstone1983.homebrain:/oauth2redirect
        manifestPlaceholders["appAuthRedirectScheme"] = "io.github.cstone1983.homebrain"
    }

    buildTypes {
        release {
            // No signingConfig: app-builder builds unsigned and signs with the shared release key.
            isMinifyEnabled = false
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

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("net.openid:appauth:0.11.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
}
