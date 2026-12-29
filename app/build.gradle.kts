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

// The app's key for the Worker is worked out by tools/app-key.sh on GitHub's machine and
// handed over here. It is never written in the code. Without it the app still builds,
// but the Worker will turn it away.
val appKey: String = (System.getenv("APP_ACCESS_KEY") ?: "").filter { it.isLetterOrDigit() }
val hasSigningKey = !keystorePath.isNullOrBlank() && !keystorePassword.isNullOrBlank()

android {
    namespace = "app.onepeace"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.onepeace"
        minSdk = 29
        targetSdk = 36
        versionCode = buildNumber
        versionName = "0.3.$buildNumber"
        buildConfigField("String", "WORKER_URL", "\"https://one-peace.onepeace-f15a91.workers.dev\"")
        buildConfigField("String", "APP_KEY", "\"$appKey\"")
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
    testImplementation("org.json:json:20250517")
}
