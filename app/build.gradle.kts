import groovy.json.JsonSlurper
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.attributes.Attribute
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.cdstore.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cdstore.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.2.0"

        // MusicBrainz requires an app + maintainer contact in the User-Agent header.
        // Resolution order: -Pmusicbrainz.contact -> local.properties -> project default URL.
        val localProps = Properties().apply {
            val file = rootProject.file("local.properties")
            if (file.isFile) {
                file.inputStream().use { load(it) }
            }
        }
        val mbContact = (
            (project.findProperty("musicbrainz.contact") as String?)
                ?: localProps.getProperty("musicbrainz.contact")
        )?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "https://cdstore.app"
        buildConfigField("String", "MUSICBRAINZ_CONTACT", "\"${mbContact.replace("\"", "\\\"")}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // --- Release Signing (CI Environment Variables -> local.properties Fallback) ---
    // Signing is optional so contributors without a release keystore can still run release builds.
    val localSigningProps = Properties().apply {
        val file = rootProject.file("local.properties")
        if (file.isFile) {
            file.inputStream().use { load(it) }
        }
    }
    val releaseStorePath = System.getenv("CDSTORE_KEYSTORE_PATH")
        ?: localSigningProps.getProperty("release.storeFile")
    val releaseStorePassword = System.getenv("CDSTORE_KEYSTORE_PASSWORD")
        ?: localSigningProps.getProperty("release.storePassword")
    val releaseKeyAlias = System.getenv("CDSTORE_KEY_ALIAS")
        ?: localSigningProps.getProperty("release.keyAlias")
    val releaseKeyPassword = System.getenv("CDSTORE_KEY_PASSWORD")
        ?: localSigningProps.getProperty("release.keyPassword")
    val hasReleaseSigning = !releaseStorePath.isNullOrBlank() &&
        file(releaseStorePath).isFile &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    // --- ABI Splits vs Android App Bundle (AAB) ---
    // AGP disallows ABI splits when building App Bundles (Play Console splits AABs automatically),
    // so disable splits whenever a `bundle*` task is requested and emit per-ABI + universal APKs otherwise.
    val isBuildingBundle = gradle.startParameter.taskNames.any {
        it.contains("bundle", ignoreCase = true)
    }

    splits {
        abi {
            isEnable = !isBuildingBundle
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            // Strip duplicate license files from transitive JARs; full notices are bundled via GenerateThirdPartyLicensesTask.
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Export versioned Room SQLite JSON schemas into app/schemas/ for migration verification and history.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    // AndroidX Core & Lifecycle
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    // Jetpack Compose, Material 3 & Navigation
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    // Room SQLite (FTS4) & KSP Compiler
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // CameraX, On-Device ML Kit Scanning & WorkManager Background Jobs
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.mlkit.barcode.scanning)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.androidx.work.runtime.ktx)

    // Networking, Serialization, Image Loading, Play Services Drive Auth & EXIF
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.play.services.auth)
    implementation(libs.androidx.exifinterface)

    // Unit & Instrumentation Tests
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// --- Build-Time Third-Party License & Notice Generator ---

/**
 * Gradle task that inspects `releaseRuntimeClasspath` POMs and `.aar`/`.jar` archives at build
 * time and generates two deduplicated APK assets consumed by `OpenSourceLicensesRepository`:
 *
 * - `licenses/notices_index.json`: metadata for CDStore's own LICENSE/NOTICE (`APP`), runtime
 *   open-source libraries (`OPEN_SOURCE`), proprietary Google SDKs (`PROPRIETARY_SDK`), and
 *   open-source notices bundled inside Google AARs (`SDK_BUNDLED`).
 * - `licenses/license_texts.json`: content-addressed map (`sha256Short -> fullText`) so shared
 *   license bodies (such as Apache 2.0) are stored once instead of repeated per dependency.
 */
abstract class GenerateThirdPartyLicensesTask : DefaultTask() {

    /** Root repository `LICENSE` file (Apache 2.0), used both for CDStore and as the canonical fallback text. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val licenseFile: RegularFileProperty

    /** Root repository `NOTICE` file included under the `APP` category. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val noticeFile: RegularFileProperty

    /** Version catalog tracked as an input so dependency upgrades invalidate cached task outputs. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val versionCatalogFile: RegularFileProperty

    /** Generated assets root wired into each Android variant via `variant.sources.assets`. */
    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    private data class PomLicenseInfo(
        val name: String,
        val url: String
    )

