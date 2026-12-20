package ru.rainedev.sirinmusic

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * On-device diagnostics for field crashes: a rolling log plus a last-chance crash record.
 * The log is intentionally free of credentials, tokens and the server address.
 */
object AppLog {
    private const val LOGCAT_TAG = "SirinMusic"
    private const val FILE_NAME = "app.log"
    private const val MAX_BYTES = 512L * 1024L
    private val lock = Any()
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile private var logFile: File? = null
    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val directory = File(app.filesDir, "diagnostics")
        runCatching { directory.mkdirs() }
        logFile = File(directory, FILE_NAME)
        i("App", "session start ${appVersion(app)}, Android ${Build.VERSION.SDK_INT}, " +
            "${Build.MANUFACTURER} ${Build.MODEL}")
        logPreviousExits(app)

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { recordCrash(app, thread, error) }
            if (previous != null) previous.uncaughtException(thread, error)
            else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }

        if (app is Application) installLifecycle(app)
    }

    fun i(tag: String, message: String) = write("I", tag, message, null)
    fun w(tag: String, message: String) = write("W", tag, message, null)
    fun e(tag: String, message: String, error: Throwable? = null) = write("E", tag, message, error)

    fun sizeBytes(): Long = logFile?.takeIf { it.exists() }?.length() ?: 0L

    fun clear() {
        synchronized(lock) {
            runCatching { logFile?.delete() }
        }
    }

    /** Shares the rolling log file through the existing track-share FileProvider. */
    fun share(context: Context): Boolean {
        val file = logFile?.takeIf { it.exists() && it.length() > 0L } ?: return false
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.trackshare", file)
            val subject = context.getString(R.string.logs_share_subject)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, subject)
                clipData = ClipData.newUri(context.contentResolver, subject, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, context.getString(R.string.logs_share_title)))
        }.isSuccess
    }

    private fun installLifecycle(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                i("Lifecycle", "create ${activity.javaClass.simpleName}")
            }

            override fun onActivityStarted(activity: Activity) {
                i("Lifecycle", "start ${activity.javaClass.simpleName}")
            }

            override fun onActivityResumed(activity: Activity) = Unit

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivityStopped(activity: Activity) {
                i("Lifecycle", "stop ${activity.javaClass.simpleName} finishing=${activity.isFinishing}")
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

            override fun onActivityDestroyed(activity: Activity) {
                i("Lifecycle", "destroy ${activity.javaClass.simpleName} finishing=${activity.isFinishing} " +
                    "changingConfig=${activity.isChangingConfigurations}")
            }
        })
    }

    /** Android keeps recent kills/ANRs/native crashes that never reach the uncaught handler. */
    private fun logPreviousExits(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 2).forEach { info ->
                i("Exit", "reason=${exitReason(info.reason)} time=${info.timestamp} " +
                    "importance=${info.importance} description=${(info.description ?: "").take(200)}")
            }
        }
    }

    private fun exitReason(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit-self"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low-memory"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native-crash"
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "init-failure"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission-change"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "resource-usage"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user-requested"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> reason.toString()
    }

    private fun recordCrash(context: Context, thread: Thread, error: Throwable) {
        e("Crash", "uncaught exception in ${thread.name} (${appVersion(context)})", error)
    }

    @Suppress("DEPRECATION")
    private fun appVersion(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        "version ${info.versionName} ($code)"
    }.getOrDefault("version unknown")

    private fun write(level: String, tag: String, message: String, error: Throwable?) {
        // Unit tests have no Android Log implementation and no installed log file.
        val file = logFile ?: return
        runCatching {
            when (level) {
                "E" -> Log.e(LOGCAT_TAG, "$tag: $message", error)
                "W" -> Log.w(LOGCAT_TAG, "$tag: $message", error)
                else -> Log.i(LOGCAT_TAG, "$tag: $message")
            }
        }
        synchronized(lock) {
            runCatching {
                if (file.length() >= MAX_BYTES) rotate(file)
                FileOutputStream(file, true).use { output ->
                    val timestamp = timeFormat.format(Date())
                    output.write("$timestamp $level/$tag: $message\n".toByteArray())
                    if (error != null) {
                        output.write(Log.getStackTraceString(error).toByteArray())
                        output.write("\n".toByteArray())
                    }
                    output.flush()
                }
            }
        }
    }

    private fun rotate(file: File) {
        val previous = File(file.parentFile, "$FILE_NAME.1")
        runCatching { previous.delete() }
        runCatching { file.renameTo(previous) }
    }
}
