plugins {
    id("com.android.application")
}

val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "app.lumen.salon"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.lumen.salon"
        minSdk = 28
        targetSdk = 35
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // Même clé que Lumen TV et Forja TV : les mises à jour s'installent par-dessus.
    signingConfigs {
        create("release") {
            storeFile = rootProject.file("app/lumen-release.jks")
            storePassword = "lumentv2026"
            keyAlias = "lumen"
            keyPassword = "lumentv2026"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("com.google.zxing:core:3.5.3")
}
