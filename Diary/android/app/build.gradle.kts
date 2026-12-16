plugins {
    id("com.android.application") version "8.9.1"
    id("org.jetbrains.kotlin.android") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
    id("com.google.devtools.ksp") version "2.1.20-1.0.32"
}

val publicUrl = providers.environmentVariable("SUPABASE_URL").orElse("")
val publicKey = providers.environmentVariable("SUPABASE_PUBLISHABLE_KEY").orElse("")

android {
    namespace = "org.diary.college"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.diary.college"
        minSdk = 26
        targetSdk = 35
        versionCode = providers.environmentVariable("DIARY_VERSION_CODE").orElse("1").get().toInt()
        versionName = "1.0"
        buildConfigField("boolean", "ENABLE_DEMO_ALIAS",
            (providers.environmentVariable("DIARY_ENABLE_DEMO_ALIAS").orNull == "true").toString())
        buildConfigField("String", "SUPABASE_URL", "\"${publicUrl.get()}\"")
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", "\"${publicKey.get()}\"")
    }

    signingConfigs {
        create("ci") {
            System.getenv("DIARY_KEYSTORE")?.let { storeFile = file(it) }
            storePassword = System.getenv("DIARY_STORE_PASSWORD")
            keyAlias = System.getenv("DIARY_KEY_ALIAS")
            keyPassword = System.getenv("DIARY_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("ci")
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

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("dev.chrisbanes.haze:haze:1.5.4")
    implementation("androidx.room:room-runtime:2.7.1")
    implementation("androidx.room:room-ktx:2.7.1")
    ksp("androidx.room:room-compiler:2.7.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
