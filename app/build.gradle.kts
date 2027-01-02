plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.example.fileviewer"
    compileSdk = 34
    defaultConfig {
        applicationId = "io.github.byhnme.versailles"
        minSdk = 24
        targetSdk = 34
        // CI menaikkan versionCode di tiap build, supaya versi baru bisa dikenali dan dipasang di atas yang lama
        versionCode = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 32
        versionName = "1.15.0"
        // "pemilik/repo" sumber pembaruan; di GitHub Actions terisi otomatis
        buildConfigField("String", "UPDATE_REPO", "\"${System.getenv("GITHUB_REPOSITORY") ?: ""}\"")

    }
    buildFeatures { buildConfig = true }
    // Kunci rilis TIDAK disimpan di repo: dibaca dari variabel lingkungan (GitHub Secrets).
    signingConfigs {
        create("release") {
            storeFile = file(System.getenv("KEYSTORE_FILE") ?: "release.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = "versailles"
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        // Satu-satunya varian yang dibangun: kode dan resource dipangkas R8, ditandatangani kunci rilis.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.webkit:webkit:1.12.1")   // proxy WebView (DNS pilihan), cache mundur/maju
    implementation("androidx.media3:media3-exoplayer:1.4.1")   // pemutar video
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.4.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")   // tema Material Design 3 (Theme.Material3.*)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.caverock:androidsvg-aar:1.4")   // gambar SVG di dalam EPUB (mis. logo Standard Ebooks)
}
