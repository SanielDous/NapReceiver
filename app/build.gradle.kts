import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.artifacts.result.ResolvedVariantResult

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

// The big run (.github/workflows/big-run.yml, e2e/big-run/README.md). -PbigRun adds the test classes
// that only the big run starts (the soak, the steps of the real lifecycle, the listener that keeps
// the evidence of a failure) from src/androidTestBigRun; without it they are not even built, so the
// pull request runs neither run nor skip them. -PcounterProof=<fault> builds a debug build that is
// broken on purpose (src/debug/kotlin/.../Faults.kt); the release build has no such switch
// (src/release/kotlin/.../Faults.kt, checked by e2e/big-run/check-no-faults.sh).
val bigRun: Boolean = providers.gradleProperty("bigRun").map { it == "true" }.getOrElse(false)
val counterProof: String = providers.gradleProperty("counterProof").getOrElse("")
require(counterProof.matches(Regex("[a-z-]*"))) { "counterProof must be a fault name such as alarm-silent, not '$counterProof'" }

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
            // The counter-proof of the big run: which fault this build has on purpose, none by
            // default. Only the debug build has the field; see Faults.kt.
            buildConfigField("String", "FAULT", "\"${if (counterProof.isEmpty()) "" else "counterproof:$counterProof"}\"")
        }
        release {
            // Issue #417, spec R11: R8 removes unused code and resources, optimises and obfuscates.
            // What must keep its name, and why, is in proguard-rules.pro. No resource is looked up by
            // name (no getIdentifier, no android.resource address), so unused ones can go; assets stay.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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

    if (bigRun) {
        sourceSets.getByName("androidTest").kotlin.srcDir("src/androidTestBigRun/kotlin")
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

// Issue #262 (question 4), spec O2b: the page "Licences" in the settings lists the libraries of the
// release build from src/main/assets/licences/libraries.txt. This check keeps that list true: it
// fails when a module of the runtime classpath of fossRelease or playRelease has no line there, or
// a line names a module neither of them has any more. It runs before every build of the app
// (preBuild), so every pull request runs it, and with `check`. `./gradlew :app:updateLicences`
// rewrites the list to match the release build (review of PR 282: an update of a library that adds
// or drops modules, a Dependabot pull request for example, is one command): a new module takes the
// name and licence of a listed module of its group; one of an unknown group gets "?" and fails
// until a person fills in its name and licence.
abstract class CheckLicences : DefaultTask() {
    /** Rewrite libraries.txt to match the release build instead of only comparing (updateLicences). */
    @get:Input
    abstract val update: Property<Boolean>

    @get:Input
    abstract val fossRelease: Property<ResolvedComponentResult>

    @get:Input
    abstract val playRelease: Property<ResolvedComponentResult>

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val licences: DirectoryProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val inBuild = modules(fossRelease.get()) + modules(playRelease.get())
        val folder = licences.get().asFile
        if (update.get()) rewrite(folder.resolve("libraries.txt"), inBuild)
        val listed = mutableMapOf<String, String>()
        val problems = mutableListOf<String>()
        folder.resolve("libraries.txt").readLines().forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val parts = line.split("|").map(String::trim)
            val module = parts[0]
            // A work copied into the app (the Material icons), not a module: listed, but not compared.
            val bundled = module.startsWith("bundled/")
            when {
                parts.size != 3 || parts.any(String::isEmpty) || (!bundled && module.count { it == ':' } != 1) ->
                    problems += "line ${index + 1} is not 'group:name | name | licence': $raw"
                module in listed -> problems += "line ${index + 1} lists $module a second time"
                !folder.resolve(parts[2] + ".txt").isFile ->
                    problems += "line ${index + 1}: no text for the licence ${parts[2]} (${parts[2]}.txt)"
                bundled -> Unit
                else -> listed[module] = parts[2]
            }
        }
        val missing = (inBuild - listed.keys).sorted()
        val extra = (listed.keys - inBuild).sorted()
        if (missing.isNotEmpty()) {
            problems += "modules of the release build without a line in libraries.txt (add them, with their licence):\n" +
                missing.joinToString("\n") { "    $it | ? | ?" }
        }
        if (extra.isNotEmpty()) {
            problems += "lines for modules the release build no longer has (remove them):\n" +
                extra.joinToString("\n") { "    $it" }
        }
        if (problems.isNotEmpty()) {
            throw GradleException(
                "The list of licences (app/src/main/assets/licences/libraries.txt) does not match the release build " +
                    "(fossRelease, playRelease).\n" + problems.joinToString("\n") +
                    "\nTo fix it, run ./gradlew :app:updateLicences: it adds the new modules with the name and " +
                    "licence of their group and removes the lost ones; fill in each line it leaves with \"?\" by hand " +
                    "(the library's name and the SPDX id of its licence, with its text as <id>.txt next to the list)." +
                    "\nAll ${inBuild.size} modules of the release build:\n" + inBuild.sorted().joinToString("\n") { "    $it" },
            )
        }
        report.get().asFile.writeText(inBuild.sorted().joinToString("\n", postfix = "\n"))
    }

    /**
     * Writes [list] anew for the modules [inBuild]: the comments at its top and the works copied into
     * the app stay, lines of modules no longer in the build go, and a new module takes the name and
     * licence of the listed module of its group with the longest common beginning, or "?" for both.
     */
    private fun rewrite(list: java.io.File, inBuild: Set<String>) {
        val raw = list.readLines()
        val header = raw.takeWhile { it.isBlank() || it.trim().startsWith("#") }
        val entries = raw.drop(header.size).map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { it.split("|").map(String::trim) }.filter { it.size == 3 }
        val (bundled, modules) = entries.partition { it[0].startsWith("bundled/") }
        val known = modules.associateBy { it[0] }
        fun guess(module: String): List<String> {
            val group = module.substringBefore(':')
            val near = known.values.filter { it[0].substringBefore(':') == group }
                .maxByOrNull { it[0].commonPrefixWith(module).length }
            return listOf(module, near?.get(1) ?: "?", near?.get(2) ?: "?")
        }
        val lines = inBuild.sorted().map { known[it] ?: guess(it) } + bundled
        // The column of the list as written by hand, wider when a longer module comes.
        val width = maxOf(LIST_COLUMN, lines.maxOf { it[0].length } + 1)
        list.writeText(
            (header + lines.map { "${it[0].padEnd(width)}| ${it[1]} | ${it[2]}" }).joinToString("\n", postfix = "\n"),
        )
    }

    /** group:name of every external module the graph reaches, without platforms (BOMs), which carry no code. */
    private fun modules(root: ResolvedComponentResult): Set<String> {
        val seen = mutableSetOf<ResolvedComponentResult>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val component = queue.removeFirst()
            if (!seen.add(component)) continue
            component.dependencies
                .filterIsInstance<ResolvedDependencyResult>()
                .filter { !it.isConstraint }
                .forEach { queue.add(it.selected) }
        }
        return seen
            .filter { component -> component.variants.none { it.category() in PLATFORMS } }
            .mapNotNull { it.id as? ModuleComponentIdentifier }
            .map { "${it.group}:${it.module}" }
            .toSet()
    }

    private fun ResolvedVariantResult.category(): String? =
        attributes.keySet().firstOrNull { it.name == "org.gradle.category" }?.let { attributes.getAttribute(it)?.toString() }

    private companion object {
        val PLATFORMS = setOf("platform", "enforced-platform")
        const val LIST_COLUMN = 58
    }
}

val checkLicences = tasks.register<CheckLicences>("checkLicences") {
    group = "verification"
    description = "Checks that assets/licences/libraries.txt lists exactly the modules of the release build."
    update.set(false)
    fossRelease.set(configurations.named("fossReleaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent })
    playRelease.set(configurations.named("playReleaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent })
    licences.set(layout.projectDirectory.dir("src/main/assets/licences"))
    report.set(layout.buildDirectory.file("reports/licences/release-modules.txt"))
}

tasks.register<CheckLicences>("updateLicences") {
    group = "verification"
    description = "Rewrites assets/licences/libraries.txt to list exactly the modules of the release build."
    update.set(true)
    fossRelease.set(configurations.named("fossReleaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent })
    playRelease.set(configurations.named("playReleaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent })
    licences.set(layout.projectDirectory.dir("src/main/assets/licences"))
    report.set(layout.buildDirectory.file("reports/licences/release-modules-updated.txt"))
    outputs.upToDateWhen { false }
}

tasks.named("preBuild") { dependsOn(checkLicences) }
tasks.named("check") { dependsOn(checkLicences) }
