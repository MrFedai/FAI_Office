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
    }
    jvm("desktop")
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        // Tests run in Node; the browser test task would need a local Chrome for Karma.
        browser { testTask { enabled = false } }
        nodejs()
    }

    sourceSets {
        commonMain.dependencies { implementation(libs.kotlinx.coroutines.core) }
        commonTest.dependencies {
            implementation(libs.kotlin.test)
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain { kotlin.srcDir("src/jniMain/kotlin") }
        named("desktopMain") { kotlin.srcDir("src/jniMain/kotlin") }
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
val pdfiumTargetDir: Provider<String> =
    run {
        val release = pdfiumLock.getProperty("PDFIUM_DIR_NAME")
        val target = pdfiumHost ?: "none"
        providers
            .environmentVariable("FAI_PDFIUM_CACHE")
            .orElse(System.getProperty("user.home") + "/dev/cache/fai-office/pdfium")
            .map { "$it/$release/$target" }
    }

// tools/pdfium/fetch.sh without arguments: every pinned target, checked by SHA-256; nothing is downloaded when the
// cache already holds them.
val fetchPdfium by tasks.registering(Exec::class) {
    group = "native"
    description = "Downloads and checks the pinned PDFium prebuilts into the build cache (tools/pdfium/fetch.sh)."
    enabled = pdfiumHost != null
    commandLine("bash", rootProject.file("tools/pdfium/fetch.sh").absolutePath)
}

/** Configures and builds src/native with CMake, then puts the bridge and PDFium side by side in [outputDir]. */
abstract class BuildPdfBridge : DefaultTask() {
    @get:Inject abstract val exec: ExecOperations

    @get:Inject abstract val files: FileSystemOperations

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: DirectoryProperty

    @get:Input abstract val pdfiumDir: Property<String>

    @get:Input abstract val jdkHome: Property<String>

    @get:Internal abstract val cmakeDir: DirectoryProperty

    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun build() {
        val work = cmakeDir.get().asFile
        val pdfium = File(pdfiumDir.get())
        exec.exec {
            commandLine(
                listOf("cmake", "-S", sources.get().asFile.path, "-B", work.path) +
                    listOf("-DCMAKE_BUILD_TYPE=Release", "-DPDFIUM_DIR=${pdfium.path}", "-DJDK_HOME=${jdkHome.get()}"),
            )
        }
        exec.exec { commandLine("cmake", "--build", work.path, "--config", "Release") }
        val bridge = System.mapLibraryName("faipdf")
        val engine = System.mapLibraryName("pdfium")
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
    jdkHome.set(
        javaToolchains
            .launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) }
            .map { it.metadata.installationPath.asFile.absolutePath },
    )
    cmakeDir.set(layout.buildDirectory.dir("native/cmake-${pdfiumHost ?: "none"}"))
    outputDir.set(layout.buildDirectory.dir("native/${pdfiumHost ?: "none"}"))
}

tasks.named<Test>("desktopTest") {
    if (pdfiumHost != null) {
        dependsOn(buildPdfBridge)
        inputs.dir(buildPdfBridge.flatMap { it.outputDir })
        val dir = layout.buildDirectory.dir("native/$pdfiumHost")
        systemProperty("fai.pdfium.dir", dir.get().asFile.absolutePath)
        // On a machine that builds the bridge the render tests must not pass by finding no library.
        systemProperty("fai.pdfium.required", "true")
    }
}
