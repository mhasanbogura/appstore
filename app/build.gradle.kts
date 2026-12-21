import java.io.File
import java.security.KeyStore

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.roborazzi)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.mahmuduls.appstore"
    minSdk = 24
    targetSdk = 36
    versionCode = getVersionCode()
    versionName = getVersionName()

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  signingConfigs {
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("debugConfig")
    }
    debug {
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
}

// ---------------------------------------------------------------------------
// Keystore self-heal: `gradlew fixKeystore`
// The debug keystore lives in the project root and is synced between machines
// (e.g. via Google Drive), so it can go missing or get corrupted. This task
// validates it and regenerates it automatically when unreadable, so builds
// never fail with "keystore not found" / "failed to load keystore".
// It runs automatically before every build (preBuild depends on it).
// NOTE: regenerating changes the signing key - apps installed with the old
// key can no longer be updated in place (reinstall instead).
// ---------------------------------------------------------------------------
val debugKeystoreFile = rootProject.file("debug.keystore")
val debugStorePassword = "android"
val debugKeyAlias = "androiddebugkey"

fun isKeystoreValid(file: File, storePassword: String, alias: String): Boolean {
    if (!file.isFile || file.length() == 0L) return false
    for (type in listOf("PKCS12", "JKS")) {
        try {
            val ks = KeyStore.getInstance(type)
            file.inputStream().use { ks.load(it, storePassword.toCharArray()) }
            if (ks.containsAlias(alias) && ks.isKeyEntry(alias)) return true
        } catch (_: Exception) {
            // wrong format or corrupted - try the next type
        }
    }
    return false
}

tasks.register("fixKeystore") {
    group = "build"
    description = "Validates debug.keystore and regenerates it if it is missing or corrupted."
    notCompatibleWithConfigurationCache("Runs keytool as an external process with ad-hoc lookup")
    doLast {
        if (isKeystoreValid(debugKeystoreFile, debugStorePassword, debugKeyAlias)) {
            logger.lifecycle("Keystore OK: ${debugKeystoreFile.name}")
            return@doLast
        }
        logger.warn("Keystore missing or corrupted: ${debugKeystoreFile.absolutePath}")
        logger.warn("Regenerating it (apps signed with the old key will need a reinstall)...")

        // Use the keytool that ships with the JDK running Gradle (may not be on PATH).
        val javaHome = System.getProperty("java.home")
        val keytool = listOf(
            "$javaHome/bin/keytool.exe",
            "$javaHome/bin/keytool",
            "$javaHome/../bin/keytool.exe",
            "$javaHome/../bin/keytool",
        ).map { File(it) }.firstOrNull { it.isFile }
            ?: throw GradleException(
                "keytool not found near $javaHome. " +
                    "Install a JDK (not just a JRE) and make sure Gradle runs on it."
            )

        debugKeystoreFile.parentFile?.mkdirs()
        val proc = ProcessBuilder(
            keytool.absolutePath, "-genkeypair",
            "-keystore", debugKeystoreFile.absolutePath,
            "-storetype", "PKCS12",
            "-alias", debugKeyAlias,
            "-keyalg", "RSA", "-keysize", "2048",
            "-validity", "10000",
            "-storepass", debugStorePassword,
            "-keypass", debugStorePassword,
            "-dname", "CN=Android Debug,O=Android,C=US",
            "-noprompt",
        ).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        if (proc.waitFor() != 0 || !isKeystoreValid(debugKeystoreFile, debugStorePassword, debugKeyAlias)) {
            throw GradleException("Failed to regenerate ${debugKeystoreFile.name}:\n$output")
        }
        logger.lifecycle("Regenerated ${debugKeystoreFile.name} (alias '$debugKeyAlias', valid 10000 days)")
    }
}

// Every build self-heals the keystore before compiling/signing.
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn("fixKeystore")
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
}

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.firebase.auth)
  implementation(libs.play.services.auth)
  implementation(libs.credentials)
  implementation(libs.credentials.googleid)
  implementation(libs.androidx.activity.compose)
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.foundation)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  // implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.coroutines.play.services)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  implementation(libs.retrofit)
  implementation(libs.androidx.work.runtime)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.roborazzi)
  testImplementation(libs.roborazzi.compose)
  testImplementation(libs.roborazzi.junit.rule)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}

