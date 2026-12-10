plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.netflixconnect.tv"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.netflixconnect.tv"
        minSdk = 25
        targetSdk = 34
        versionCode = (project.findProperty("ncVersionCode") as String?)?.toInt() ?: 2
        versionName = (project.findProperty("ncVersionName") as String?) ?: "1.1"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
}
dependencies {
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.core:core-ktx:1.13.1")
}