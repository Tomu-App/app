import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The part of the app that needs no Android: protocol, reducers, sync engine and client API.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.animalsniffer)
    `java-test-fixtures`
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

// Test vectors shared with the other clients, see protocol/README.md.
sourceSets {
    test {
        resources.srcDir("../../../protocol/vectors")
    }
}

// This module is compiled against the JDK, which has more than Android 10. Android lint does not check the API level
// of a JVM module, so the compiled classes are checked against the signatures of API 29 instead.
animalsniffer {
    // Only what ships: the tests run on this computer's JDK.
    sourceSets = listOf(project.sourceSets.main.get())
}

// `./gradlew lint`, as CI runs it, includes the check.
tasks.register("lint") {
    group = "verification"
    description = "Checks that no API above Android 10 is used."
    dependsOn("animalsnifferMain")
}

testing {
    suites {
        // Runs against the real server, so it is deliberately not part of `check`.
        register<JvmTestSuite>("integrationTest") {
            useJUnit(libs.versions.junit)
            dependencies {
                implementation(project())
                implementation(testFixtures(project()))
            }
            targets.configureEach {
                testTask.configure {
                    // The server is not a declared input, so an earlier result would leave a server change untested.
                    outputs.upToDateWhen { false }
                    outputs.cacheIf { false }
                }
            }
        }
    }
}

dependencies {
    // api: the public client API has StateFlow and suspend functions, so :app needs coroutines.
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    // api: OkHttpTransport takes an OkHttpClient in its public constructor.
    api(libs.okhttp)

    testFixturesApi(libs.junit)
    testFixturesApi(libs.kotlinx.coroutines.test)
    testFixturesImplementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)

    signature(variantOf(libs.android.api29.signature) { artifactType("signature") })
}