fun getVersionCode(): Int {
    return project.rootProject.file("version.properties").useLines { lines ->
        lines.firstOrNull { it.startsWith("versionCode=") }
            ?.substringAfter("=")?.trim()?.toIntOrNull() ?: 1
    }
}
fun getVersionName(): String {
    return project.rootProject.file("version.properties").useLines { lines ->
        lines.firstOrNull { it.startsWith("versionName=") }
            ?.substringAfter("=")?.trim() ?: "1.0.0"
    }
}

tasks.register("publishToDrive") {
    doLast {
        val variantDir = file("build/outputs/apk/debug")
        // Resolve the Drive folder per machine (project folder is synced between
        // Linux and Windows), instead of hardcoding one OS's path.
        val driveDir = listOf(
            File("/home/mhasanbogura/Google Drive/mahmudulhasandhk70/App Store"),
            File("C:/Google Drive/mahmudulhasandhk70/App Store"),
        ).firstOrNull { it.isDirectory } ?: File("/home/mhasanbogura/Google Drive/mahmudulhasandhk70/App Store")
        if (!driveDir.exists()) driveDir.mkdirs()
        val verFile = project.rootProject.file("version.properties")
        val verName = verFile.useLines { lines ->
            lines.firstOrNull { it.startsWith("versionName=") }
                ?.substringAfter("=")?.trim() ?: "1.0.0"
        }
        val verCode = verFile.useLines { lines ->
            lines.firstOrNull { it.startsWith("versionCode=") }
                ?.substringAfter("=")?.trim() ?: "1"
        }
        val newName = "App Store_com.mahmuduls.appstore_v${verName}_build_${verCode}.apk"
        val srcFile = file("${variantDir}/app-debug.apk")
        if (srcFile.exists()) {
            srcFile.copyTo(File(driveDir, newName), overwrite = true)
            logger.lifecycle("Published to Drive: ${driveDir}/${newName}")
            driveDir.listFiles()?.filter { it.name.startsWith("App Store_com.mahmuduls.appstore_v") && it.name != newName }?.forEach { old ->
                old.delete()
                logger.lifecycle("Deleted old: ${old.name}")
            }
        } else {
            logger.warn("APK not found: ${srcFile.absolutePath}")
        }
    }
}

// ---------------------------------------------------------------------------
// Release notes style
//
// Every release uses the same two-section layout (as in v1.10.55):
//
//   ## New Features
//   - <change>: <what changed>
//
//   ## Improvements
//   - <change>: <what changed>
//
// New Features always comes first and Improvements second, every entry is one
// "- " bullet, and a section with no entries is dropped instead of shipping an
// empty heading. RELEASE_NOTES.md and the published GitHub release body are
// both written through these helpers, so the published style always matches.
// ---------------------------------------------------------------------------
val releaseNotesHeader =
    "<!-- Notes for the NEXT release: add New Features / Improvements entries, delete empty bullets. -->"

val releaseNotesSections = listOf("New Features", "Improvements")

// Skeleton RELEASE_NOTES.md is reset to after a successful publish.
val releaseNotesTemplate =
    releaseNotesHeader + "\n\n## New Features\n\n- \n\n## Improvements\n\n- \n"

// Reads release notes in any rough shape (comments, "*"/"-"/numbered bullets,
// extra blank lines, Changes/Fixes headings) into the two fixed sections.
fun parseReleaseNotes(text: String): Map<String, List<String>> {
    val sections = linkedMapOf(
        releaseNotesSections[0] to mutableListOf<String>(),
        releaseNotesSections[1] to mutableListOf<String>(),
    )
    var heading = releaseNotesSections[0]
    text.replace(Regex("(?s)<!--.*?-->"), "").lines().forEach { raw ->
        val line = raw.trim()
        when {
            line.startsWith("## ") -> {
                val name = line.removePrefix("## ").trim()
                heading = when {
                    name.equals("New Features", ignoreCase = true) -> releaseNotesSections[0]
                    name.equals("Improvements", ignoreCase = true) ||
                        name.equals("Changes", ignoreCase = true) ||
                        name.equals("Fixes", ignoreCase = true) ||
                        name.equals("Bug Fixes", ignoreCase = true) -> releaseNotesSections[1]
                    else -> {
                        logger.warn("Release notes: unknown section '$name', its entries go to Improvements")
                        releaseNotesSections[1]
                    }
                }
            }
            line.isEmpty() || line == "-" -> Unit
            else -> {
                val entry = line
                    .removePrefix("-").removePrefix("* ").removePrefix("• ")
                    .replace(Regex("^\\d+[.)]\\s+"), "")
                    .trim()
                val entries = sections.getValue(heading)
                if (entry.isNotEmpty() && entry != "-" && !entries.contains(entry)) entries.add(entry)
            }
        }
    }
    return sections
}