    private data class PomParseResult(
        val displayName: String?,
        val projectUrl: String?,
        val licenses: List<PomLicenseInfo>,
        val parentCoord: Triple<String, String, String>?
    )

    private data class NoticeEntry(
        val id: String,
        val name: String,
        val coordinates: String?,
        val version: String?,
        val category: String,
        val licenses: List<String>,
        val url: String?,
        val textIds: List<String>
    )

    @TaskAction
    fun generate() {
        val outBase = outputDir.get().asFile
        val licensesDir = File(outBase, "licenses").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }

        // Content-addressed pool keyed by truncated SHA-256 so identical license texts are stored once.
        val textPool = linkedMapOf<String, String>()
        fun addText(raw: String): String {
            val normalized = raw
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .lines()
                .joinToString("\n") { it.trimEnd() }
                .trim()
            val hash = sha256Short(normalized)
            textPool.putIfAbsent(hash, normalized)
            return hash
        }

        val apacheLicenseText = licenseFile.get().asFile.readText(Charsets.UTF_8)
        val apacheTextId = addText(apacheLicenseText)
        val noticeText = noticeFile.get().asFile.readText(Charsets.UTF_8)
        val noticeTextId = addText(noticeText)

        // Inspect releaseRuntimeClasspath only (excludes test/debug-only tooling) sorted deterministically.
        val runtimeConfig = project.configurations.getByName("releaseRuntimeClasspath")
        val resolvedComponents = runtimeConfig.incoming.resolutionResult.allComponents
            .mapNotNull { it.id as? ModuleComponentIdentifier }
            .distinctBy { "${it.group}:${it.module}:${it.version}" }
            .sortedWith(compareBy({ it.group }, { it.module }, { it.version }))

        // Prefer cached POMs in Gradle's local module store before creating a detached @pom download config.
        val gradleCacheModulesDir = File(project.gradle.gradleUserHomeDir, "caches/modules-2/files-2.1")
        val pomFilesByCoord = mutableMapOf<String, File>()
        fun findCachedPom(group: String, module: String, version: String): File? {
            val versionDir = File(gradleCacheModulesDir, "$group/$module/$version")
            if (!versionDir.isDirectory) return null
            return versionDir.walkTopDown()
                .maxDepth(2)
                .firstOrNull { it.isFile && it.extension == "pom" }
        }
        fun resolvePoms(coords: List<Triple<String, String, String>>) {
            val missing = coords.filter { (g, m, v) -> "$g:$m:$v" !in pomFilesByCoord }.distinct()
            if (missing.isEmpty()) return
            for ((g, m, v) in missing) {
                findCachedPom(g, m, v)?.let { pomFilesByCoord["$g:$m:$v"] = it }
            }
            val stillMissing = missing.filter { (g, m, v) -> "$g:$m:$v" !in pomFilesByCoord }
            if (stillMissing.isEmpty()) return
            val deps = stillMissing.map { (g, m, v) -> project.dependencies.create("$g:$m:$v@pom") }
            val pomConfig = project.configurations.detachedConfiguration(*deps.toTypedArray()).apply {
                isTransitive = false
            }
            val artifacts = pomConfig.incoming.artifactView { isLenient = true }.artifacts.artifacts
            for (art in artifacts) {
                val id = art.id.componentIdentifier as? ModuleComponentIdentifier ?: continue
                val coord = "${id.group}:${id.module}:${id.version}"
                if (art.file.isFile) {
                    pomFilesByCoord[coord] = art.file
                }
            }
        }

        resolvePoms(resolvedComponents.map { Triple(it.group, it.module, it.version) })

        val parsedPoms = mutableMapOf<String, PomParseResult>()
        fun parsePomIfPresent(coord: String): PomParseResult? {
            parsedPoms[coord]?.let { return it }
            val file = pomFilesByCoord[coord] ?: return null
            val parsed = parsePom(file)
            parsedPoms[coord] = parsed
            return parsed
        }

        // Resolve parent POMs up to 3 levels for inherited <licenses>
        repeat(3) {
            val parentsNeeded = mutableListOf<Triple<String, String, String>>()
            for (coord in pomFilesByCoord.keys.toList()) {
                val parsed = parsePomIfPresent(coord) ?: continue
                if (parsed.licenses.isEmpty() && parsed.parentCoord != null) {
                    val (pg, pa, pv) = parsed.parentCoord
                    val pCoord = "$pg:$pa:$pv"
                    if (pCoord !in pomFilesByCoord) {
                        parentsNeeded += Triple(pg, pa, pv)
                    }
                }
            }
            if (parentsNeeded.isEmpty()) return@repeat
            resolvePoms(parentsNeeded)
        }

