package com.example.theme

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Typed outcome of importing a `.zip` theme pack via [ThemePackImporter].
 */
sealed interface ThemeImportResult {
    data class Success(
        val theme: CockpitThemeSpec,
        val replacedExisting: Boolean,
        val warnings: List<String> = emptyList()
    ) : ThemeImportResult

    data class Failure(
        val reason: String
    ) : ThemeImportResult
}

/**
 * Hardened `.zip` Theme Pack Importer, Validator, 256×256 PNG Asset Normalizer & Audio Trimmer.
 *
 * Security & policy gates:
 * - `.zip` archives ONLY (rejects standalone `.json` files).
 * - <= 5 MB total uncompressed payload.
 * - Rejects path traversal (`../`), absolute paths, backslashes, symlinks (UNIX `S_IFLNK`),
 *   and any referenced asset paths outside relative `assets/...`.
 * - Requires root `theme.json` with `"schemaVersion": 1`.
 * - Enforces strict `<username>.<theme_name>` ID hygiene without silent rewriting and rejects reserved IDs.
 * - Mandatory visual gate: must include at least one valid wired vehicle PNG in `assets/` OR
 *   a `ui` palette block materially different from the Default theme.
 * - Enforces 10-slot custom theme cap while permitting clean in-place overwrite on matching ID.
 */
object ThemePackImporter {

    const val MAX_UNCOMPRESSED_PAYLOAD_BYTES: Long = 5L * 1024L * 1024L // 5 MB
    const val MAX_COMPRESSED_ARCHIVE_BYTES: Long = 6L * 1024L * 1024L
    const val THEMES_ROOT_DIR_NAME = "themes"
    const val THEME_MANIFEST_FILE = "theme.json"
    private const val ASSETS_PREFIX = "assets/"
    private const val MAX_ZIP_ENTRIES = 256
    private const val ZIP_CEN_SIGNATURE = 0x02014B50
    private const val UNIX_FILE_TYPE_MASK = 0xF000
    private const val UNIX_SYMLINK_MODE = 0xA000

    fun themesRootDir(context: Context): File =
        File(context.filesDir, THEMES_ROOT_DIR_NAME)

    fun themeDirectory(context: Context, themeId: String): File =
        File(themesRootDir(context), themeId)