// Published body: always both sections, each with "- " bullets.
fun canonicalReleaseNotes(text: String): String {
    val parsed = parseReleaseNotes(text)
    val body = releaseNotesSections.joinToString("\n\n") { heading ->
        val entries = parsed.getValue(heading).ifEmpty { listOf("No items in this build.") }
        (listOf("## $heading", "") + entries.map { "- $it" }).joinToString("\n")
    }
    return body.trimEnd() + "\n"
}

// RELEASE_NOTES.md: canonical entries, but both headings and the reminder
// comment always stay, so the next release starts from the same skeleton.
fun releaseNotesFile(text: String): String {
    val parsed = parseReleaseNotes(text)
    val body = releaseNotesSections.joinToString("\n\n") { heading ->
        val bullets = parsed.getValue(heading).map { "- $it" }.ifEmpty { listOf("- ") }
        (listOf("## $heading", "") + bullets).joinToString("\n")
    }
    return releaseNotesHeader + "\n\n" + body + "\n"
}

// Runs git and returns stdout, or "" when the command fails.
fun runGitCapture(repoRoot: File, vararg args: String): String {
    return try {
        val proc = ProcessBuilder(listOf("git") + args)
            .directory(repoRoot)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        val out = proc.inputStream.bufferedReader().readText()
        if (proc.waitFor() == 0) out.trim() else ""
    } catch (_: Exception) {
        ""
    }
}

// Automatic notes when RELEASE_NOTES.md has no written entries: list files
// changed since the last release commit, same two-section style.
fun generateReleaseNotesFromGit(repoRoot: File): String {
    val lastRelease = runGitCapture(repoRoot, "log", "--format=%H", "--grep=^Release v", "-n", "1")
    val range = if (lastRelease.isNotEmpty()) "$lastRelease..HEAD" else "HEAD"
    val files = mutableListOf<Pair<String, String>>()
    runGitCapture(repoRoot, "diff", "--name-status", range).lineSequence().forEach { line ->
        val parts = line.split('\t')
        if (parts.size >= 2) files.add(parts.first().trim() to parts.last().trim())
    }
    // Uncommitted changes are part of this build too.
    runGitCapture(repoRoot, "diff", "--name-status", "HEAD").lineSequence().forEach { line ->
        val parts = line.split('\t')
        if (parts.size >= 2) files.add(parts.first().trim() to parts.last().trim())
    }
    runGitCapture(repoRoot, "status", "--porcelain").lineSequence().forEach { line ->
        if (line.startsWith("?? ")) files.add("A" to line.substring(3).trim().removeSurrounding("\""))
    }
    fun skip(path: String): Boolean {
        val n = path.lowercase()
        return n.endsWith(".apk") || n.endsWith(".log") || n.endsWith(".tmp") ||
            n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") ||
            n.endsWith(".webp") || n.endsWith(".gif") ||
            n.contains("keystore") || n == "release_notes.md" ||
            n.startsWith("release-notes/") || n.contains("/build/") ||
            n.startsWith("build/") || n == "version.properties"
    }
    val features = linkedSetOf<String>()
    val improvements = linkedSetOf<String>()
    files.forEach { (status, path) ->
        if (path.isBlank() || skip(path)) return@forEach
        val added = status == "A" || status == "??"
        val item = if (added) "- New `${path}`" else "- Updated `${path}`"
        if (added) features.add(item) else improvements.add(item)
    }
    fun section(title: String, items: List<String>): String {
        val shown = if (items.size > 6) items.take(6) + "- and ${items.size - 6} more file(s)" else items
        return "## $title\n\n" + shown.ifEmpty { listOf("- No items in this build.") }.joinToString("\n")
    }
    return section("New Features", features.toList()) + "\n\n" +
        section("Improvements", improvements.toList()) + "\n"
}

