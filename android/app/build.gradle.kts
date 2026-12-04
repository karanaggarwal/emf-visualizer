plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The dashboard is the same web/index.html the Mac app serves; copy it into the APK's assets.
val copyWeb by tasks.registering(Copy::class) {
    from(rootProject.file("../web"))
    into(layout.buildDirectory.dir("generated/emfassets/web"))
}

android {
    namespace = "local.emfvisualizer.probe"
    compileSdk = 35
    defaultConfig {
        applicationId = "local.emfvisualizer.probe"
        minSdk = 29
        targetSdk = 35
        versionCode = 4
        versionName = "0.3.1"
    }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/emfassets"))
    buildTypes {
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

tasks.named("preBuild") { dependsOn(copyWeb) }
