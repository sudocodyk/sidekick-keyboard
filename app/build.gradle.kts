import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing: shared Sidekick release keystore that never lives in this repo.
val releaseSigning: Map<String, String>? = run {
    val env = System.getenv()
    val path = env["SIDEKICK_KEYSTORE"]
    if (!path.isNullOrBlank()) {
        mapOf(
            "storeFile" to path,
            "storePassword" to (env["SIDEKICK_KEYSTORE_PASSWORD"] ?: ""),
            "keyAlias" to (env["SIDEKICK_KEY_ALIAS"] ?: ""),
            "keyPassword" to (env["SIDEKICK_KEY_PASSWORD"] ?: ""),
        )
    } else {
        val f = rootProject.file(env["SIDEKICK_SIGNING_PROPS"] ?: "../sidekick2-keys/keystore.properties")
        if (f.isFile) Properties().apply { f.inputStream().use { load(it) } }
            .let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } } else null
    }
}

android {
    namespace = "com.sudocodyk.sidekickkeyboard"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sudocodyk.sidekickkeyboard"
        minSdk = 28
        targetSdk = 35
        versionCode = 4
        versionName = "1.0.3"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        if (releaseSigning != null) {
            create("release") {
                storeFile = file(releaseSigning.getValue("storeFile"))
                storePassword = releaseSigning.getValue("storePassword")
                keyAlias = releaseSigning.getValue("keyAlias")
                keyPassword = releaseSigning.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = if (releaseSigning != null) signingConfigs.getByName("release") else null
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    lint {
        checkReleaseBuilds = false
    }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
