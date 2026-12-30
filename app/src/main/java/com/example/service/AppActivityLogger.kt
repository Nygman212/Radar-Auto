package com.example.service

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe, pure-JVM-testable off-Main dual-segment FIFO disk ring for app activity log
 * persistence (`256 KB` active segment + `256 KB` `.1` rollover segment = `512 KB` strict cap).
 *
 * Persistence & concurrency guarantees:
 * - Zero synchronous disk I/O on caller threads (`bindFilesDir`, `bindLogDir`, and
 *   `appendLineAsync` mutate only lightweight in-memory queue state and dispatch file writes
 *   onto a single daemon background thread).
 * - `queueLock` (pure RAM queue coordination) and `ioLock` (disk read/write/rotation) are
 *   strictly disjoint and never nested, eliminating Main-thread contention during disk flushes.
 * - Rotates `app_activity.log -> app_activity.log.1` cleanly before appending a line that would
 *   exceed [MAX_SEGMENT_BYTES], preserving intact UTF-8 line boundaries across rollovers.
 * - Strictly excludes Bandit CH 19 UI quips and Easter-egg callouts from persistence and reads,
 *   and applies [ApiKeyVault.redactSecrets] defensively before writing to disk.
 */
object AppActivityLogger {

    const val LOG_DIR_NAME: String = "activity_logs"
    const val ACTIVE_LOG_FILE_NAME: String = "app_activity.log"
    const val ROLLOVER_LOG_FILE_NAME: String = "app_activity.log.1"

    /** Strict per-segment byte ceiling (`256 KB` = `262,144` bytes). */
    const val MAX_SEGMENT_BYTES: Int = 256 * 1024

    /** Strict dual-segment total byte ceiling (`512 KB` = `524,288` bytes). */
    const val MAX_TOTAL_BYTES: Int = 512 * 1024

    /** Default bounded wait for off-Main export / teardown flushes. */
    const val DEFAULT_FLUSH_TIMEOUT_MS: Long = 1_500L

    private const val STREAM_BUFFER_BYTES: Int = 8 * 1024
    private const val MAX_UNBOUND_PENDING_LINES: Int = 1_500

    private val BANDIT_CH19_BRACKET_TAG_REGEX = Regex(
        """\[\s*(?:CH[\s_-]*19|CHANNEL[\s_-]*19|BANDIT(?:[\s_-]*(?:CH[\s_-]*19|QUIP|MODE))?|CB[\s_-]*(?:19|CH[\s_-]*19|QUIP))\s*\]""",
        RegexOption.IGNORE_CASE
    )

    private val BANDIT_CH19_PREFIX_REGEX = Regex(
        """(?:^|\|\s*)(?:CH[\s_-]*19|CHANNEL[\s_-]*19|BANDIT[\s_-]*CH[\s_-]*19)\s*[:|\-—]""",
        RegexOption.IGNORE_CASE
    )

    // Canonical Bandit CH 19 UI quips and CB Easter-egg phrases strictly excluded from persistence/export.
    private val BANDIT_CH19_QUIP_PHRASES_LOWER: List<String> = listOf(
        "breaker 1-9, you got your ears on? telemetry nominal.",
        "eastbound and down. all sensors green.",
        "smokey's got his ears on. stay sharp.",
        "keep the shiny side up and the greasy side down.",
        "we got a clear ten-twenty ahead. hammer down.",
        "mercy sakes alive, looks like we got us a clean corridor.",
        "10-4 good buddy, radar sweep locked and loaded.",
        "watch for county mounties in the median strip.",
        "bear in the air reported on the far side of the loop.",
        "nothing but green lights and clean asphalt on channel 19.",
        "plain wrapper clocked near the mile marker",
        "put the pedal to the metal, all five bands scanning clean.",
        "front door is clear, back door is covered. roll on.",
        "static's low and the antenna's tuned",
        "long way to go and a short time to get there. stay frosty.",
        "breaker 1-9",
        "10-4 good buddy",
        "smokey's got a bead on you",
        "smokey just popped",
        "confirmed smokey at twelve o'clock",
        "smokey at twelve o'clock"
    )

