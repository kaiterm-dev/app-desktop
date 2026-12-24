plugins {
    alias(libs.plugins.android.library) apply false
    id("com.android.kotlin.multiplatform.library") version libs.versions.agp.get() apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.jetbrains.compose) apply false
    alias(libs.plugins.jetbrains.kotlin.plugin.serialization) apply false
}
