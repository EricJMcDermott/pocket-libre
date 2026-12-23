import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.roborazzi)
}

val thirdParty = rootDir.resolve("third_party")

abstract class FetchDeps : DefaultTask() {
    @get:InputFile abstract val manifest: RegularFileProperty
    @get:OutputDirectory abstract val target: DirectoryProperty
    @get:javax.inject.Inject abstract val archives: ArchiveOperations
    @get:javax.inject.Inject abstract val files: FileSystemOperations

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @TaskAction
    fun fetch() {
        val props = Properties().apply { manifest.get().asFile.inputStream().use(::load) }
        val root = target.get().asFile
        for (name in props.stringPropertyNames().filter { it.endsWith(".url") }.map { it.removeSuffix(".url") }.sorted()) {
            val file = root.resolve(props.getProperty("$name.file"))
            val expected = props.getProperty("$name.sha256")
            if (!file.exists() || sha256(file) != expected) {
                logger.lifecycle("Downloading ${props.getProperty("$name.url")}")
                file.parentFile.mkdirs()
                val part = File(file.path + ".part")
                URI(props.getProperty("$name.url")).toURL().openStream().use { i -> part.outputStream().use { o -> i.copyTo(o, 1 shl 20) } }
                val found = sha256(part)
                check(found == expected) { "$name: expected SHA-256 $expected, got $found" }
                file.delete()
                check(part.renameTo(file))
            }
            val unpack = props.getProperty("$name.unpack") ?: continue
            val dir = root.resolve(unpack)
            val stamp = dir.resolve(".sha256")
            if (stamp.exists() && stamp.readText() == expected) continue
            files.delete { delete(dir) }
            files.copy {
                from(archives.tarTree(if (file.name.endsWith(".bz2")) archives.bzip2(file) else archives.gzip(file)))
                into(dir)
                // Drop the archive's own top folder.
                eachFile { path = path.substringAfter('/') }
                includeEmptyDirs = false
            }
            stamp.writeText(expected)
        }
        files.copy {
            from(root.resolve("pyannote-segmentation-3-0/model.onnx"))
            into(root.resolve("assets/models"))
            rename { "pyannote-segmentation-3-0.onnx" }
        }
        // Everything in this folder ends up in the app, so a model that was dropped has to go.
        val wanted = props.stringPropertyNames().filter { it.endsWith(".file") }.map { root.resolve(props.getProperty(it)) } + root.resolve("assets/models/pyannote-segmentation-3-0.onnx")
        root.resolve("assets/models").listFiles().orEmpty().filter { it !in wanted }.forEach { it.delete() }
    }
}

val fetchDeps = tasks.register<FetchDeps>("fetchDeps") {
    group = "build setup"
    description = "Downloads the pinned native sources and models in deps.properties and checks their SHA-256."
    manifest.set(rootDir.resolve("deps.properties"))
    target.set(thirdParty)
}

// The release key lives outside the repository; see docs/BUILDING.md.
val signing = Properties().apply {
    val path = System.getenv("POCKETLIBRE_KEYSTORE_PROPERTIES")?.let(::File) ?: rootDir.resolve("keystore.properties")
    if (path.exists()) path.inputStream().use(::load)
}

android {
    namespace = "org.pocketlibre.android"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "org.pocketlibre.android"
        minSdk = 29
        targetSdk = 36
        versionCode = 3
        versionName = "1.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DWHISPER_DIR=${thirdParty.resolve("whisper.cpp-1.9.6")}",
                    "-DANDROID_STL=c++_shared",
                    "-DCMAKE_BUILD_TYPE=Release",
                )
                targets += "pocketwhisper"
            }
        }
        // Emulators are x86_64: `-PtestAbi=x86_64` builds a test APK for them.
        ndk { abiFilters += (providers.gradleProperty("testAbi").orNull ?: "arm64-v8a").split(",") }
    }

    signingConfigs {
        if (signing.containsKey("storeFile")) {
            create("release") {
                storeFile = File(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // The models are nearly all of the size, and shrinking can break the
            // native bridges in ways only a phone shows. What ships is what was tested.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    sourceSets {
        getByName("main") { assets.srcDir(thirdParty.resolve("assets")) }
        getByName("test") { kotlin.srcDir("../core/src/fakes/kotlin") }
        getByName("androidTest") { assets.srcDir("src/androidTest/assets") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources { noCompress += listOf("bin", "onnx") }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }
    packaging {
        // Whisper's CPU backends are found by listing the library folder, so
        // the libraries have to be unpacked at install.
        jniLibs {
            useLegacyPackaging = true
            pickFirsts += "**/libc++_shared.so"
        }
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/**", "DebugProbesKt.bin")
    }
    lint {
        abortOnError = true
        warningsAsErrors = false
        // The pinned versions are deliberate.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
        baseline = null
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "3g"
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                it.systemProperty("native.host.dir", layout.buildDirectory.dir("host-native").get().asFile.path)
                it.systemProperty("models.dir", thirdParty.resolve("assets/models").path)
                it.systemProperty("java.library.path", layout.buildDirectory.dir("host-native").get().asFile.path)
                it.systemProperty("companion.src", rootDir.parentFile.resolve("src").path)
                it.systemProperty("fixtures.dir", rootDir.resolve("fixtures").path)
                providers.gradleProperty("nativeTests").orNull?.let { v ->
                    it.systemProperty("native.tests", v)
                    it.inputs.dir(layout.buildDirectory.dir("host-native"))
                    it.testLogging.showStandardStreams = true
                }
                providers.gradleProperty("speechDir").orNull?.let { v -> it.systemProperty("speech.dir", v) }
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.addAll("-opt-in=androidx.compose.material3.ExperimentalMaterial3Api", "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi")
    }
}

ksp { arg("room.schemaLocation", projectDir.resolve("schemas").path) }

dependencies {
    implementation(project(":core"))
    implementation(files(thirdParty.resolve("sherpa-onnx-1.13.8.aar")) { builtBy(fetchDeps) })

    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)
    implementation(libs.coroutines.android)

    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.room.testing)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.androidx.uiautomator)
    androidTestImplementation(libs.coroutines.test)
}

tasks.named("preBuild") { dependsOn(fetchDeps) }
tasks.configureEach { if (name.startsWith("configureCMake") || name.startsWith("buildCMake")) dependsOn(fetchDeps) }
