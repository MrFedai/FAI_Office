// Android entry point: activity, manifest, packaging. UI and logic come from :app.
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "org.faioffice.android"
    compileSdk =
        libs.versions.android.compileSdk
            .get()
            .toInt()
    // The NDK that built the PDF bridge (engines/pdf) also strips the native libraries while packaging.
    ndkVersion =
        libs.versions.android.ndk
            .get()
    defaultConfig {
        applicationId = "org.faioffice"
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
        targetSdk =
            libs.versions.android.targetSdk
                .get()
                .toInt()
        versionCode = 1
        versionName = "0.3.0"
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // R8 keeps the JNI methods of PdfiumNative (bound by name from libfaipdf.so) through the rule
            // "-keepclasseswithmembernames class * { native <methods>; }" of the default file.
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Device test (P4.1): the engine's common tests (TestPdf, PdfApiTest) run on the phone next to PdfiumDeviceTest.
    sourceSets.getByName("androidTest").kotlin.srcDir(rootProject.file("engines/pdf/src/commonTest/kotlin"))
}

kotlin { jvmToolchain(17) }

/**
 * PDFium and the JNI bridge for arm64-v8a, built by engines/pdf (buildPdfBridgeAndroid), laid out as a jniLibs
 * folder. Every variant takes it, so the APK carries lib/arm64-v8a/libpdfium.so and libfaipdf.so once, stored
 * uncompressed and 16 KB aligned (minSdk 29: no legacy packaging); ci/android.sh checks both.
 */
abstract class StagePdfJniLibs : DefaultTask() {
    @get:Inject abstract val files: FileSystemOperations

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libraries: DirectoryProperty

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun stage() {
        files.sync {
            from(libraries) { include("*.so") }
            into(outputDir.dir("arm64-v8a"))
        }
    }
}

val stagePdfJniLibs by tasks.registering(StagePdfJniLibs::class) {
    dependsOn(":engines:pdf:buildPdfBridgeAndroid")
    libraries.set(rootProject.layout.projectDirectory.dir("engines/pdf/build/native/android-arm64"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(stagePdfJniLibs, StagePdfJniLibs::outputDir)
    }
}

dependencies {
    implementation(project(":app"))
    implementation(libs.androidx.activity.compose)
    // :app takes the engine as an implementation detail; the device test calls it directly.
    androidTestImplementation(project(":engines:pdf"))
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlin.test.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}