    /**
     * Imports a `.zip` theme pack from a SAF/content [uri].
     * Installing a theme NEVER mutates saved Garage `VehicleProfile` records or auto-activates the theme.
     */
    fun importFromUri(
        context: Context,
        uri: Uri,
        existingCustomThemeIds: Set<String>
    ): ThemeImportResult {
        val displayName = resolveDisplayName(context, uri)
        if (displayName != null && displayName.lowercase(Locale.US).endsWith(".json")) {
            return ThemeImportResult.Failure(
                "Standalone .json files are not supported. Please import a .zip theme pack archive."
            )
        }

        val archiveBytes = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                readBoundedStream(input, MAX_COMPRESSED_ARCHIVE_BYTES)
            } ?: return ThemeImportResult.Failure("Unable to open the selected file.")
        } catch (e: PayloadLimitExceededException) {
            return ThemeImportResult.Failure(e.message ?: "Theme pack exceeds the 5 MB size limit.")
        } catch (e: Throwable) {
            return ThemeImportResult.Failure("Failed to read theme pack: ${e.message ?: "I/O error"}")
        }

        return importFromBytes(
            context = context,
            archiveBytes = archiveBytes,
            displayName = displayName,
            existingCustomThemeIds = existingCustomThemeIds
        )
    }

    /**
     * Imports a `.zip` theme pack from raw archive bytes into internal app storage (`filesDir/themes/<id>/`).
     */
    fun importFromBytes(
        context: Context,
        archiveBytes: ByteArray,
        displayName: String? = null,
        existingCustomThemeIds: Set<String>
    ): ThemeImportResult {
        if (displayName != null && displayName.lowercase(Locale.US).endsWith(".json")) {
            return ThemeImportResult.Failure(
                "Standalone .json files are not supported. Please import a .zip theme pack archive."
            )
        }
        if (archiveBytes.isEmpty()) {
            return ThemeImportResult.Failure("Selected theme pack is empty.")
        }
        if (looksLikeStandaloneJson(archiveBytes)) {
            return ThemeImportResult.Failure(
                "Standalone .json files are not supported. Please import a .zip theme pack archive."
            )
        }
        if (!hasZipSignature(archiveBytes)) {
            return ThemeImportResult.Failure(
                "Invalid theme pack format. Only .zip theme pack archives are supported."
            )
        }

        // Step 1: Reject UNIX symlinks & unsafe names from ZIP Central Directory headers
        val cenError = scanCentralDirectoryForSymlinksAndUnsafePaths(archiveBytes)
        if (cenError != null) {
            return ThemeImportResult.Failure(cenError)
        }

        // Step 2: Stream & extract archive entries into memory under strict 5 MB uncompressed cap
        val entries: Map<String, ByteArray> = try {
            extractValidatedZipEntries(archiveBytes)
        } catch (e: ThemeImportValidationException) {
            return ThemeImportResult.Failure(e.message ?: "Invalid theme pack archive.")
        } catch (e: Throwable) {
            return ThemeImportResult.Failure(
                "Corrupted or unreadable .zip archive: ${e.message ?: "invalid zip"}"
            )
        }

        // Step 3: Parse root theme.json and enforce schemaVersion == 1 + strict ID hygiene
        val manifestBytes = entries[THEME_MANIFEST_FILE]
            ?: return ThemeImportResult.Failure("Theme pack is missing required root theme.json.")

        val rootJson = try {
            JSONObject(String(manifestBytes, Charsets.UTF_8))
        } catch (_: Throwable) {
            return ThemeImportResult.Failure("Root theme.json is not valid JSON.")
        }

        val schemaVersion = parseStrictSchemaVersion(rootJson)
        if (schemaVersion != CockpitThemeSpec.CURRENT_SCHEMA_VERSION) {
            return ThemeImportResult.Failure(
                "Unsupported theme schemaVersion ($schemaVersion). Expected schemaVersion: 1."
            )
        }

        val rawId = if (rootJson.has("id") && !rootJson.isNull("id")) {
            rootJson.opt("id") as? String ?: ""
        } else {
            ""
        }
        val idError = validateStrictCustomThemeId(rawId)
        if (idError != null) {
            return ThemeImportResult.Failure(idError)
        }

        // Step 4: Enforce 10-slot custom theme cap (in-place overwrite allowed on matching ID)
        val isOverwrite = rawId in existingCustomThemeIds
        if (!isOverwrite && existingCustomThemeIds.size >= CockpitThemeSpec.MAX_CUSTOM_THEMES) {
            return ThemeImportResult.Failure(
                "Theme limit reached (${CockpitThemeSpec.MAX_CUSTOM_THEMES}/${CockpitThemeSpec.MAX_CUSTOM_THEMES}). Delete an existing custom theme or re-import an existing theme ID to update it."
            )
        }

        val parsedSpec = CockpitThemeSpec.fromJson(rootJson, isBuiltIn = false)

        // Step 5: Validate all referenced asset paths stay strictly inside relative assets/...
        val vehicleImagePaths = parsedSpec.vehicle.allReferencedImageAssets()
        for (assetPath in vehicleImagePaths) {
            val pathError = validateRelativeAssetsPath(assetPath, requirePng = true)
            if (pathError != null) return ThemeImportResult.Failure(pathError)
            if (!entries.containsKey(assetPath)) {
                return ThemeImportResult.Failure("Referenced vehicle image '$assetPath' is missing from the .zip archive.")
            }
        }

        val rawPreCuePath = parsedSpec.audio.preCueFile
        if (rawPreCuePath != null) {
            val pathError = validateRelativeAssetsPath(rawPreCuePath, requirePng = false)
            if (pathError != null) return ThemeImportResult.Failure(pathError)
        }
        val rawPostCuePath = parsedSpec.audio.postCueFile
        if (rawPostCuePath != null) {
            val pathError = validateRelativeAssetsPath(rawPostCuePath, requirePng = false)
            if (pathError != null) return ThemeImportResult.Failure(pathError)
        }

        // Step 6: Mandatory visual gate — must wire at least one valid vehicle image OR change UI palette
        val hasWiredVehicleImage = vehicleImagePaths.isNotEmpty()
        val hasDistinctUiPalette = parsedSpec.ui.materiallyDiffersFromDefault()
        if (!hasWiredVehicleImage && !hasDistinctUiPalette) {
            return ThemeImportResult.Failure(
                "Theme pack must include at least one wired vehicle image in assets/ or a UI palette that materially differs from the Default theme."
            )
        }

        // Step 7: Stage normalized 256×256 PNGs, trimmed audio cues, and normalized theme.json
        val themesRoot = themesRootDir(context).apply { mkdirs() }
        val stagingDir = File(themesRoot, ".staging_${UUID.randomUUID()}")
        val scratchDir = File(stagingDir, ".scratch")
        val warnings = mutableListOf<String>()

        try {
            stagingDir.mkdirs()
            val canonicalStagingPrefix = stagingDir.canonicalPath + File.separator

            // Compute a shared pack-wide alignment crop box across vehicle.layers.* AND all
            // colorSwatches[*].asset PNGs so every swatch and overlay layer (stripes, roofDown,
            // sunroofOpen, alertFlash) shares the exact same canvas transform inside 256×256.
            val allPackImagePaths = parsedSpec.vehicle.allReferencedImageAssets()
            val packBytesMap = buildMap<String, ByteArray> {
                allPackImagePaths.forEach { path -> entries[path]?.let { put(path, it) } }
            }
            val canonicalBasePath = parsedSpec.vehicle.layers.base
                ?: parsedSpec.vehicle.colorSwatches.firstNotNullOfOrNull { it.asset }
            val sharedLayerBounds = try {
                ThemeAssetNormalizer.computeAlignedLayerBounds(
                    layerBytesByPath = packBytesMap,
                    basePath = canonicalBasePath
                )
            } catch (e: Throwable) {
                return ThemeImportResult.Failure(
                    e.message ?: "Failed to decode vehicle base PNG asset."
                )
            }

            // Normalize every referenced vehicle layer PNG AND every per-swatch PNG to centered 256×256
            // using the shared pack-wide bounding box so swatches never vary in scale or drift from stripes.
            for (imagePath in vehicleImagePaths) {
                val destFile = File(stagingDir, imagePath)
                if (!destFile.canonicalPath.startsWith(canonicalStagingPrefix)) {
                    return ThemeImportResult.Failure("Unsafe asset output path: '$imagePath'.")
                }
                val bytes = entries[imagePath]
                    ?: return ThemeImportResult.Failure("Missing vehicle image '$imagePath'.")
                try {
                    ThemeAssetNormalizer.normalizePngTo256(
                        bytes = bytes,
                        assetLabel = imagePath,
                        destinationFile = destFile,
                        sharedAlignmentBounds = sharedLayerBounds
                    )
                } catch (e: Throwable) {
                    return ThemeImportResult.Failure(
                        e.message ?: "Invalid PNG asset '$imagePath'."
                    )
                }
            }

            // Validate & trim optional preCueFile / postCueFile with non-blocking warnings
            val resolvedPreCueFile = processOptionalCue(
                slot = ThemeAudioTrimmer.CueSlot.PRE_CUE,
                relativePath = rawPreCuePath,
                entries = entries,
                stagingDir = stagingDir,
                canonicalStagingPrefix = canonicalStagingPrefix,
                scratchDir = scratchDir,
                warnings = warnings
            )
            val resolvedPostCueFile = processOptionalCue(
                slot = ThemeAudioTrimmer.CueSlot.POST_CUE,
                relativePath = rawPostCuePath,
                entries = entries,
                stagingDir = stagingDir,
                canonicalStagingPrefix = canonicalStagingPrefix,
                scratchDir = scratchDir,
                warnings = warnings
            )

            // Clean up scratch directory before finalizing theme folder
            scratchDir.deleteRecursively()

            val finalSpec = parsedSpec.copy(
                id = rawId,
                isBuiltIn = false,
                audio = parsedSpec.audio.copy(
                    preCueFile = resolvedPreCueFile,
                    postCueFile = resolvedPostCueFile
                )
            ).sanitized()

            val manifestOut = File(stagingDir, THEME_MANIFEST_FILE)
            FileOutputStream(manifestOut).use { fos ->
                fos.write(finalSpec.toJson().toString(2).toByteArray(Charsets.UTF_8))
            }

            // Step 8: Atomic swap into filesDir/themes/<id>/
            val targetDir = File(themesRoot, rawId)
            commitStagingDirectory(stagingDir, targetDir)

            return ThemeImportResult.Success(
                theme = finalSpec,
                replacedExisting = isOverwrite,
                warnings = warnings.toList()
            )
        } catch (e: Throwable) {
            return ThemeImportResult.Failure(
                "Failed to install theme pack: ${e.message ?: "unexpected error"}"
            )
        } finally {
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
        }
    }

    private fun processOptionalCue(
        slot: ThemeAudioTrimmer.CueSlot,
        relativePath: String?,
        entries: Map<String, ByteArray>,
        stagingDir: File,
        canonicalStagingPrefix: String,
        scratchDir: File,
        warnings: MutableList<String>
    ): String? {
        if (relativePath == null) return null
        val bytes = entries[relativePath]
        if (bytes == null) {
            warnings.add("${slot.label} '$relativePath' was not found in the archive; falling back to preset.")
            return null
        }
        val destCheck = File(stagingDir, relativePath)
        if (!destCheck.canonicalPath.startsWith(canonicalStagingPrefix)) {
            warnings.add("${slot.label} '$relativePath' had an unsafe path; falling back to preset.")
            return null
        }
        return when (
            val result = ThemeAudioTrimmer.processCueAudio(
                slot = slot,
                relativePath = relativePath,
                rawBytes = bytes,
                themeRootDir = stagingDir,
                scratchDir = scratchDir
            )
        ) {
            is ThemeAudioTrimmer.AudioProcessResult.Accepted -> {
                result.warning?.let { warnings.add(it) }
                result.relativeAssetPath
            }
            is ThemeAudioTrimmer.AudioProcessResult.FallbackToPreset -> {
                warnings.add(result.warning)
                null
            }
        }
    }

    private fun commitStagingDirectory(stagingDir: File, targetDir: File) {
        val backupDir = if (targetDir.exists()) {
            File(targetDir.parentFile, ".backup_${UUID.randomUUID()}")
        } else {
            null
        }
        try {
            if (backupDir != null && !targetDir.renameTo(backupDir)) {
                targetDir.deleteRecursively()
            }
            if (!stagingDir.renameTo(targetDir)) {
                stagingDir.copyRecursively(targetDir, overwrite = true)
                stagingDir.deleteRecursively()
            }
            backupDir?.deleteRecursively()
        } catch (e: Throwable) {
            if (backupDir != null && backupDir.exists() && !targetDir.exists()) {
                backupDir.renameTo(targetDir)
            }
            throw e
        }
    }

    private fun validateStrictCustomThemeId(rawId: String): String? {
        if (rawId.isEmpty()) {
            return "Theme 'id' is required in theme.json."
        }
        if (rawId != rawId.trim()) {
            return "Theme ID '$rawId' must not contain leading or trailing whitespace."
        }
        if (CockpitThemeSpec.isReservedThemeId(rawId)) {
            return "Theme ID '$rawId' is reserved and cannot be used by custom theme packs."
        }
        if (!CockpitThemeSpec.isValidCustomThemeId(rawId)) {
            return "Invalid theme ID '$rawId'. IDs must use lowercase '<username>.<theme_name>' format (5–24 char username + '.' + 5–30 char theme name using a-z, 0-9, _, -)."
        }
        return null
    }

    private fun parseStrictSchemaVersion(rootJson: JSONObject): Int {
        val raw = when {
            rootJson.has("schemaVersion") && !rootJson.isNull("schemaVersion") ->
                rootJson.opt("schemaVersion")
            rootJson.has("schema_version") && !rootJson.isNull("schema_version") ->
                rootJson.opt("schema_version")
            else -> null
        }
        return when (raw) {
            is Int -> raw
            is Long -> raw.toInt()
            is Double -> if (raw == raw.toInt().toDouble()) raw.toInt() else -1
            else -> -1
        }
    }

    private fun validateRelativeAssetsPath(path: String, requirePng: Boolean): String? {
        if (path.isEmpty() || path != path.trim()) {
            return "Invalid asset path '$path'."
        }
        if (path.contains('\u0000') || path.contains('\\') || path.startsWith("/") || path.contains(":")) {
            return "Asset path '$path' must be a clean relative path under assets/."
        }
        if (!path.startsWith(ASSETS_PREFIX) || path.length <= ASSETS_PREFIX.length) {
            return "Asset path '$path' must reside inside relative assets/ directory."
        }
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            return "Asset path '$path' contains illegal path traversal segments."
        }
        if (requirePng && !path.lowercase(Locale.US).endsWith(".png")) {
            return "Vehicle asset '$path' must be a .png image."
        }
        return null
    }

    private fun extractValidatedZipEntries(archiveBytes: ByteArray): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        var totalUncompressedBytes = 0L
        var entryCount = 0

        ZipInputStream(ByteArrayInputStream(archiveBytes)).use { zis ->
            val buffer = ByteArray(8192)
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw ThemeImportValidationException(
                        "Theme pack contains too many files (max $MAX_ZIP_ENTRIES)."
                    )
                }

                val entryName = entry.name
                val pathError = validateZipEntryPath(entryName, entry.isDirectory)
                if (pathError != null) {
                    throw ThemeImportValidationException(pathError)
                }

                if (entry.isDirectory) {
                    zis.closeEntry()
                    continue
                }

                val baos = ByteArrayOutputStream()
                while (true) {
                    val read = zis.read(buffer)
                    if (read <= 0) break
                    totalUncompressedBytes += read.toLong()
                    if (totalUncompressedBytes > MAX_UNCOMPRESSED_PAYLOAD_BYTES) {
                        throw ThemeImportValidationException(
                            "Theme pack exceeds the 5 MB uncompressed payload limit."
                        )
                    }
                    baos.write(buffer, 0, read)
                }
                zis.closeEntry()

                // Keep only root theme.json and assets/... files; ignore macOS metadata junk safely
                if (!isIgnorableArchiveMetadata(entryName)) {
                    entries[entryName] = baos.toByteArray()
                }
            }
        }
        return entries
    }

    private fun validateZipEntryPath(name: String, isDirectory: Boolean): String? {
        if (name.isEmpty()) return "Theme archive contains an empty entry path."
        if (name.contains('\u0000')) return "Theme archive contains a null-byte entry path."
        if (name.startsWith("/") || name.startsWith("\\") || name.contains("\\")) {
            return "Theme archive contains an absolute or unsafe path: '$name'."
        }
        if (name.length >= 2 && name[1] == ':') {
            return "Theme archive contains a drive-qualified path: '$name'."
        }
        val trimmed = if (isDirectory && name.endsWith("/")) name.dropLast(1) else name
        val segments = trimmed.split('/')
        if (segments.any { it == ".." || it == "." || it.isEmpty() }) {
            return "Theme archive contains path traversal or invalid segment: '$name'."
        }
        if (isIgnorableArchiveMetadata(name)) return null
        if (isDirectory) {
            if (trimmed != "assets" && !trimmed.startsWith(ASSETS_PREFIX)) {
                return "Archive directory '$name' is outside assets/."
            }
            return null
        }
        if (name != THEME_MANIFEST_FILE && !name.startsWith(ASSETS_PREFIX)) {
            return "Archive file '$name' is outside root theme.json or assets/."
        }
        return null
    }

    private fun isIgnorableArchiveMetadata(name: String): Boolean {
        return name.startsWith("__MACOSX/") ||
            name == "__MACOSX" ||
            name.endsWith("/.DS_Store") ||
            name == ".DS_Store"
    }

    /**
     * Parses ZIP Central Directory headers (`PK\x01\x02`) to detect UNIX symbolic links
     * (`(externalFileAttributes >>> 16) & 0xF000 == 0xA000`) which `ZipInputStream` does not expose.
     */
    private fun scanCentralDirectoryForSymlinksAndUnsafePaths(bytes: ByteArray): String? {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 0
        val limit = bytes.size - 46
        while (offset <= limit) {
            if (bb.getInt(offset) == ZIP_CEN_SIGNATURE) {
                val versionMadeBy = bb.getShort(offset + 4).toInt() and 0xFFFF
                val hostOs = (versionMadeBy ushr 8) and 0xFF
                val nameLen = bb.getShort(offset + 28).toInt() and 0xFFFF
                val extraLen = bb.getShort(offset + 30).toInt() and 0xFFFF
                val commentLen = bb.getShort(offset + 32).toInt() and 0xFFFF
                val externalAttr = bb.getInt(offset + 38)
                val unixMode = (externalAttr ushr 16) and UNIX_FILE_TYPE_MASK

                val nameStart = offset + 46
                val nameEnd = nameStart + nameLen
                if (nameEnd <= bytes.size) {
                    val entryName = String(bytes, nameStart, nameLen, Charsets.UTF_8)
                    // Host OS 3 = UNIX, 19 = macOS; also block any entry with S_IFLNK bits set
                    if ((hostOs == 3 || hostOs == 19 || unixMode == UNIX_SYMLINK_MODE) &&
                        unixMode == UNIX_SYMLINK_MODE
                    ) {
                        return "Theme archive contains a symbolic link ('$entryName'), which is not permitted."
                    }
                    if (entryName.startsWith("/") || entryName.contains("..") || entryName.contains("\\")) {
                        return "Theme archive contains an unsafe path: '$entryName'."
                    }
                }
                val step = 46 + nameLen + extraLen + commentLen
                if (step <= 0) break
                offset += step
            } else {
                offset++
            }
        }
        return null
    }

    private fun hasZipSignature(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        return b0 == 0x50 && b1 == 0x4B && ((b2 == 0x03 && b3 == 0x04) || (b2 == 0x05 && b3 == 0x06))
    }

    private fun looksLikeStandaloneJson(bytes: ByteArray): Boolean {
        var idx = 0
        // Skip optional UTF-8 BOM
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            idx = 3
        }
        while (idx < bytes.size && idx < 64) {
            val ch = bytes[idx].toInt().toChar()
            if (!ch.isWhitespace()) {
                return ch == '{' || ch == '['
            }
            idx++
        }
        return false
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        val queried = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val col = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (col >= 0) cursor.getString(col) else null
                    } else {
                        null
                    }
                }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment
    }

    private fun readBoundedStream(input: java.io.InputStream, maxBytes: Long): ByteArray {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read.toLong()
            if (total > maxBytes) {
                throw PayloadLimitExceededException("Theme pack exceeds the 5 MB size limit.")
            }
            baos.write(buf, 0, read)
        }
        return baos.toByteArray()
    }

    private class ThemeImportValidationException(message: String) : Exception(message)
    private class PayloadLimitExceededException(message: String) : Exception(message)
}
