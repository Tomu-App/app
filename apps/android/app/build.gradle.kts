import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.variant.HasUnitTest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

private val apiUrl = "https://api.tomu.foo"
private val updateUrl = "https://tomu.foo/api/android/latest"

// The release version comes from -PreleaseVersion=1.2.3 (the workflow takes it from the tag). Absent: 1 / "1.0".
// versionCode = major * 10000 + minor * 100 + patch.
val releaseVersionRule = Regex("""^(\d+)\.(\d+)\.(\d+)(-[0-9A-Za-z.]+)?$""")
val releaseVersion = providers.gradleProperty("releaseVersion").orNull?.removePrefix("v")
val releaseVersionMatch = releaseVersion?.let { value ->
    releaseVersionRule.matchEntire(value)
        ?.takeIf { it.groupValues[2].toInt() <= 99 && it.groupValues[3].toInt() <= 99 }
        ?: throw GradleException(
            "releaseVersion '$value' is invalid: use MAJOR.MINOR.PATCH or MAJOR.MINOR.PATCH-suffix " +
                "(for example 1.2.3 or 1.2.3-rc1), with minor and patch at most 99.",
        )
}
val appVersionName = releaseVersion ?: "1.0"
val appVersionCode = releaseVersionMatch?.let {
    val (major, minor, patch) = it.destructured
    major.toInt() * 10000 + minor.toInt() * 100 + patch.toInt()
} ?: 1

// Signing inputs: keystore.properties next to settings.gradle.kts first, then the environment. Without all four the
// release build stays unsigned.
val keystoreProps = Properties().apply {
    providers.fileContents(rootProject.layout.projectDirectory.file("keystore.properties"))
        .asText.orNull?.let { load(it.reader()) }
}
fun signingInput(property: String, env: String): String? =
    keystoreProps.getProperty(property)?.takeIf { it.isNotBlank() }
        ?: providers.environmentVariable(env).orNull?.takeIf { it.isNotBlank() }
val signingStoreFile = signingInput("storeFile", "KEYSTORE_FILE")
val signingStorePassword = signingInput("storePassword", "KEYSTORE_PASSWORD")
val signingKeyAlias = signingInput("keyAlias", "KEY_ALIAS")
val signingKeyPassword = signingInput("keyPassword", "KEY_PASSWORD")
val hasReleaseSigning = listOf(
    signingStoreFile, signingStorePassword, signingKeyAlias, signingKeyPassword,
).all { it != null }

android {
    namespace = "foo.tomu"
    compileSdk {
        // Compose 1.13 needs a minor API level above 37.0.
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "foo.tomu"
        minSdk = 29
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "API_URL", "\"$apiUrl\"")
        buildConfigField("String", "UPDATE_URL", "\"$updateUrl\"")
        // Only the release build looks for updates, and debug when given a server to ask.
        buildConfigField("boolean", "UPDATE_CHECK", "false")
    }

    androidResources {
        // German and English only. Libraries bring more languages, and with one of those first in the system's list,
        // Android would show Tomu's English texts although German comes next.
        localeFilters += listOf("de", "en")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(signingStoreFile!!)
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // For a sync server of your own: -Ptomu.apiUrl=http://localhost:3000 and `adb reverse tcp:3000 tcp:3000`.
            // 10.0.2.2 works on emulators only below Android 17, which asks a permission for the local network.
            providers.gradleProperty("tomu.apiUrl").orNull?.let { buildConfigField("String", "API_URL", "\"$it\"") }
            providers.gradleProperty("tomu.updateUrl").orNull?.let {
                buildConfigField("String", "UPDATE_URL", "\"$it\"")
                buildConfigField("boolean", "UPDATE_CHECK", "true")
            }
        }
        release {
            // -Ptomu.updateCheck=false for a build whose store brings the updates, as Play does.
            val check = providers.gradleProperty("tomu.updateCheck").orNull != "false"
            buildConfigField("boolean", "UPDATE_CHECK", "$check")
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
        // The release build with the debug key and an id of its own, to measure the start on a device (README).
        create("perf") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".perf"
            buildConfigField("boolean", "UPDATE_CHECK", "false")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets {
        // Test vectors shared with the other clients, see protocol/README.md.
        getByName("androidTest").resources.directories.add("../../../protocol/vectors")
        // StringsTest compares the app's texts with the web app's.
        getByName("test").resources.directories.add("../../web/messages")
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // Silence JDK warnings from Robolectric's native loader. The second flag exists on JDK 23+ only.
                test.jvmArgs("--enable-native-access=ALL-UNNAMED")
                if (JavaVersion.current() >= JavaVersion.VERSION_23) {
                    test.jvmArgs("--sun-misc-unsafe-memory-access=allow")
                }
            }
        }
    }
}

