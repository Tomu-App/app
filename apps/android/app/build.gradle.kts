import com.android.build.api.artifact.SingleArtifact

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

private val apiUrl = "https://api.tomu.foo"

android {
    namespace = "foo.tomu"
    compileSdk {
        // Compose 1.13 needs a minor API level above 37.0.
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "foo.tomu"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "API_URL", "\"$apiUrl\"")
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // For a sync server of your own: -Ptomu.apiUrl=http://localhost:3000 and `adb reverse tcp:3000 tcp:3000`.
            // 10.0.2.2 works on emulators only below Android 17, which asks a permission for the local network.
            providers.gradleProperty("tomu.apiUrl").orNull?.let { buildConfigField("String", "API_URL", "\"$it\"") }
        }
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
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

// A network security config cannot include another file, so the release and the debug one both list the trust
// anchors. Every build checks that they still agree.
val checkTrustAnchors = tasks.register("checkTrustAnchors") {
    val configs = listOf("main", "debug").map { file("src/$it/res/xml/network_security_config.xml") }
    inputs.files(configs)
    doLast {
        val anchors = configs.map { config ->
            val xml = config.readText()
                .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
                .replace(Regex("\\s+"), "")
            Regex("<trust-anchors>.*?</trust-anchors>").findAll(xml).map { it.value }.toList()
        }
        check(anchors.first().isNotEmpty() && anchors.distinct().size == 1) {
            "The <trust-anchors> of src/main and src/debug res/xml/network_security_config.xml differ: change both."
        }
    }
}
tasks.named("preBuild") { dependsOn(checkTrustAnchors) }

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
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.sqlite.bundled)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(testFixtures(project(":core")))
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}