    private data class PendingWrite(
        val explicitLogDir: File?,
        val bytes: ByteArray,
        val generation: Long
    )

    private val queueLock = Any()
    private val ioLock = Any()
    private val pendingQueue = ArrayDeque<PendingWrite>()
    private val clearGeneration = AtomicLong(0L)

    @Volatile
    private var minValidGeneration: Long = 0L

    @Volatile
    private var boundLogDir: File? = null

    @Volatile
    private var drainScheduled: Boolean = false

    @Volatile
    private var executorThread: Thread? = null

    private val diskExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "RadarHudAppActivityDisk").apply {
            isDaemon = true
            executorThread = this
        }
    }

    private val drainRunnable = Runnable {
        drainPendingToDiskInternal()
    }

    /**
     * Resolves the canonical `activity_logs` directory beneath an application [filesDir].
     * Performs zero disk I/O.
     */
    fun resolveLogDir(filesDir: File): File = File(filesDir, LOG_DIR_NAME)

    /**
     * Returns the active segment file (`app_activity.log`) inside [logDir] without touching disk.
     */
    fun activeSegmentFile(logDir: File): File = File(logDir, ACTIVE_LOG_FILE_NAME)

    /**
     * Returns the rollover segment file (`app_activity.log.1`) inside [logDir] without touching disk.
     */
    fun rolloverSegmentFile(logDir: File): File = File(logDir, ROLLOVER_LOG_FILE_NAME)

    /**
     * Returns the currently bound log directory, or `null` if unbound.
     */
    fun currentLogDir(): File? = boundLogDir

    /**
     * Binds the singleton logger to `File(filesDir, LOG_DIR_NAME)` in memory with zero synchronous
     * disk reads or writes (safe to invoke on `Dispatchers.Main`). Any lines queued prior to
     * binding are drained asynchronously on the background executor.
     */
    fun bindFilesDir(filesDir: File) {
        bindLogDir(resolveLogDir(filesDir))
    }

    /**
     * Binds the singleton logger directly to [logDir] in memory with zero synchronous disk I/O.
     */
    fun bindLogDir(logDir: File) {
        boundLogDir = logDir
        var shouldSchedule = false
        synchronized(queueLock) {
            if (pendingQueue.isNotEmpty() && !drainScheduled) {
                drainScheduled = true
                shouldSchedule = true
            }
        }
        if (shouldSchedule) {
            submitDrainTask()
        }
    }

    /**
     * Returns `true` when [line] matches an identifiable Bandit CH 19 UI quip, banner badge,
     * or Channel 19 CB Easter-egg phrase that must never be persisted or exported.
     */
    fun isBanditCh19QuipLine(line: String): Boolean {
        if (line.isBlank()) return false
        if (BANDIT_CH19_BRACKET_TAG_REGEX.containsMatchIn(line)) return true
        if (BANDIT_CH19_PREFIX_REGEX.containsMatchIn(line)) return true
        val lower = line.lowercase(Locale.US)
        for (phrase in BANDIT_CH19_QUIP_PHRASES_LOWER) {
            if (lower.contains(phrase)) return true
        }
        return false
    }

    /**
     * Returns `true` when an activity log `(tag, message)` pair represents a Bandit CH 19 quip.
     */
    fun isBanditCh19LogEntry(tag: String, message: String): Boolean {
        val cleanTag = tag.trim()
        if (cleanTag.isNotEmpty() && BANDIT_CH19_BRACKET_TAG_REGEX.matches("[$cleanTag]")) {
            return true
        }
        return isBanditCh19QuipLine(message)
    }

    /**
     * Normalizes [line] into a single-line, secret-redacted record suitable for persistence,
     * returning `null` if blank or identified as a Bandit CH 19 quip.
     */
    fun sanitizeLineForPersistence(line: String): String? {
        if (line.isBlank()) return null
        val singleLine = line
            .replace("\r\n", " ")
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
        if (singleLine.isEmpty()) return null
        if (isBanditCh19QuipLine(singleLine)) return null
        val redacted = runCatching { ApiKeyVault.redactSecrets(singleLine) }
            .getOrDefault(singleLine)
            .trim()
        if (redacted.isEmpty() || isBanditCh19QuipLine(redacted)) return null
        return redacted
    }

    /**
     * Asynchronously enqueues [line] for persistence onto the background single-thread executor
     * and returns immediately without performing any disk I/O or blocking the caller thread.
     *
     * Blank lines and identifiable Bandit CH 19 quip lines are dropped immediately.
     */
    @JvmOverloads
    fun appendLineAsync(line: String, logDir: File? = null) {
        val sanitized = sanitizeLineForPersistence(line) ?: return
        val encodedBytes = encodeRecordBytesWithNewline(sanitized)
        var shouldSchedule = false
        synchronized(queueLock) {
            val gen = clearGeneration.get()
            val hasTarget = (logDir ?: boundLogDir) != null
            pendingQueue.addLast(
                PendingWrite(
                    explicitLogDir = logDir,
                    bytes = encodedBytes,
                    generation = gen
                )
            )
            if (!hasTarget) {
                while (pendingQueue.size > MAX_UNBOUND_PENDING_LINES) {
                    pendingQueue.removeFirstOrNull()
                }
            } else if (!drainScheduled) {
                drainScheduled = true
                shouldSchedule = true
            }
        }
        if (shouldSchedule) {
            submitDrainTask()
        }
    }

    /**
     * Waits up to [timeoutMs] for all queued activity log lines with a bound or explicit target
     * directory to flush to the dual-segment disk ring. Intended for `Dispatchers.IO` exports,
     * service `onDestroy` flushes, and deterministic tests.
     *
     * @return `true` if all flushable pending lines were drained within [timeoutMs].
     */
    @JvmOverloads
    fun flushPending(timeoutMs: Long = DEFAULT_FLUSH_TIMEOUT_MS): Boolean {
        if (Thread.currentThread() === executorThread) {
            drainPendingToDiskInternal()
            return true
        }
        val needsBarrier = synchronized(queueLock) {
            val currentBound = boundLogDir
            val hasFlushableQueued = pendingQueue.any { (it.explicitLogDir ?: currentBound) != null }
            hasFlushableQueued || drainScheduled
        }
        if (!needsBarrier) return true

        val safeTimeoutMs = timeoutMs.coerceAtLeast(1L)
        return try {
            val future = diskExecutor.submit(
                Callable {
                    drainPendingToDiskInternal()
                    true
                }
            )
            future.get(safeTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Reads all persisted activity log lines from [logDir] in strict chronological order:
     * `.1` rollover segment (older) followed by active segment (newer), excluding blank lines
     * and any Bandit CH 19 quips while applying [ApiKeyVault.redactSecrets].
     */
    fun readPersistedLines(logDir: File): List<String> {
        synchronized(ioLock) {
            val rolloverFile = rolloverSegmentFile(logDir)
            val activeFile = activeSegmentFile(logDir)
            val result = ArrayList<String>()
            readSegmentLinesLocked(rolloverFile, result)
            readSegmentLinesLocked(activeFile, result)
            return result
        }
    }

    /**
     * Reads persisted chronological lines from [currentLogDir], or `emptyList()` when unbound.
     */
    fun readPersistedLines(): List<String> =
        currentLogDir()?.let(::readPersistedLines) ?: emptyList()

    /**
     * Reads all persisted activity log content from [logDir] chronologically (`.1` older +
     * active newer) joined by `\n`, or `""` when no persisted lines exist.
     */
    fun readPersistedText(logDir: File): String =
        readPersistedLines(logDir).joinToString("\n")

    /**
     * Reads persisted chronological text from [currentLogDir], or `""` when unbound.
     */
    fun readPersistedText(): String =
        currentLogDir()?.let(::readPersistedText).orEmpty()

    /**
     * Returns total persisted bytes across `app_activity.log.1` and `app_activity.log` in [logDir].
     */
    fun totalPersistedBytes(logDir: File): Long =
        synchronized(ioLock) {
            totalDiskBytesLocked(logDir)
        }

    /**
     * Deterministic synchronous test hook that flushes any queued async writes, applies secret
     * redaction + Bandit CH 19 filtering, and appends [line] directly to [logDir] under [ioLock].
     *
     * @return `true` if the line was persisted, or `false` if blank / dropped as Bandit CH 19.
     */
    fun appendLineSyncForTest(line: String, logDir: File): Boolean {
        flushPending(DEFAULT_FLUSH_TIMEOUT_MS)
        val sanitized = sanitizeLineForPersistence(line) ?: return false
        val encodedBytes = encodeRecordBytesWithNewline(sanitized)
        return synchronized(ioLock) {
            writeBatchToDirLocked(logDir, listOf(encodedBytes))
        }
    }

    /**
     * Deterministic synchronous test hook appending [line] to [currentLogDir].
     */
    fun appendLineSyncForTest(line: String): Boolean {
        val targetDir = currentLogDir() ?: return false
        return appendLineSyncForTest(line, targetDir)
    }

    /**
     * Deterministic test cleanup hook that discards pending writes targeting [logDir], awaits
     * any in-flight background flush, and deletes active, rollover, and `.tmp` segment files
     * inside [logDir].
     */
    fun clearForTest(logDir: File) {
        val targetPath = logDir.absolutePath
        synchronized(queueLock) {
            val currentBoundPath = boundLogDir?.absolutePath
            val retained = ArrayList<PendingWrite>(pendingQueue.size)
            while (pendingQueue.isNotEmpty()) {
                val item = pendingQueue.removeFirst()
                val resolvedPath = item.explicitLogDir?.absolutePath ?: currentBoundPath
                if (resolvedPath != targetPath) {
                    retained.add(item)
                }
            }
            for (keep in retained) {
                pendingQueue.addLast(keep)
            }
        }
        flushPending(DEFAULT_FLUSH_TIMEOUT_MS)
        synchronized(ioLock) {
            deleteSegmentFilesLocked(logDir)
        }
    }

    /**
     * Deterministic test cleanup hook that clears all pending queued lines, awaits any active
     * background write, and deletes persisted segments inside [currentLogDir] if bound.
     */
    fun clearForTest() {
        val nextGen = clearGeneration.incrementAndGet()
        minValidGeneration = nextGen
        synchronized(queueLock) {
            pendingQueue.clear()
        }
        flushPending(DEFAULT_FLUSH_TIMEOUT_MS)
        val dir = boundLogDir
        if (dir != null) {
            synchronized(ioLock) {
                deleteSegmentFilesLocked(dir)
            }
        }
    }

    /**
     * Resets the in-memory `filesDir` binding and clears any uncommitted unbound queue entries
     * without deleting persisted disk files (used by `RadarAppState.resetSessionLifecycleForTest`).
     */
    fun unbindForTest() {
        synchronized(queueLock) {
            val retainedExplicit = ArrayList<PendingWrite>()
            while (pendingQueue.isNotEmpty()) {
                val item = pendingQueue.removeFirst()
                if (item.explicitLogDir != null) {
                    retainedExplicit.add(item)
                }
            }
            for (keep in retainedExplicit) {
                pendingQueue.addLast(keep)
            }
            boundLogDir = null
        }
    }

    // -------------------------------------------------------------------------
    // Internal Background Drain & Dual-Segment 512 KB Rotation Engine
    // -------------------------------------------------------------------------

    private fun submitDrainTask() {
        runCatching {
            diskExecutor.execute(drainRunnable)
        }.onFailure {
            synchronized(queueLock) {
                drainScheduled = false
            }
        }
    }

    private fun drainPendingToDiskInternal() {
        while (true) {
            val batchByDir: LinkedHashMap<File, MutableList<ByteArray>>
            val poppedAtGeneration: Long
            synchronized(queueLock) {
                val currentBound = boundLogDir
                if (pendingQueue.isEmpty()) {
                    drainScheduled = false
                    return
                }
                poppedAtGeneration = clearGeneration.get()
                batchByDir = LinkedHashMap()
                val unboundCarryOver = ArrayList<PendingWrite>()
                val floorGen = minValidGeneration
                while (pendingQueue.isNotEmpty()) {
                    val item = pendingQueue.removeFirst()
                    if (item.generation < floorGen) continue
                    val targetDir = item.explicitLogDir ?: currentBound
                    if (targetDir == null) {
                        unboundCarryOver.add(item)
                    } else {
                        batchByDir.getOrPut(targetDir) { ArrayList() }.add(item.bytes)
                    }
                }
                for (carry in unboundCarryOver) {
                    pendingQueue.addLast(carry)
                }
                if (batchByDir.isEmpty()) {
                    drainScheduled = false
                    return
                }
            }

            synchronized(ioLock) {
                if (minValidGeneration <= poppedAtGeneration) {
                    for ((targetDir, records) in batchByDir) {
                        writeBatchToDirLocked(targetDir, records)
                    }
                }
            }
        }
    }

    private fun writeBatchToDirLocked(dir: File, batch: List<ByteArray>): Boolean {
        if (batch.isEmpty()) return false
        return runCatching {
            if (!dir.exists()) {
                dir.mkdirs()
            }
            enforceExistingSegmentCapsLocked(dir)

            val activeFile = activeSegmentFile(dir)
            val rolloverFile = rolloverSegmentFile(dir)
            var activeSize = if (activeFile.exists() && activeFile.isFile) activeFile.length() else 0L
            var needsTrailingNewlineRepair = false

            if (activeSize > 0L) {
                val endsWithNewline = runCatching {
                    RandomAccessFile(activeFile, "r").use { raf ->
                        raf.seek(activeSize - 1L)
                        raf.read() == '\n'.code
                    }
                }.getOrDefault(true)
                if (!endsWithNewline) {
                    val firstLen = batch.first().size.toLong()
                    if (activeSize + 1L + firstLen > MAX_SEGMENT_BYTES.toLong()) {
                        rotateSegmentsLocked(activeFile, rolloverFile)
                        activeSize = 0L
                    } else {
                        needsTrailingNewlineRepair = true
                    }
                }
            }

            var out = FileOutputStream(activeFile, activeSize > 0L)
            try {
                if (needsTrailingNewlineRepair) {
                    out.write('\n'.code)
                    activeSize += 1L
                }
                for (recordBytes in batch) {
                    val recLen = recordBytes.size.toLong()
                    if (activeSize > 0L && activeSize + recLen > MAX_SEGMENT_BYTES.toLong()) {
                        out.flush()
                        out.close()
                        rotateSegmentsLocked(activeFile, rolloverFile)
                        activeSize = 0L
                        out = FileOutputStream(activeFile, false)
                    }
                    out.write(recordBytes)
                    activeSize += recLen
                }
                out.flush()
            } finally {
                runCatching { out.close() }
            }

            enforceExistingSegmentCapsLocked(dir)
            true
        }.getOrDefault(false)
    }

    private fun rotateSegmentsLocked(activeFile: File, rolloverFile: File) {
        if (rolloverFile.exists()) {
            rolloverFile.delete()
        }
        if (activeFile.exists() && activeFile.length() > 0L) {
            if (!activeFile.renameTo(rolloverFile)) {
                val copyBuf = ByteArray(STREAM_BUFFER_BYTES)
                FileInputStream(activeFile).use { input ->
                    FileOutputStream(rolloverFile, false).use { output ->
                        var read: Int
                        while (input.read(copyBuf).also { read = it } > 0) {
                            output.write(copyBuf, 0, read)
                        }
                        output.flush()
                    }
                }
                activeFile.delete()
            }
        }
    }

    private fun enforceExistingSegmentCapsLocked(dir: File) {
        val maxSeg = MAX_SEGMENT_BYTES.toLong()
        val maxTotal = MAX_TOTAL_BYTES.toLong()
        val activeFile = activeSegmentFile(dir)
        val rolloverFile = rolloverSegmentFile(dir)
        if (rolloverFile.exists() && rolloverFile.length() > maxSeg) {
            trimFileTailToCompleteLinesLocked(rolloverFile, maxSeg)
        }
        if (activeFile.exists() && activeFile.length() > maxSeg) {
            trimFileTailToCompleteLinesLocked(activeFile, maxSeg)
        }
        if (totalDiskBytesLocked(dir) > maxTotal && rolloverFile.exists()) {
            val allowedRollover = (maxTotal - (activeFile.takeIf { it.exists() }?.length() ?: 0L))
                .coerceAtLeast(0L)
            if (allowedRollover == 0L) {
                rolloverFile.delete()
            } else {
                trimFileTailToCompleteLinesLocked(rolloverFile, allowedRollover)
            }
        }
    }

    private fun trimFileTailToCompleteLinesLocked(file: File, maxBytes: Long) {
        val len = file.length()
        if (len <= maxBytes) return
        val skipBytes = len - maxBytes
        val tmp = File(file.parentFile, "${file.name}.tmp")
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        runCatching {
            FileInputStream(file).use { input ->
                var remainingToSkip = skipBytes
                while (remainingToSkip > 0L) {
                    val skipped = input.skip(remainingToSkip)
                    if (skipped <= 0L) {
                        val toRead = minOf(buf.size.toLong(), remainingToSkip).toInt()
                        val read = input.read(buf, 0, toRead)
                        if (read <= 0) break
                        remainingToSkip -= read.toLong()
                    } else {
                        remainingToSkip -= skipped
                    }
                }
                FileOutputStream(tmp, false).use { output ->
                    var alignedToLineStart = false
                    var read: Int
                    while (input.read(buf).also { read = it } > 0) {
                        if (!alignedToLineStart) {
                            val nlIdx = findNewlineIndex(buf, read)
                            if (nlIdx >= 0) {
                                alignedToLineStart = true
                                val start = nlIdx + 1
                                if (start < read) {
                                    output.write(buf, start, read - start)
                                }
                            }
                        } else {
                            output.write(buf, 0, read)
                        }
                    }
                    output.flush()
                }
            }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }.onFailure {
            tmp.delete()
        }
    }

    private fun findNewlineIndex(buffer: ByteArray, length: Int): Int {
        val nl = '\n'.code.toByte()
        for (i in 0 until length) {
            if (buffer[i] == nl) return i
        }
        return -1
    }

    private fun readSegmentLinesLocked(file: File, target: MutableList<String>) {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return
        runCatching {
            file.bufferedReader(Charsets.UTF_8).useLines { seq ->
                seq.forEach { raw ->
                    val clean = sanitizeLineForPersistence(raw)
                    if (clean != null) {
                        target.add(clean)
                    }
                }
            }
        }
    }

    private fun totalDiskBytesLocked(dir: File): Long {
        val activeLen = activeSegmentFile(dir).takeIf { it.exists() && it.isFile }?.length() ?: 0L
        val rolloverLen = rolloverSegmentFile(dir).takeIf { it.exists() && it.isFile }?.length() ?: 0L
        return activeLen + rolloverLen
    }

    private fun deleteSegmentFilesLocked(dir: File) {
        if (!dir.exists()) return
        runCatching { activeSegmentFile(dir).takeIf { it.exists() }?.delete() }
        runCatching { rolloverSegmentFile(dir).takeIf { it.exists() }?.delete() }
        runCatching {
            dir.listFiles()?.forEach { child ->
                if (child.name.endsWith(".tmp")) {
                    child.delete()
                }
            }
        }
    }

    private fun encodeRecordBytesWithNewline(sanitizedSingleLine: String): ByteArray {
        val fullBytes = (sanitizedSingleLine + "\n").toByteArray(Charsets.UTF_8)
        if (fullBytes.size <= MAX_SEGMENT_BYTES) {
            return fullBytes
        }
        // Truncate safely on a UTF-8 code-point boundary while reserving 1 byte for trailing '\n'
        var cut = MAX_SEGMENT_BYTES - 1
        while (cut > 0 && (fullBytes[cut].toInt() and 0xC0) == 0x80) {
            cut--
        }
        val truncated = ByteArray(cut + 1)
        System.arraycopy(fullBytes, 0, truncated, 0, cut)
        truncated[cut] = '\n'.code.toByte()
        return truncated
    }
}
