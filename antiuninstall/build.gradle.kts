plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Commitment Lock ships with Curbox and takes its version, so a release bumps only app/build.gradle.kts.
val curboxBuildFile = providers.fileContents(rootProject.layout.projectDirectory.file("app/build.gradle.kts")).asText.get()
fun curboxVersion(pattern: String) = Regex(pattern, RegexOption.MULTILINE).find(curboxBuildFile)?.groupValues?.get(1)
    ?: error("No match for $pattern in app/build.gradle.kts")

android {
    namespace = "neth.iecal.curbox.antiuninstall"
    compileSdk = 35

    defaultConfig {
        applicationId = "neth.iecal.curbox.antiuninstall"
        minSdk = 26
        targetSdk = 35
        versionCode = curboxVersion("""^\s*versionCode\s*=\s*(\d+)""").toInt()
        versionName = curboxVersion("""^\s*versionName\s*=\s*"([^"]+)"""")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.api)
    implementation(libs.provider)
}