// Collect the notes for a release before publishing:
//   gradlew addReleaseNotes -Pnew="..." -Pchanges="..." -Pfixes="..."
// Separate several bullets in one flag with " | ". New entries go to
// "New Features"; changes and fixes both go to "Improvements".
tasks.register("addReleaseNotes") {
    group = "publishing"
    description = "Appends New Features / Improvements entries to RELEASE_NOTES.md for the next release."
    notCompatibleWithConfigurationCache("Writes RELEASE_NOTES.md from ad-hoc -P values")
    doLast {
        val notesFile = project.rootProject.file("RELEASE_NOTES.md")

        fun entries(key: String): List<String> =
            (project.findProperty(key) as String?)
                ?.split("|")
                ?.map { it.trim().removePrefix("- ").trim() }
                ?.filter { it.isNotEmpty() }
                ?: emptyList()

        // Changes and fixes are both "Improvements" in the published release.
        // Supported -P flag names (case-sensitive in Gradle): -Pchanges, -Pfixes
        // Also supported: -PChanges (finds -Pchanges property), -PFixes (finds -PFixes property), -PBug Fixes (finds -PBug Fixes property)
        val newEntries = entries("new")
        val improvementEntries = entries("changes") + entries("Changes") + entries("fixes") + entries("Fixes") + entries("Bug Fixes")

        if (newEntries.isEmpty() && improvementEntries.isEmpty()) {
            logger.warn(
                "No notes added. Pass -Pnew=... -Pchanges=... -Pfixes=... " +
                    "(separate multiple bullets with ' | ')."
            )
            return@doLast
        }

        // Append through the same parser/normalizer used for publishing, so the
        // file always ends up in the fixed style no matter how entries arrive.
        val existing = if (notesFile.isFile) notesFile.readText() else releaseNotesTemplate
        val appended = buildString {
            append(existing.trimEnd())
            append("\n\n## New Features\n")
            newEntries.forEach { append("- $it\n") }
            append("\n## Improvements\n")
            improvementEntries.forEach { append("- $it\n") }
        }
        notesFile.writeText(releaseNotesFile(appended))
        logger.lifecycle(
            "RELEASE_NOTES.md: ${newEntries.size + improvementEntries.size} entries " +
                "in New Features / Improvements style"
        )
    }
}

// Rewrites RELEASE_NOTES.md into the fixed release style: exactly
// "## New Features" and "## Improvements" with "- " bullets. Other headings
// fold into Improvements, bullet markers are normalized, and a "---" footer
// is dropped. Runs before preview and release so every release stays the same.
tasks.register("styleReleaseNotes") {
    group = "publishing"
    description = "Rewrites RELEASE_NOTES.md into the New Features + Improvements style."
    notCompatibleWithConfigurationCache("Reads and writes RELEASE_NOTES.md at execution time")
    doLast {
        val notesFile = project.rootProject.file("RELEASE_NOTES.md")
        val raw = if (notesFile.isFile) notesFile.readText() else releaseNotesTemplate
        val withoutFooter = raw.replace(Regex("(?m)^\\s*---\\s*$[\\s\\S]*$"), "")
        val styled = releaseNotesFile(withoutFooter)
        if (!notesFile.isFile || notesFile.readText() != styled) {
            notesFile.writeText(styled)
            logger.lifecycle("RELEASE_NOTES.md styled: New Features + Improvements")
        } else {
            logger.lifecycle("RELEASE_NOTES.md already in New Features + Improvements style")
        }
    }
}

// Prints the body exactly as it will be published, without releasing anything:
//   gradlew releaseNotesPreview
tasks.register("releaseNotesPreview") {
    group = "publishing"
    description = "Prints the release body in the New Features / Improvements style."
    notCompatibleWithConfigurationCache("Reads RELEASE_NOTES.md at execution time")
    dependsOn("styleReleaseNotes")
    doLast {
        val notesFile = project.rootProject.file("RELEASE_NOTES.md")
        val raw = if (notesFile.isFile) notesFile.readText() else ""
        val notes = if (parseReleaseNotes(raw).values.any { it.isNotEmpty() }) canonicalReleaseNotes(raw)
            else generateReleaseNotesFromGit(project.rootDir)
        logger.lifecycle(notes.trimEnd())
    }
}

