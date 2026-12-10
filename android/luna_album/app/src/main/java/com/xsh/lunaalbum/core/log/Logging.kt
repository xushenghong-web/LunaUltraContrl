// Kotlin guideline compliant (android-kotlin-standard)
//
// Logging infrastructure (architecture.md §6, coding-style.md §6). Copy to
// core/log/, rename the package. Zero third-party dependencies.
//
//  - L                  unified facade: logcat + in-memory ring (breadcrumbs)
//                       + rotated file log (async, single consumer)
//  - CrashGuard         writes crash-*.txt (stack + device info + breadcrumbs)
//                       BEFORE handing over to the default handler, so
//                       `adb logcat -b crash` keeps working
//  - LogExporter        zips logs/ + crash/ + device info for user export
//
// Wire-up in Application.onCreate (see templates/AppContainer.kt):
//   val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
//   L.attach(this, scope, debug = isDebuggable())
//   CrashGuard(this).install()
package com.xsh.lunaalbum.core.log
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Unified logging facade. Attach once in [android.app.Application.onCreate]. */
@Suppress("TooManyFunctions")
object L {
    fun v(tag: String, msg: String) = write(Log.VERBOSE, tag, msg)
    fun d(tag: String, msg: String) = write(Log.DEBUG, tag, msg)
    fun i(tag: String, msg: String) = write(Log.INFO, tag, msg)
    fun w(tag: String, msg: String, tr: Throwable? = null) = write(Log.WARN, tag, msg, tr)
    fun e(tag: String, msg: String, tr: Throwable? = null) = write(Log.ERROR, tag, msg, tr)

    /**
     * User-action breadcrumb, format `<el> <on>` to stay aligned with the
     * prototype engine (html-to-compose.md §7). Call from page entry points
     * and interaction handlers; the ring buffer is dumped into crash files.
     */
    fun breadcrumb(action: String, detail: String? = null) {
        val line = if (detail == null) action else "$action | $detail"
        write(Log.DEBUG, TAG_BREADCRUMB, line)
    }

    /** Recent in-memory lines (newest last); the source for crash breadcrumbs. */
    fun recentLines(limit: Int = RING_DEFAULT_TAIL): List<String> = synchronized(ring) {
        ring.takeLast(limit)
    }

    fun logDir(context: Context): File = File(context.filesDir, DIR_LOGS)

    fun crashDir(context: Context): File = File(context.filesDir, DIR_CRASH)

    @Volatile
    private var minPriority: Int = Log.INFO

    @Volatile
    internal var logcatEnabled: Boolean = true

    private val ring = ArrayDeque<String>()
    private val timestamp = DateTimeFormatter.ofPattern(PATTERN_TIMESTAMP)
    private var writer: FileLogWriter? = null

    fun attach(
        context: Context,
        scope: CoroutineScope,
        debug: Boolean,
        io: CoroutineDispatcher = Dispatchers.IO,
    ) {
        minPriority = if (debug) Log.DEBUG else Log.INFO
        // debug 默认全量落文件；release 默认不落，设置页"诊断日志"开关调 setFileLogging(true)
        if (debug) setFileLogging(context, scope, enabled = true, io = io)
        i(TAG_SELF, "attach debug=$debug ring=$RING_CAPACITY file=${writer != null}")
    }

    /** Release 侧"诊断日志"开关：打开后 logcat 同源内容开始写轮转文件。 */
    fun setFileLogging(
        context: Context,
        scope: CoroutineScope,
        enabled: Boolean,
        io: CoroutineDispatcher = Dispatchers.IO,
    ) {
        writer = if (enabled) (writer ?: FileLogWriter(logDir(context), scope, io).also { it.start() }) else null
    }

    private fun write(priority: Int, tag: String, msg: String, tr: Throwable? = null) {
        val stamp = LocalDateTime.now().format(timestamp)
        val line = "$stamp ${priorityChar(priority)}/$tag: $msg" +
            (tr?.let { " | ${it.javaClass.simpleName}: ${it.message}" } ?: "")
        // logcat 按级别过滤；环形缓冲与文件始终全量——breadcrumb 在 release 也要能进 crash 文件
        if (logcatEnabled && priority >= minPriority) {
            Log.println(priority, tag, if (tr == null) msg else "$msg\n${Log.getStackTraceString(tr)}")
        }
        synchronized(ring) {
            if (ring.size >= RING_CAPACITY) ring.removeFirst()
            ring.addLast(line)
        }
        writer?.enqueue(line)
    }

    private fun priorityChar(priority: Int): Char = when (priority) {
        Log.VERBOSE -> 'V'
        Log.DEBUG -> 'D'
        Log.INFO -> 'I'
        Log.WARN -> 'W'
        else -> 'E'
    }

    private const val TAG_SELF = "L"
    private const val TAG_BREADCRUMB = "BC"
    private const val RING_CAPACITY = 300
    private const val RING_DEFAULT_TAIL = 100
    private const val PATTERN_TIMESTAMP = "MM-dd HH:mm:ss.SSS"
    private const val DIR_LOGS = "logs"
    private const val DIR_CRASH = "crash"
}

