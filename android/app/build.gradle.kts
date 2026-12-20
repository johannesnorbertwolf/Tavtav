plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Public audience for Android debug builds. No OAuth client secret belongs in the APK.
val stagingWebClientId = providers.gradleProperty("TAVTAV_GOOGLE_WEB_CLIENT_ID")
    .orElse("937853478519-tudpbepdoebre455ura3m6j1erpb8nft.apps.googleusercontent.com")

android {
    namespace = "tavtav.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.tavtav.android"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"\"")
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            val audience = stagingWebClientId.get()
            require(audience.isEmpty() || audience.matches(Regex("[a-zA-Z0-9-]+[.]apps[.]googleusercontent[.]com")))
            buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$audience\"")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.03.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    implementation(project(":engine"))
    implementation(platform("androidx.compose:compose-bom:2026.03.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.credentials:credentials:1.6.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.6.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")
    implementation("com.google.code.gson:gson:2.13.2")
}

// Feed the same auth fixture to both mobile clients. Keep it out of the APK.
tasks.withType<Test>().configureEach {
    val session = rootDir.parentFile.resolve("server/fixtures/auth-session.json")
    inputs.file(session)
    systemProperty("authFixture", session.absolutePath)
}
