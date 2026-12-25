// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.animalsniffer) apply false
    // AGP 9 has built-in Kotlin. Having the Kotlin plugin of this version on the classpath
    // (the JVM one for :core) pins the Kotlin version that :app is compiled with.
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}