// Guards the keep rule in src/main/keepRules: without it the release build crashes at start, which no other check
// runs into. R8 reports every class as "old.name -> new.name:", so the package of both names must be the same.
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val mapping = variant.artifacts.get(SingleArtifact.OBFUSCATION_MAPPING_FILE)
        tasks.register("checkReleasePackageNames") {
            inputs.file(mapping)
            doLast {
                val classLine = Regex("""^([^ #]\S*) -> (\S+):$""")
                val classes = mapping.get().asFile.readLines()
                    .mapNotNull { classLine.find(it)?.destructured }
                    .map { (old, new) -> old to new }
                    // R8's own name for a class it removed.
                    .filterNot { (_, new) -> new.startsWith("R8\$\$REMOVED\$\$") }
                check(classes.isNotEmpty()) { "no classes found in the R8 mapping" }
                val moved = classes.filter { (old, new) ->
                    old.substringBeforeLast('.', "") != new.substringBeforeLast('.', "")
                }
                check(moved.isEmpty()) {
                    "R8 moved ${moved.size} classes to another package, for example ${moved.first().first}. " +
                        "Is -keeppackagenames still in src/main/keepRules?"
                }
            }
        }
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { it.outputFileName.set("tomu-$appVersionName.apk") }
    }
}

// The groups of the libraries the release build bundles, one per line. LicencesTest finds each in the licence list.
abstract class WriteLibraryGroups : DefaultTask() {
    @get:Input
    abstract val root: Property<ResolvedComponentResult>

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun write() {
        val seen = mutableSetOf<ResolvedComponentResult>()
        val waiting = mutableListOf(root.get())
        while (waiting.isNotEmpty()) {
            val next = waiting.removeAt(waiting.lastIndex)
            if (!seen.add(next)) continue
            waiting += next.dependencies.filterIsInstance<ResolvedDependencyResult>().map { it.selected }
        }
        // Only what comes from a repository: the app's own modules are no libraries of others.
        val groups = seen.mapNotNull { (it.id as? ModuleComponentIdentifier)?.group }.toSortedSet()
        output.file("library-groups.txt").get().asFile.writeText(groups.joinToString("\n"))
    }
}

val writeLibraryGroups = tasks.register<WriteLibraryGroups>("writeLibraryGroups") {
    root.set(configurations.named("releaseRuntimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent })
}

androidComponents {
    onVariants { variant ->
        (variant as? HasUnitTest)?.unitTest?.sources?.resources
            ?.addGeneratedSourceDirectory(writeLibraryGroups, WriteLibraryGroups::output)
    }
}

room3 {
    schemaDirectory("$projectDir/schemas")
}

// Unit tests run on this computer, but the Android artifact of the bundled SQLite holds native libraries for
// Android only. Its JVM artifact of the same version has those for Windows, Linux and macOS.
configurations.configureEach {
    if (name.endsWith("UnitTestRuntimeClasspath")) {
        resolutionStrategy.dependencySubstitution {
            substitute(module("androidx.sqlite:sqlite-bundled-android"))
                .using(module("androidx.sqlite:sqlite-bundled-jvm:${libs.versions.sqlite.get()}"))
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.qrcodegen)
    implementation(libs.reorderable)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.sqlite.bundled)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(testFixtures(project(":core")))
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}