/**
 * Installs an uncaught-exception guard: persists stack + device info +
 * breadcrumbs to crashDir FIRST (synchronously, the process is dying), then
 * delegates to the previous handler so the system crash buffer is unaffected.
 */
class CrashGuard(private val context: Context) {
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { writeCrashFile(thread, throwable) }
                .onFailure { Log.e(CrashGuard.TAG_SELF, "crash file write failed", it) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun writeCrashFile(thread: Thread, throwable: Throwable) {
        val dir = L.crashDir(context).apply { mkdirs() }
        val stamp = DateTimeFormatter.ofPattern(PATTERN_FILE).format(LocalDateTime.now())
        val file = File(dir, "crash-$stamp.txt")
        file.writeText(
            buildString {
                appendLine("time: ${LocalDateTime.now()}")
                appendLine("thread: ${thread.name}")
                appendLine("app: ${context.packageName} v${versionName()}")
                appendLine(deviceLine())
                appendLine()
                appendLine(Log.getStackTraceString(throwable))
                appendLine("---- breadcrumbs (recent ${RING_TAIL}) ----")
                L.recentLines(RING_TAIL).forEach(::appendLine)
            },
        )
    }

    private fun versionName(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "?"

    private companion object {
        const val TAG_SELF = "CrashGuard"
        const val PATTERN_FILE = "yyyyMMdd-HHmmss"
        const val RING_TAIL = 100
    }
}

/** Rotating file sink: app-yyyyMMdd.log, rolls by day and size, keeps [MAX_FILES]. */
internal class FileLogWriter(
    private val dir: File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val channel = Channel<String>(Channel.UNLIMITED)

    fun start() {
        scope.launch(io) {
            for (line in channel) append(line)
        }
    }

    fun enqueue(line: String) {
        channel.trySend(line)
    }

    private fun append(line: String) {
        runCatching {
            dir.mkdirs()
            val file = File(dir, "app-${today()}.log")
            if (file.exists() && file.length() > MAX_FILE_BYTES) rotate()
            file.appendText(line + "\n")
        }.onFailure {
            Log.w(TAG_SELF, "file append failed", it)
        }
    }

    private fun today(): String = DateTimeFormatter.ofPattern(PATTERN_DAY).format(LocalDateTime.now())

    private fun rotate() {
        val current = File(dir, "app-${today()}.log")
        current.renameTo(File(dir, "app-${today()}-${System.currentTimeMillis()}.log"))
        val logs = dir.listFiles { f -> f.name.startsWith("app-") }
            ?.sortedBy { it.name }
            ?: emptyList()
        logs.take(maxOf(0, logs.size - MAX_FILES + 1)).forEach { it.delete() }
    }

    private companion object {
        const val TAG_SELF = "FileLog"
        const val MAX_FILE_BYTES = 512L * 1024
        const val MAX_FILES = 7
        const val PATTERN_DAY = "yyyyMMdd"
    }
}

/** Packs logs + crash files + device info into one zip for user export. */
object LogExporter {
    /** Writes diagnostic-<stamp>.zip into external files dir; returns the file. */
    fun zip(context: Context): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val out = File(dir, "diagnostic-${DateTimeFormatter.ofPattern(PATTERN_FILE).format(LocalDateTime.now())}.zip")
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            L.logDir(context).listFiles()?.forEach { f -> zip.putFile("logs/${f.name}", f) }
            L.crashDir(context).listFiles()?.forEach { f -> zip.putFile("crash/${f.name}", f) }
            zip.putEntryBytes(
                "device-info.txt",
                buildString {
                    appendLine("app: ${context.packageName} v${versionName(context)}")
                    appendLine(deviceLine())
                    appendLine("exported: ${LocalDateTime.now()}")
                    appendLine()
                    appendLine("---- breadcrumbs (recent ${RING_TAIL}) ----")
                    L.recentLines(RING_TAIL).forEach(::appendLine)
                }.toByteArray(),
            )
        }
        return out
    }

    private fun ZipOutputStream.putFile(entryName: String, file: File) {
        if (!file.isFile) return
        putNextEntry(ZipEntry(entryName))
        file.inputStream().use { it.copyTo(this) }
        closeEntry()
    }

    private fun ZipOutputStream.putEntryBytes(entryName: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(entryName))
        write(bytes)
        closeEntry()
    }

    private fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "?"

    private const val PATTERN_FILE = "yyyyMMdd-HHmmss"
    private const val RING_TAIL = 100
}

/** Device description shared by crash files and export bundles. */
internal fun deviceLine(): String =
    "device: ${Build.MANUFACTURER} ${Build.MODEL} " +
        "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"

/** Application debuggability without referencing the app's BuildConfig. */
fun Context.isDebuggable(): Boolean =
    (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
