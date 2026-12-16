import org.gradle.jvm.tasks.Jar
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI

plugins {
    kotlin("jvm") version "2.3.0"
}

group = "app.revanced.discover"
version = (findProperty("releaseVersion") as String?)?.removePrefix("v")?.ifBlank { null }
    ?: (findProperty("version") as String?)?.ifBlank { null }
    ?: "1.0.0"

val revancedCliVersion = "6.0.0"
val revancedCliUrl =
    "https://github.com/ReVanced/revanced-cli/releases/download/v$revancedCliVersion/revanced-cli-$revancedCliVersion-all.jar"

// Resolve revanced-cli.jar from REVANCED_CLI_JAR env var, or auto-download into build/revanced-cli/
val revancedCliJar: File = run {
    val envPath = System.getenv("REVANCED_CLI_JAR")?.takeIf { it.isNotBlank() }
    if (envPath != null && file(envPath).exists()) {
        file(envPath)
    } else {
        val cached = rootProject.layout.buildDirectory
            .file("revanced-cli/revanced-cli-$revancedCliVersion-all.jar")
            .get().asFile
        if (!cached.exists()) {
            cached.parentFile.mkdirs()
            logger.lifecycle("Downloading revanced-cli-$revancedCliVersion-all.jar...")
            URI(revancedCliUrl).toURL().openStream().use { input ->
                cached.outputStream().use { output -> input.copyTo(output) }
            }
        }
        cached
    }
}

fun findAndroidSdkDir(): File {
    val candidates = listOfNotNull(
        System.getenv("ANDROID_HOME"),
        System.getenv("ANDROID_SDK_ROOT"),
        "${System.getProperty("user.home")}/Library/Android/sdk",
        "${System.getProperty("user.home")}/Android/Sdk",
    ).map(::file)
    return candidates.firstOrNull { it.isDirectory }
        ?: error("Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT.")
}

fun findD8Binary(sdkDir: File): File {
    val isWin = System.getProperty("os.name").lowercase().contains("win")
    val binName = if (isWin) "d8.bat" else "d8"
    val buildToolsDir = File(sdkDir, "build-tools")
    val versions = buildToolsDir.listFiles { f -> f.isDirectory }
        ?.sortedByDescending { it.name }
        .orEmpty()
    for (verDir in versions) {
        val d8 = File(verDir, binName)
        if (d8.exists()) return d8
    }
    error("d8 not found under ${buildToolsDir.absolutePath}. Install Android SDK build-tools.")
}

fun findAndroidJar(sdkDir: File): File? {
    val platformsDir = File(sdkDir, "platforms")
    val versions = platformsDir.listFiles { f -> f.isDirectory && f.name.startsWith("android-") }
        ?.sortedByDescending { it.name.removePrefix("android-").substringBefore(".").toIntOrNull() ?: 0 }
        .orEmpty()
    return versions.map { File(it, "android.jar") }.firstOrNull { it.exists() }
}

dependencies {
    compileOnly(files(revancedCliJar))
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-Xcontext-parameters",
            "-Xskip-prerelease-check",
        )
    }
}

tasks.named<Jar>("jar") {
    archiveBaseName.set("gdiscover-revanced")
    archiveClassifier.set("jvm")
    manifest {
        attributes["Name"] = "Google Discover MicroG Patches"
        attributes["Description"] =
            "Side-by-side MicroG / ReVanced GmsCore Discover provider for third-party launchers on Google App 17.32+ / 17.83+"
        attributes["Version"] = project.version.toString()
        attributes["Timestamp"] = System.currentTimeMillis().toString()
        attributes["Source"] = "https://github.com/itseyesack/gdiscover-revanced"
        attributes["Author"] = "itseyesack"
        attributes["Contact"] = "https://github.com/itseyesack/gdiscover-revanced/issues"
        attributes["Website"] = "https://github.com/itseyesack/gdiscover-revanced"
        attributes["License"] = "GNU General Public License v3.0"
    }
}

val buildRvp by tasks.registering {
    group = "build"
    description = "Builds .rvp bundle containing both JVM .class files (revanced-cli) and classes.dex (ReVanced Manager)"
    val jarTask = tasks.named<Jar>("jar")
    val jvmJarFile = jarTask.map { it.archiveFile.get().asFile }
    val outRvpFile = layout.buildDirectory.file("libs/gdiscover-revanced-${project.version}.rvp")
    inputs.file(jvmJarFile)
    outputs.file(outRvpFile)
    dependsOn(jarTask)

    doLast {
        val srcJar = jvmJarFile.get()
        val rvpFile = outRvpFile.get().asFile
        srcJar.copyTo(rvpFile, overwrite = true)

        val dexOutDir = layout.buildDirectory.dir("revanced-dex").get().asFile
        dexOutDir.deleteRecursively()
        dexOutDir.mkdirs()

        val sdkDir = findAndroidSdkDir()
        val d8Binary = findD8Binary(sdkDir)
        val androidJar = findAndroidJar(sdkDir)

        val tempJar = dexOutDir.resolve("input.jar")
        rvpFile.copyTo(tempJar, overwrite = true)

        val d8Cmd = mutableListOf(
            d8Binary.absolutePath,
            "--release",
            "--min-api", "27",
            "--classpath", revancedCliJar.absolutePath,
            "--output", dexOutDir.absolutePath,
        )
        if (androidJar != null) {
            d8Cmd.addAll(listOf("--lib", androidJar.absolutePath))
        }
        d8Cmd.add(tempJar.absolutePath)

        val proc = ProcessBuilder(d8Cmd).inheritIO().start()
        val rc = proc.waitFor()
        tempJar.delete()
        require(rc == 0) { "d8 failed with exit code $rc" }

        val dexFiles = dexOutDir.listFiles { f -> f.name.endsWith(".dex") }?.sortedBy { it.name }.orEmpty()
        require(dexFiles.isNotEmpty()) { "d8 produced no .dex files in $dexOutDir" }

        // Merge classes*.dex into the .rvp archive so ReVanced Manager on Android can load it directly
        val zipProc = ProcessBuilder(
            listOf("zip", "-q", "-j", rvpFile.absolutePath) + dexFiles.map { it.absolutePath },
        ).inheritIO().start()
        val zrc = zipProc.waitFor()
        require(zrc == 0) { "zip failed with exit code $zrc" }

        logger.lifecycle("Built ReVanced patch bundle: ${rvpFile.absolutePath} (${dexFiles.size} dex file(s) merged)")
    }
}
