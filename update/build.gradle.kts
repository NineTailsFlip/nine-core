plugins {
    id("com.android.library")
    kotlin("android")
}

// Updates from GitHub Releases for every NineTailsFlip app, run by the phone's Settings
// (NineUpdates): which installed apps declare nine.update.repo, their latest release's update.json
// (written by the release workflow), and the download and install through a PackageInstaller
// session. Also SetupChoices, the look chosen in the phone's first-time setup, which every app
// adopts. The per-app updater (Updates, UpdateActivity, updatesSection) is deprecated.
android {
    namespace = "io.github.ninetailsflip.update"
    compileSdk = 34

    defaultConfig {
        minSdk = 34
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        disable += "SetTextI18n"
        warningsAsErrors = true
        abortOnError = true
    }
}

dependencies {
    implementation(project(":core"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.13")
}

tasks.withType<Test> {
    jvmArgs(
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED",
    )
}