        // Walk up to 4 parent POM links to find inherited <licenses> (guards against cyclic parent refs).
        fun effectiveLicenses(coord: String, depth: Int = 0): List<PomLicenseInfo> {
            if (depth > 4) return emptyList()
            val parsed = parsePomIfPresent(coord) ?: return emptyList()
            if (parsed.licenses.isNotEmpty()) return parsed.licenses
            val parent = parsed.parentCoord ?: return emptyList()
            return effectiveLicenses("${parent.first}:${parent.second}:${parent.third}", depth + 1)
        }

        // Collect archive files (.aar / .jar) from artifact views and sibling cache dirs
        val archivesByCoord = mutableMapOf<String, MutableList<File>>()
        for (artifactType in listOf("aar", "jar")) {
            val view = runtimeConfig.incoming.artifactView {
                isLenient = true
                attributes {
                    attribute(Attribute.of("artifactType", String::class.java), artifactType)
                }
            }
            for (art in view.artifacts.artifacts) {
                val id = art.id.componentIdentifier as? ModuleComponentIdentifier ?: continue
                val file = art.file
                if (file.isFile && (file.extension == "aar" || file.extension == "jar")) {
                    val coord = "${id.group}:${id.module}:${id.version}"
                    archivesByCoord.getOrPut(coord) { mutableListOf() }.add(file)
                }
            }
        }
        // Fallback: check version directory next to each resolved POM for raw .aar/.jar files
        for ((coord, pomFile) in pomFilesByCoord) {
            val versionDir = pomFile.parentFile?.parentFile ?: continue
            if (!versionDir.isDirectory) continue
            val existing = archivesByCoord.getOrPut(coord) { mutableListOf() }
            val existingPaths = existing.map { it.canonicalPath }.toMutableSet()
            versionDir.walkTopDown().maxDepth(2).forEach { f ->
                if (f.isFile && (f.extension == "aar" || f.extension == "jar")) {
                    val path = f.canonicalPath
                    if (existingPaths.add(path)) {
                        existing.add(f)
                    }
                }
            }
        }

        val entries = mutableListOf<NoticeEntry>()

        // 1. App entries (CDStore License & NOTICE)
        entries += NoticeEntry(
            id = "app:cdstore-license",
            name = "CDStore — Apache License, Version 2.0",
            coordinates = "com.cdstore.app",
            version = null,
            category = "APP",
            licenses = listOf("Apache-2.0"),
            url = "https://www.apache.org/licenses/LICENSE-2.0",
            textIds = listOf(apacheTextId)
        )
        entries += NoticeEntry(
            id = "app:cdstore-notice",
            name = "CDStore — Attribution & Third-Party Notice",
            coordinates = "com.cdstore.app",
            version = null,
            category = "APP",
            licenses = listOf("NOTICE"),
            url = "https://github.com/cardinalb/CDStore",
            textIds = listOf(noticeTextId)
        )

        val mlKitNoticeTextId = addText(
            """
            Google ML Kit SDK (Proprietary)

            This component is proprietary software provided by Google and is NOT licensed under the Apache License, Version 2.0.
            Use and redistribution are governed by the ML Kit Terms of Service:
            https://developers.google.com/ml-kit/terms

            Open-source third-party components bundled inside Google ML Kit are listed under the "Bundled Notices" section.
            """.trimIndent()
        )
        val androidSdkNoticeTextId = addText(
            """
            Google Play Services / Android SDK Library (Proprietary)

            This component is proprietary software provided by Google and is NOT licensed under the Apache License, Version 2.0.
            Use and redistribution are governed by the Android Software Development Kit License Agreement:
            https://developer.android.com/studio/terms.html

            Open-source third-party components bundled inside Google Play Services are listed under the "Bundled Notices" section.
            """.trimIndent()
        )

        // Collect bundled third_party_licenses from Google AARs.
        // Google SDK AARs store a byte-offset index (third_party_licenses.json) pointing into third_party_licenses.txt.
        val bundledSdkLicenses = sortedMapOf<String, LinkedHashSet<String>>()
        val bundledSdkSources = sortedMapOf<String, LinkedHashSet<String>>()
        var libyuvTextId: String? = null

