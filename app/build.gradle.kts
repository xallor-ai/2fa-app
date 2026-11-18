plugins {
    id("com.android.application")
    kotlin("plugin.compose")
}
val profileExtensions = providers.gradleProperty("profileExtensions").orElse("true").map { it.toBooleanStrict() }.get()

android {
    namespace = "com.xallor.app"
    compileSdk { version = release(37) { minorApiLevel = 0 } }
    defaultConfig {
        applicationId = "com.xallor.app"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0-dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val accountOrigin = providers.gradleProperty("accountOrigin").orElse("").get()
        buildConfigField("String", "ACCOUNT_ORIGIN", "\"${accountOrigin.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        buildConfigField("boolean", "PROFILE_EXTENSIONS", profileExtensions.toString())
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets["androidTest"].assets.directories += "../core/account/src/test/resources"
    sourceSets["main"].kotlin.directories += if (profileExtensions) "src/profileEnabled/java" else "src/profileDisabled/java"
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { resources.excludes += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") }
}

apply(from = rootProject.file("gradle/third-party.gradle"))
kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:otp"))
    implementation(project(":core:import"))
    implementation(project(":core:crypto"))
    implementation(project(":core:vault"))
    implementation(project(":core:backup"))
    implementation(project(":core:account"))
    implementation(project(":core:account-client"))
    implementation(project(":core:sync"))
    // Main uses modern cancellable-resume/Main APIs independently of profile extensions.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    if (profileExtensions) {
        implementation(project(":extension:profile-storage"))
        implementation(project(":provider:github"))
    }
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-process:2.11.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("com.google.zxing:core:3.5.4")
    implementation("androidx.camera:camera-camera2:1.6.2")
    implementation("androidx.camera:camera-lifecycle:1.6.2")
    implementation("androidx.camera:camera-view:1.6.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:6.1.3")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    // Compose's transitive 3.5.0 reflects InputManager.getInstance, removed in API 37.
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
    androidTestImplementation("com.squareup.okhttp3:okhttp:5.5.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
