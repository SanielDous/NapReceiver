plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Spec R1 and R3: the release workflow passes the version that semantic-release computed
// (-PappVersion=1.4.2). Every other build uses the fallback. See docs/releasing.md.
val appVersion: String = providers.gradleProperty("appVersion").getOrElse("0.1.0")

// Spec R3: 1.4.2 -> 10402. The code only grows as long as minor and patch stay below 100.
val appVersionCode: Int = run {
    val parts = Regex("""(\d+)\.(\d+)\.(\d+)""").matchEntire(appVersion)?.groupValues?.drop(1)
        ?.map(String::toInt)
        ?: error("appVersion must look like 1.4.2, not '$appVersion'")
    val (major, minor, patch) = parts
    require(minor < 100 && patch < 100) {
        "appVersion $appVersion does not fit the versionCode scheme major * 10000 + minor * 100 + patch"
    }
    major * 10000 + minor * 100 + patch
}

// Issue #142: the commit the app was built from, named in the log when monitoring starts. The
// pipeline builds a pull request from a merge commit that is on no branch, so it passes the head of
// the pull request in NAPRECEIVER_COMMIT. Otherwise git tells, with "-dirty" for changed files; a
// build outside a git checkout says "unknown".
fun git(vararg args: String): String = runCatching {
    providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim()
}.getOrDefault("")

val gitCommit: String = providers.environmentVariable("NAPRECEIVER_COMMIT").orNull?.trim()?.takeIf { it.isNotEmpty() }?.take(12)
    ?: git("rev-parse", "--short=12", "HEAD").takeIf { it.isNotEmpty() }
        ?.let { commit -> if (git("status", "--porcelain", "--untracked-files=no").isNotEmpty()) "$commit-dirty" else commit }
    ?: "unknown"

// Release signing only from the secrets of the release workflow; the keystore never lies in the
// repository. Without them a release build stays unsigned. It never falls back to the debug key.
val releaseKeystoreFile: String? =
    providers.environmentVariable("NAPRECEIVER_KEYSTORE_FILE").orNull?.takeIf { it.isNotBlank() }

// Issue #230, spec O10: the languages the app has texts in, as BCP 47 tags: the language of
// values/ from res/resources.properties, and one per folder values-<language>[-r<region>][-...]/ with
// a strings.xml (values-de -> de, values-pt-rBR -> pt-BR, values-b+es+419 -> es-419). A folder whose
// first qualifier is no language (values-night, values-sw600dp, values-car) adds none. AppLanguagesTest
// compares them with the list that generateLocaleConfig hands to Android, so that no language is
// missing from Settings -> Apps -> App languages and none is listed that the app has no texts for.
val appLanguages: List<String> = run {
    val res = file("src/main/res")
    val default = res.resolve("resources.properties").readLines()
        .firstNotNullOfOrNull { Regex("""\s*unqualifiedResLocale\s*=\s*(\S+)\s*""").matchEntire(it)?.groupValues?.get(1) }
        ?: error("src/main/res/resources.properties names no unqualifiedResLocale")
    // The qualifiers of three letters or fewer that are no language (UI mode "car", "hdr").
    val notLanguages = setOf("car", "hdr")
    val language = Regex("""([a-z]{2,3})(?:-r([A-Z]{2}|[0-9]{3}))?(?:-.*)?""")
    val qualified = res.listFiles().orEmpty()
        .filter { it.isDirectory && it.name.startsWith("values-") && it.resolve("strings.xml").isFile }
        .mapNotNull { folder ->
            val qualifiers = folder.name.removePrefix("values-")
            if (qualifiers.startsWith("b+")) {
                qualifiers.removePrefix("b+").substringBefore('-').replace('+', '-')
            } else {
                language.matchEntire(qualifiers)
                    ?.takeIf { it.groupValues[1] !in notLanguages }
                    ?.let { match -> listOf(match.groupValues[1], match.groupValues[2]).filter(String::isNotEmpty).joinToString("-") }
            }
        }
    (listOf(default) + qualified).distinct().sorted()
}

android {
    namespace = "io.github.sanieldous.napreceiver"

    compileSdk {
        // The current Compose libraries need the 37.1 APIs or newer. targetSdk stays 37.
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "io.github.sanieldous.napreceiver"
        // Spec section 4: installable from Android 13, tested on the latest three versions.
        minSdk = 33
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GIT_COMMIT", "\"$gitCommit\"")
        // Comma-separated, because BuildConfig takes plain values best.
        buildConfigField("String", "APP_LANGUAGES", "\"${appLanguages.joinToString(",")}\"")
    }

    // Issue #230, spec O10: Android offers the app under Settings -> Apps -> App languages, in
    // every variant. The list comes from the values-* folders and res/resources.properties.
    androidResources {
        generateLocaleConfig = true
    }

    // Issue #230: Google Play installs from a bundle only the languages of the phone's settings
    // unless told otherwise; a language chosen for the app alone would lack its texts until Play
    // fetched it, and the app never goes online itself. So every language ships in the base APK
    // (developer.android.com/guide/app-bundle/configure-base, "Handling language changes").
    bundle {
        language {
            enableSplit = false
        }
    }

    signingConfigs {
        // A fixed debug key in the repository, so that debug builds from the pipeline and from any
        // developer machine can be installed over each other. It protects nothing and is not secret.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (releaseKeystoreFile != null) {
            create("release") {
                storeFile = file(releaseKeystoreFile)
                storePassword = providers.environmentVariable("NAPRECEIVER_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("NAPRECEIVER_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("NAPRECEIVER_KEY_PASSWORD").get()
            }
        }
    }

    buildTypes {
        debug {
            // Spec 12.6: debug and release builds can be installed side by side.
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    // Spec M9: both distribution variants exist from the start. They are identical in function (M6):
    // the price of the play variant is set in the Play Console, not in the code (M7).
    flavorDimensions += "distribution"
    productFlavors {
        create("foss") {
            dimension = "distribution"
        }
        create("play") {
            dimension = "distribution"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // Issue #142: version and variant in the head of the log file.
        buildConfig = true
    }

    // F-Droid: no encrypted dependency metadata blob in the APK.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.rtsp)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.ui)

    // Spec section 13: end-to-end tests in the emulator against the test camera in e2e/.
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    // An empty activity for tests that show a single screen, in debug builds only.
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