        for (comp in resolvedComponents) {
            val coord = "${comp.group}:${comp.module}:${comp.version}"
            val archives = archivesByCoord[coord].orEmpty()
            for (archive in archives) {
                runCatching {
                    ZipFile(archive).use { zf ->
                        val jsonEntry = zf.getEntry("third_party_licenses.json")
                        val txtEntry = zf.getEntry("third_party_licenses.txt")
                        if (jsonEntry != null && txtEntry != null) {
                            val metaText = zf.getInputStream(jsonEntry).bufferedReader(Charsets.UTF_8).readText()
                            val fullBytes = zf.getInputStream(txtEntry).readBytes()
                            @Suppress("UNCHECKED_CAST")
                            val parsed = JsonSlurper().parseText(metaText) as? Map<String, Map<String, Number>> ?: emptyMap()
                            for ((libName, span) in parsed) {
                                val start = span["start"]?.toInt() ?: continue
                                val length = span["length"]?.toInt() ?: continue
                                if (start >= 0 && length > 0 && start + length <= fullBytes.size) {
                                    val body = String(fullBytes, start, length, Charsets.UTF_8)
                                    val tid = addText(body)
                                    bundledSdkLicenses.getOrPut(libName) { linkedSetOf() }.add(tid)
                                    bundledSdkSources.getOrPut(libName) { linkedSetOf() }.add("${comp.group}:${comp.module}")
                                    if (libName.equals("libyuv", ignoreCase = true) && libyuvTextId == null) {
                                        libyuvTextId = tid
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2 & 3. Runtime dependencies (Proprietary SDKs + Open-Source Libraries)
        for (comp in resolvedComponents) {
            val coord = "${comp.group}:${comp.module}:${comp.version}"
            val pom = parsePomIfPresent(coord)
            val pomLicenses = effectiveLicenses(coord)
            val licenseNames = pomLicenses.map { normalizeLicenseName(it.name) }.distinct().ifEmpty {
                listOf("Apache License 2.0")
            }
            val primaryUrl = (pomLicenses.firstOrNull { it.url.isNotBlank() }?.url ?: pom?.projectUrl)
                ?.replace("http://www.apache.org/", "https://www.apache.org/")
                ?.replace("http://developer.android.com/", "https://developer.android.com/")
                ?.replace("http://developers.google.com/", "https://developers.google.com/")

            val isMlKit = pomLicenses.any {
                it.name.contains("ML Kit", ignoreCase = true) || it.url.contains("ml-kit/terms", ignoreCase = true)
            }
            val isAndroidSdk = pomLicenses.any {
                it.name.contains("Android Software Development Kit", ignoreCase = true) ||
                    it.url.contains("developer.android.com/studio/terms", ignoreCase = true)
            }
            val isProprietary = isMlKit || isAndroidSdk

            val textIds = linkedSetOf<String>()
            val extraLicenses = licenseNames.toMutableList()

            if (isMlKit) {
                textIds += mlKitNoticeTextId
            } else if (isAndroidSdk) {
                textIds += androidSdkNoticeTextId
            } else {
                // Inspect archive for embedded LICENSE / NOTICE files
                val archives = archivesByCoord[coord].orEmpty()
                for (archive in archives) {
                    runCatching {
                        ZipFile(archive).use { zf ->
                            val e = zf.entries()
                            while (e.hasMoreElements()) {
                                val ze = e.nextElement()
                                if (ze.isDirectory) continue
                                val name = ze.name
                                val low = name.lowercase()
                                // OkHttp embeds the Mozilla Public Suffix List (MPL 2.0) alongside its own Apache license.
                                if (name == "okhttp3/internal/publicsuffix/NOTICE") {
                                    val pslNotice = zf.getInputStream(ze).bufferedReader(Charsets.UTF_8).readText()
                                    textIds += addText(pslNotice)
                                    if ("MPL 2.0 (Mozilla Public Suffix List)" !in extraLicenses) {
                                        extraLicenses += "MPL 2.0 (Mozilla Public Suffix List)"
                                    }
                                } else if (low.startsWith("meta-inf/") && (low.endsWith("license.txt") || low.endsWith("notice.txt") || low.endsWith("/notice"))) {
                                    val content = zf.getInputStream(ze).bufferedReader(Charsets.UTF_8).readText()
                                    if (content.isNotBlank()) {
                                        textIds += addText(content)
                                    }
                                }
                            }
                        }
                    }
                }
                // Prepend canonical Apache 2.0 text when declared in the POM without an embedded copy in the archive.
                val hasApacheTextAlready = textIds.any { id ->
                    val body = textPool[id].orEmpty()
                    body.contains("Apache License") && body.contains("Version 2.0, January 2004")
                }
                if (extraLicenses.any { it.contains("Apache", ignoreCase = true) } && !hasApacheTextAlready) {
                    val ordered = linkedSetOf(apacheTextId)
                    ordered.addAll(textIds)
                    textIds.clear()
                    textIds.addAll(ordered)
                }
                // CameraX bundles native libyuv (BSD 3-Clause); reuse extracted text if available, else embed notice.
                if (comp.group == "androidx.camera" && comp.module == "camera-core") {
                    val bsdText = libyuvTextId ?: addText(
                        """
                        libyuv (BSD 3-Clause License)
                        Source: https://chromium.googlesource.com/libyuv/libyuv/+/refs/heads/main/README.chromium

                        Copyright 2011 The LibYuv Project Authors. All rights reserved.
                        Redistribution and use in source and binary forms, with or without modification, are permitted under the 3-Clause BSD License.
                        """.trimIndent()
                    )
                    textIds += bsdText
                }
                if (textIds.isEmpty()) {
                    textIds += apacheTextId
                }
            }

            val displayName = pom?.displayName?.takeIf { it.isNotBlank() } ?: "${comp.group}:${comp.module}"
            entries += NoticeEntry(
                id = "dep:$coord",
                name = displayName,
                coordinates = "${comp.group}:${comp.module}",
                version = comp.version,
                category = if (isProprietary) "PROPRIETARY_SDK" else "OPEN_SOURCE",
                licenses = extraLicenses.distinct(),
                url = primaryUrl,
                textIds = textIds.toList()
            )
        }

        // 4. Bundled third-party notices extracted from Google ML Kit / Play Services AARs
        for ((libName, tids) in bundledSdkLicenses) {
            val sources = bundledSdkSources[libName].orEmpty().take(3).joinToString(", ")
            entries += NoticeEntry(
                id = "bundled:${libName.lowercase().replace(Regex("[^a-z0-9]+"), "-")}",
                name = libName,
                coordinates = if (sources.isNotBlank()) "Bundled via $sources" else "Bundled in Google SDK",
                version = null,
                category = "SDK_BUNDLED",
                licenses = listOf("Third-Party Notice"),
                url = null,
                textIds = tids.toList()
            )
        }

        // Write index JSON
        val indexFile = File(licensesDir, "notices_index.json")
        indexFile.writeText(serializeIndexJson(entries), Charsets.UTF_8)

        // Write deduplicated texts JSON (APK packaging compresses plain .json assets automatically)
        val textsFile = File(licensesDir, "license_texts.json")
        textsFile.writeText(serializeTextMapJson(textPool), Charsets.UTF_8)
    }

    /**
     * Parses a Maven `.pom` XML file with XXE/DOCTYPE disabled, extracting display name, URL,
     * declared `<licenses>`, and `<parent>` coordinates while ignoring unresolved `${...}` placeholders.
     */
    private fun parsePom(file: File): PomParseResult {
        return runCatching {
            val dbf = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            val doc = dbf.newDocumentBuilder().parse(file)
            val root = doc.documentElement
            var displayName: String? = null
            var projectUrl: String? = null
            val licenses = mutableListOf<PomLicenseInfo>()
            var parentCoord: Triple<String, String, String>? = null

            val children = root.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i) as? Element ?: continue
                when (node.localName ?: node.tagName) {
                    "name" -> displayName = node.textContent?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("\${") }
                    "url" -> projectUrl = node.textContent?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("\${") }
                    "licenses" -> {
                        val lNodes = node.childNodes
                        for (j in 0 until lNodes.length) {
                            val lEl = lNodes.item(j) as? Element ?: continue
                            if ((lEl.localName ?: lEl.tagName) != "license") continue
                            var lname = ""
                            var lurl = ""
                            val fNodes = lEl.childNodes
                            for (k in 0 until fNodes.length) {
                                val fEl = fNodes.item(k) as? Element ?: continue
                                when (fEl.localName ?: fEl.tagName) {
                                    "name" -> lname = fEl.textContent?.trim().orEmpty()
                                    "url" -> lurl = fEl.textContent?.trim().orEmpty()
                                }
                            }
                            if (lname.isNotEmpty() || lurl.isNotEmpty()) {
                                licenses += PomLicenseInfo(lname.ifEmpty { lurl }, lurl)
                            }
                        }
                    }
                    "parent" -> {
                        var pg = ""
                        var pa = ""
                        var pv = ""
                        val pNodes = node.childNodes
                        for (j in 0 until pNodes.length) {
                            val pEl = pNodes.item(j) as? Element ?: continue
                            when (pEl.localName ?: pEl.tagName) {
                                "groupId" -> pg = pEl.textContent?.trim().orEmpty()
                                "artifactId" -> pa = pEl.textContent?.trim().orEmpty()
                                "version" -> pv = pEl.textContent?.trim().orEmpty()
                            }
                        }
                        if (pg.isNotEmpty() && pa.isNotEmpty() && pv.isNotEmpty()) {
                            parentCoord = Triple(pg, pa, pv)
                        }
                    }
                }
            }
            PomParseResult(displayName, projectUrl, licenses, parentCoord)
        }.getOrElse {
            PomParseResult(null, null, emptyList(), null)
        }
    }

    /** Normalizes common Apache 2.0 title variations from Maven POMs into one consistent badge label. */
    private fun normalizeLicenseName(raw: String): String {
        val clean = raw.trim()
        return when {
            clean.equals("The Apache Software License, Version 2.0", ignoreCase = true) ||
                clean.equals("The Apache License, Version 2.0", ignoreCase = true) ||
                clean.equals("Apache 2.0", ignoreCase = true) -> "Apache License 2.0"
            else -> clean
        }
    }

    /** Returns a 12-character hex SHA-256 prefix (48 bits) used as a compact key in `license_texts.json`. */
    private fun sha256Short(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return bytes.take(6).joinToString("") { "%02x".format(it) }
    }

    /** Minimal RFC 8259 string escaper so the Gradle buildscript needs no external JSON library. */
    private fun jsonEscape(value: String): String {
        val sb = StringBuilder(value.length + 16)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u%04x".format(ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    /** Serializes `notices_index.json`, omitting null optional fields to keep the index asset compact. */
    private fun serializeIndexJson(entries: List<NoticeEntry>): String {
        val sb = StringBuilder(entries.size * 180)
        sb.append("{\"entries\":[")
        entries.forEachIndexed { idx, e ->
            if (idx > 0) sb.append(',')
            sb.append("{\"id\":").append(jsonEscape(e.id))
            sb.append(",\"name\":").append(jsonEscape(e.name))
            if (e.coordinates != null) sb.append(",\"coordinates\":").append(jsonEscape(e.coordinates))
            if (e.version != null) sb.append(",\"version\":").append(jsonEscape(e.version))
            sb.append(",\"category\":").append(jsonEscape(e.category))
            sb.append(",\"licenses\":[").append(e.licenses.joinToString(",") { jsonEscape(it) }).append(']')
            if (e.url != null) sb.append(",\"url\":").append(jsonEscape(e.url))
            sb.append(",\"textIds\":[").append(e.textIds.joinToString(",") { jsonEscape(it) }).append("]}")
        }
        sb.append("]}")
        return sb.toString()
    }

    /** Serializes `license_texts.json` sorted by hash key for deterministic build outputs. */
    private fun serializeTextMapJson(map: Map<String, String>): String {
        val sb = StringBuilder()
        sb.append('{')
        var first = true
        for ((k, v) in map.toSortedMap()) {
            if (!first) sb.append(',')
            first = false
            sb.append(jsonEscape(k)).append(':').append(jsonEscape(v))
        }
        sb.append('}')
        return sb.toString()
    }
}

// Register a per-variant license generation task and attach its output directory to generated APK assets.
androidComponents {
    onVariants { variant ->
        val capName = variant.name.replaceFirstChar { it.uppercase() }
        val taskProvider = tasks.register<GenerateThirdPartyLicensesTask>("generate${capName}ThirdPartyLicenses") {
            group = "documentation"
            description = "Generates bundled open-source and third-party license notices for $capName."
            licenseFile.set(rootProject.layout.projectDirectory.file("LICENSE"))
            noticeFile.set(rootProject.layout.projectDirectory.file("NOTICE"))
            versionCatalogFile.set(rootProject.layout.projectDirectory.file("gradle/libs.versions.toml"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(
            taskProvider,
            GenerateThirdPartyLicensesTask::outputDir
        )
    }
}
