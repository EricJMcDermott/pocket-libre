plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

kotlin { jvmToolchain(21) }

// The same inference source as in the phone app, compiled against the desktop build of the runtime.
kotlin.sourceSets["main"].kotlin.srcDir("../engine/src/main/kotlin")

application { mainClass.set("org.pocketlibre.todotest.evaluate.MainKt") }

dependencies {
    implementation(project(":core"))
    implementation(libs.litertlm.jvm)
    implementation(libs.coroutines.core)
}
