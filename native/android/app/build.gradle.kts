plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Only authenticated ciphertext reaches Gradle/BuildConfig, never the API key.
val credentialPath = providers.environmentVariable("CHIIKAWIZATOR_ANDROID_CREDENTIAL_FILE").orNull
val credential = credentialPath?.let { groovy.json.JsonSlurper().parse(file(it)) as Map<*, *> }
val signingPath = providers.environmentVariable("CHIIKAWA_ANDROID_KEYSTORE").orNull
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "") + "\""

android {
    namespace = "app.chiikawizator"
    compileSdk = 36
    testBuildType = providers.gradleProperty("chiikawaTestBuildType").getOrElse("debug")
    defaultConfig {
        applicationId = "app.chiikawizator"
        minSdk = 29
        targetSdk = 36
        versionCode = 50000
        versionName = "5.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        for (field in listOf("WRAP", "NONCE", "PAYLOAD")) {
            buildConfigField("String", "POLZA_$field", quoted(credential?.get(field)?.toString() ?: ""))
        }
    }
    signingConfigs {
        if (signingPath != null) create("distribution") {
            storeFile = file(signingPath)
            storePassword = System.getenv("CHIIKAWA_ANDROID_STORE_PASSWORD")
            keyAlias = System.getenv("CHIIKAWA_ANDROID_KEY_ALIAS") ?: "chiikawizator"
            keyPassword = System.getenv("CHIIKAWA_ANDROID_KEY_PASSWORD") ?: storePassword
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (signingPath != null) signingConfig = signingConfigs.getByName("distribution")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    sourceSets["main"].assets.srcDir("../../shared/assets")
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/uiAssets"))
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
val stageStudioUi by tasks.registering(Sync::class) {
    from("../../ui-dist")
    into(layout.buildDirectory.dir("generated/uiAssets/ui"))
}
tasks.named("preBuild") { dependsOn(stageStudioUi) }
dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
}
