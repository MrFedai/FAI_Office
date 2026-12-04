// PDF engine (PHASE4_PLAN P4.1): PDFium behind one Kotlin API. commonMain holds the API, src/jniMain the JNI binding
// shared by Android and the desktop JVM (one folder compiled into both), wasmJsMain the "not available" stub until
// Phase 10. The C bridge (src/native) is built with CMake against the pinned PDFium prebuilt (tools/pdfium).
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import java.util.Properties
import javax.inject.Inject

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
}

kotlin {
    jvmToolchain(17)
    android {
        namespace = "org.faioffice.engines.pdf"
        compileSdk =
            libs.versions.android.compileSdk
                .get()
                .toInt()
        minSdk =
            libs.versions.android.minSdk
                .get()
                .toInt()
        withHostTest {}
        // The bridge calls ReaderSource.read by name (FPDF_LoadCustomDocument): R8 in the APK must keep it.
        optimization {
            consumerKeepRules.apply {
                publish = true
                file("proguard-consumer.pro")
            }
        }
    }
    jvm("desktop")
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        // Tests run in Node; the browser test task would need a local Chrome for Karma.
        browser { testTask { enabled = false } }
        nodejs()
    }

    sourceSets {
        commonMain.dependencies {
            // The API opens a Phase 3 FileRef through FileAccess.readRandom (P4.2).
            api(project(":core"))
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain { kotlin.srcDir("src/jniMain/kotlin") }
        named("desktopMain") { kotlin.srcDir("src/jniMain/kotlin") }
        // The corpus contract suite (P4.2), one source for the desktop JVM and the Android host JVM.
        named("desktopTest") { kotlin.srcDir("src/jniTest/kotlin") }
        named("androidHostTest") { kotlin.srcDir("src/jniTest/kotlin") }
    }
}

// ---- Native bridge (desktop) -------------------------------------------------------------------------------------
// PDFium target of this build machine, as tools/pdfium names it; null where no desktop PDFium is built (macOS, ARM,
// and Windows while it is deferred). The app then answers "not available".
val osName: String = System.getProperty("os.name").lowercase()
val osArch: String = System.getProperty("os.arch").lowercase()
val pdfiumHost: String? = if (osName.startsWith("linux") && osArch in setOf("amd64", "x86_64")) "linux-x64" else null
val pdfiumLock =
    Properties().apply { rootProject.file("tools/pdfium/pdfium.lock").reader().use { load(it) } }

// Lambdas below capture locals only: a script property in a task's lazy value breaks the configuration cache.
val pdfiumCacheDir: Provider<String> =
    run {
        val release = pdfiumLock.getProperty("PDFIUM_DIR_NAME")
        providers
            .environmentVariable("FAI_PDFIUM_CACHE")
            .orElse(System.getProperty("user.home") + "/dev/cache/fai-office/pdfium")
            .map { "$it/$release" }
    }
val pdfiumTargetDir: Provider<String> =
    run {
        val target = pdfiumHost ?: "none"
        pdfiumCacheDir.map { "$it/$target" }
    }

// tools/pdfium/fetch.sh without arguments: every pinned target, checked by SHA-256; nothing is downloaded when the
// cache already holds them.
val fetchPdfium by tasks.registering(Exec::class) {
    group = "native"
    description = "Downloads and checks the pinned PDFium prebuilts into the build cache (tools/pdfium/fetch.sh)."
    enabled = pdfiumHost != null
    commandLine("bash", rootProject.file("tools/pdfium/fetch.sh").absolutePath)
}

/**
 * Configures and builds src/native with CMake (extra arguments in [cmakeArgs]: the JDK on the desktop, the NDK
 * toolchain for Android), then puts the bridge and PDFium side by side in [outputDir].
 */
abstract class BuildPdfBridge : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations

    @get:Inject abstract val files: FileSystemOperations

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: DirectoryProperty

    @get:Input abstract val pdfiumDir: Property<String>

    @get:Input abstract val cmakeArgs: ListProperty<String>

    /** File names of the bridge and of PDFium for the target (not the build machine's when cross-compiling). */
    @get:Input abstract val bridgeName: Property<String>

    @get:Input abstract val engineName: Property<String>

    @get:Internal abstract val cmakeDir: DirectoryProperty

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val work = cmakeDir.get().asFile
        val pdfium = File(pdfiumDir.get())
        exec.exec {
            commandLine(
                listOf("cmake", "-S", sources.get().asFile.path, "-B", work.path) +
                    listOf("-DCMAKE_BUILD_TYPE=Release", "-DPDFIUM_DIR=${pdfium.path}") + cmakeArgs.get(),
            )
        }
        exec.exec { commandLine("cmake", "--build", work.path, "--config", "Release") }
        val bridge = bridgeName.get()
        val engine = engineName.get()
        files.sync {
            from(work) { include(bridge) }
            from(pdfium.resolve("lib")) { include(engine) }
            into(outputDir)
        }
        val out = outputDir.get().asFile
        check(out.resolve(bridge).isFile && out.resolve(engine).isFile) { "no $bridge or $engine in $out" }
        println("PDF bridge: $out/$bridge with $engine (PDFium ${pdfium.path})")
    }
}

