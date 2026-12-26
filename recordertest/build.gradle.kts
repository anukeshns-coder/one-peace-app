plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The build number comes from GitHub Actions, so every build is newer than the last
// and installs over the top. A build made anywhere else is number 1.
val buildNumber = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

// The signing key is never in the code. GitHub Actions hands it over from its secrets.
val keystorePath: String? = System.getenv("SIGNING_KEYSTORE_FILE")
val keystorePassword: String? = System.getenv("SIGNING_PASSWORD")
val hasSigningKey = !keystorePath.isNullOrBlank() && !keystorePassword.isNullOrBlank()

android {
    namespace = "app.onepeace.walkrecorder"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.onepeace.walkrecorder"
        minSdk = 29
        targetSdk = 36
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    signingConfigs {
        if (hasSigningKey) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = "onepeace"
                keyPassword = keystorePassword
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasSigningKey) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    lint { abortOnError = false }
}

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation("junit:junit:4.13.2")
}
