// The Deezer source module: Deezer's catalog from your own account (ARL cookie), MP3 128/320 or FLAC
// depending on the plan. Like :modules:jiosaavn it is plain Kotlin written against :modules:api only:
// no Android, no HTTP library. Every request goes through ModuleHost.http (Mochy's own client).
plugins {
    alias(libs.plugins.kotlin.serialization)
    id("kotlin")
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":modules:api"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    testImplementation(libs.junit)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}