tasks.register("releaseToGitHub") {
    dependsOn("publishToDrive", "styleReleaseNotes")
    doLast {
        val verFile = project.rootProject.file("version.properties")
        val verName = verFile.useLines { lines ->
            lines.firstOrNull { it.startsWith("versionName=") }
                ?.substringAfter("=")?.trim() ?: "1.0.0"
        }
        val verCode = verFile.useLines { lines ->
            lines.firstOrNull { it.startsWith("versionCode=") }
                ?.substringAfter("=")?.trim() ?: "1"
        }
        val srcApk = file("build/outputs/apk/debug/app-debug.apk")
        val tagName = "v$verName"
        val releaseName = "Release v$verName - Build $verCode"

        if (!srcApk.exists()) {
            logger.error("APK not found: ${srcApk.absolutePath}")
            return@doLast
        }

        // Copy APK to AppStore.apk
        val releaseApk = file("build/outputs/apk/debug/AppStore.apk")
        srcApk.copyTo(releaseApk, overwrite = true)

        // Delete existing tag/release if any
        ProcessBuilder("gh", "release", "delete", tagName, "--yes", "--cleanup-tag")
            .directory(project.rootDir)
            .redirectErrorStream(true)
            .start().waitFor()

        // Release body always uses the two-section New Features / Improvements
        // style. Hand-written RELEASE_NOTES.md entries win; when the file has
        // none, notes are generated from the files changed since the last
        // release. Both headings always appear.
        val notesFile = project.rootProject.file("RELEASE_NOTES.md")
        val rawNotes = if (notesFile.isFile) notesFile.readText() else ""
        val notes = if (parseReleaseNotes(rawNotes).values.any { it.isNotEmpty() })
            canonicalReleaseNotes(rawNotes)
        else
            generateReleaseNotesFromGit(project.rootDir)
        val bodyFile = file("build/outputs/apk/debug/release-notes.md")
        bodyFile.parentFile.mkdirs()
        bodyFile.writeText(notes.trimEnd() + "\n")

        // Create release with APK
        val ghArgs = mutableListOf(
            "gh", "release", "create", tagName,
            "--title", releaseName,
            "--notes-file", bodyFile.absolutePath,
            releaseApk.absolutePath,
        )

        val pb = ProcessBuilder(ghArgs)
        pb.directory(project.rootDir)
        pb.redirectErrorStream(true)
        val proc = pb.start()
        val output = proc.inputStream.bufferedReader().readText()
        val exitCode = proc.waitFor()

        if (exitCode == 0) {
            logger.lifecycle("GitHub release published: $tagName")
            logger.lifecycle(output.trim())
            // These notes are live now; start the next release clean.
            notesFile.writeText(releaseNotesTemplate)
            logger.lifecycle("RELEASE_NOTES.md reset for the next release")
        } else {
            logger.error("GitHub release failed (exit $exitCode): $output")
        }
    }
}

tasks.register("incrementVersion") {
    dependsOn("publishToDrive", "releaseToGitHub")
    val verFile = project.rootProject.file("version.properties")
    doLast {
        // Released version (read before bumping) for the commit message
        val releasedName = verFile.useLines { l ->
            l.firstOrNull { it.startsWith("versionName=") }?.substringAfter("=")?.trim() ?: "1.0.0"
        }
        val releasedCode = verFile.useLines { l ->
            l.firstOrNull { it.startsWith("versionCode=") }?.substringAfter("=")?.trim() ?: "1"
        }
        val lines = verFile.readText().lines().toMutableList()
        var newCode = 1
        for (i in lines.indices) {
            if (lines[i].startsWith("versionCode=")) {
                val code = lines[i].substringAfter("=").trim().toIntOrNull() ?: 1
                newCode = code + 3
                lines[i] = "versionCode=${newCode}"
            }
        }
        for (i in lines.indices) {
            if (lines[i].startsWith("versionName=")) {
                val parts = lines[i].substringAfter("=").trim().split(".").toMutableList()
                while (parts.size < 3) parts.add("0")
                var idx = parts.size - 1
                var carry = 1
                while (idx >= 0 && carry > 0) {
                    val n = (parts[idx].toIntOrNull() ?: 0) + carry
                    parts[idx] = "${n % 100}"
                    carry = n / 100
                    idx--
                }
                if (carry > 0) parts.add(0, "${carry}")
                lines[i] = "versionName=" + parts.take(3).joinToString(".")
            }
        }
        verFile.writeText(lines.joinToString("\n") + "\n")

        // Auto-commit and push the release (source changes + bumped version.properties)
        try {
            fun runGit(vararg args: String): Int = ProcessBuilder(listOf("git") + args)
                .directory(project.rootDir)
                .redirectErrorStream(true)
                .start()
                .waitFor()
            runGit("add", ".")
            runGit("commit", "-m", "Release v$releasedName - Build $releasedCode")
            val pushExit = runGit("push", "origin", "main")
            if (pushExit == 0) {
                logger.lifecycle("Git pushed to origin/main (Release v$releasedName - Build $releasedCode)")
            } else {
                logger.warn("Git push failed (exit $pushExit) — run 'git pull --rebase && git push' manually")
            }
        } catch (e: Exception) {
            logger.warn("Git sync failed: ${e.message}")
        }
    }
}

tasks.matching { it.name.startsWith("assemble") }.configureEach {
    finalizedBy("publishToDrive", "incrementVersion")
}


