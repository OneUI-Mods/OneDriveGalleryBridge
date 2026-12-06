plugins { id("com.android.application") version "9.5.1" }

android {
    namespace = "net.ryuya_dev.galleryonedrive"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "net.ryuya_dev.galleryonedrive"
        minSdk = 37
        targetSdk = 37
        versionCode = 33
        versionName = "0.3.7"
        manifestPlaceholders["appAuthRedirectScheme"] = "dev.ryuya.galleryonedrive"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { buildConfig = true }
    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("org.luckypray:dexkit:2.3.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.work:work-runtime:2.11.2")
    implementation("net.openid:appauth:0.11.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
