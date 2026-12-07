plugins {
    alias(libs.plugins.android.application) apply false
    // AGP 9.x has built-in Kotlin; declaring kotlin-jvm pins Kotlin 2.3.21 on the shared classpath.
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