// build/native/<target>/ holds libfaipdf.so + libpdfium.so: desktop tests load them from there, and
// app/build.gradle.kts copies them into the app's resources (packaged app and :app:run).
val buildPdfBridge by tasks.registering(BuildPdfBridge::class) {
    group = "native"
    description = "Builds the JNI bridge libfaipdf for this desktop against the pinned PDFium."
    enabled = pdfiumHost != null
    dependsOn(fetchPdfium)
    sources.set(layout.projectDirectory.dir("src/native"))
    pdfiumDir.set(pdfiumTargetDir)
    cmakeArgs.add(
        javaToolchains
            .launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) }
            .map { "-DJDK_HOME=${it.metadata.installationPath.asFile.absolutePath}" },
    )
    bridgeName.set(System.mapLibraryName("faipdf"))
    engineName.set(System.mapLibraryName("pdfium"))
    cmakeDir.set(layout.buildDirectory.dir("native/cmake-${pdfiumHost ?: "none"}"))
    outputDir.set(layout.buildDirectory.dir("native/${pdfiumHost ?: "none"}"))
}

// Desktop tests and Android host tests both run on this machine's JVM, so both load the desktop bridge: the corpus
// contract suite (src/jniTest) runs on each. The Android engine itself (createPdfEngine) still finds no library on
// the host and answers "not available" (AndroidHostPdfEngineTest).
val corpusDir: File = rootProject.file("corpus/pdf")

// The corpus is written by corpus/pdf/generate.py and committed; before the corpus tests this checks that the
// committed files are exactly what the script writes (regenerate: python3 corpus/pdf/generate.py).
val checkPdfCorpus by tasks.registering(Exec::class) {
    group = "verification"
    description = "Checks that corpus/pdf matches corpus/pdf/generate.py."
    inputs.dir(corpusDir).withPathSensitivity(PathSensitivity.RELATIVE)
    commandLine("python3", File(corpusDir, "generate.py").absolutePath, "--check")
}

tasks.withType<Test>().matching { it.name == "desktopTest" || it.name == "testAndroidHostTest" }.configureEach {
    dependsOn(checkPdfCorpus)
    inputs.dir(corpusDir).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("pdfCorpus")
    systemProperty("fai.corpus.pdf", corpusDir.absolutePath)
    if (pdfiumHost != null) {
        dependsOn(buildPdfBridge)
        inputs.dir(buildPdfBridge.flatMap { it.outputDir })
        val dir = layout.buildDirectory.dir("native/$pdfiumHost")
        systemProperty("fai.pdfium.dir", dir.get().asFile.absolutePath)
        // On a machine that builds the bridge the render and corpus tests must not pass by finding no library.
        systemProperty("fai.pdfium.required", "true")
    }
}

// ---- Native bridge (Android) -------------------------------------------------------------------------------------
// The same C source for arm64-v8a, built with the pinned NDK (android-ndk in gradle/libs.versions.toml) of the
// Android SDK ($ANDROID_HOME, else $ANDROID_SDK_ROOT). build/native/android-arm64/ then holds libfaipdf.so and
// libpdfium.so; androidApp/build.gradle.kts packages them into the APK (lib/arm64-v8a). The KMP Android library
// plugin has no native build or jniLibs of its own, so the app module, which builds the APK, is where they enter.
// Android host tests (JVM) load neither and check the "not available" answer (src/androidHostTest).
val androidAbi = "arm64-v8a"
val ndkDir: Provider<String> =
    run {
        val version =
            libs.versions.android.ndk
                .get()
        providers
            .environmentVariable("ANDROID_HOME")
            .orElse(providers.environmentVariable("ANDROID_SDK_ROOT"))
            .orElse("")
            .map { sdk -> if (sdk.isEmpty()) "(no ANDROID_HOME)/ndk/$version" else "$sdk/ndk/$version" }
    }

val fetchPdfiumAndroid by tasks.registering(Exec::class) {
    group = "native"
    description = "Downloads and checks the pinned PDFium prebuilt for Android arm64 (tools/pdfium/fetch.sh)."
    commandLine("bash", rootProject.file("tools/pdfium/fetch.sh").absolutePath, "android-arm64")
}

val buildPdfBridgeAndroid by tasks.registering(BuildPdfBridge::class) {
    group = "native"
    description = "Builds the JNI bridge libfaipdf for Android $androidAbi with the NDK against the pinned PDFium."
    dependsOn(fetchPdfiumAndroid)
    sources.set(layout.projectDirectory.dir("src/native"))
    pdfiumDir.set(pdfiumCacheDir.map { "$it/android-arm64" })
    // Locals only in the lambda below (configuration cache), as above.
    val abi = androidAbi
    val platform =
        "android-" +
            libs.versions.android.minSdk
                .get()
    cmakeArgs.addAll(
        ndkDir.map { ndk ->
            val toolchain = File(ndk, "build/cmake/android.toolchain.cmake")
            check(toolchain.isFile) {
                "no NDK toolchain at $toolchain: sdkmanager \"ndk;${ndk.substringAfterLast('/')}\" installs it"
            }
            // 16 KB pages: NDK r28 links that way by default; CMakeLists.txt also passes max-page-size itself.
            listOf(
                "-DCMAKE_TOOLCHAIN_FILE=${toolchain.path}",
                "-DANDROID_ABI=$abi",
                "-DANDROID_PLATFORM=$platform",
                "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
            )
        },
    )
    bridgeName.set("libfaipdf.so")
    engineName.set("libpdfium.so")
    cmakeDir.set(layout.buildDirectory.dir("native/cmake-android-arm64"))
    outputDir.set(layout.buildDirectory.dir("native/android-arm64"))
}
