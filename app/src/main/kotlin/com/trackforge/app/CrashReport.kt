package com.trackforge.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File

/**
 * Minimal crash reporter: stores the stack trace (or the native-crash exit info) and lets the next
 * launch display it in plain views, so a crash on a phone can be diagnosed without adb.
 */
object CrashReport {
    private fun file(ctx: Context) = File(ctx.filesDir, "last_crash.txt")

    private fun header(ctx: Context): String {
        val v = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()
        return "TrackForge $v · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL} · ABI ${Build.SUPPORTED_ABIS.joinToString()}"
    }

    fun install(ctx: Context) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { file(ctx).writeText(header(ctx) + "\nThread: ${t.name}\n\n" + Log.getStackTraceString(e)) }
            prev?.uncaughtException(t, e)
        }
    }

    /** Report to show, or null. Also picks up native crashes that no Java handler can see (API 30+). */
    fun pending(ctx: Context): String? {
        file(ctx).takeIf { it.exists() }?.let { return it.readText().take(12000) }
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val sp = ctx.getSharedPreferences("crash", Context.MODE_PRIVATE)
            val seen = sp.getLong("seen", 0L)
            val info = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
                .firstOrNull { it.timestamp > seen && (it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || it.reason == ApplicationExitInfo.REASON_CRASH || it.reason == ApplicationExitInfo.REASON_INITIALIZATION_FAILURE) }
            if (info != null) {
                sp.edit().putLong("seen", info.timestamp).apply()
                val trace = runCatching { info.traceInputStream?.bufferedReader()?.use { it.readText().take(9000) } }.getOrNull()
                return header(ctx) + "\nFin de processus : reason=${info.reason} status=${info.status} ${info.description ?: ""}\n\n" + (trace ?: "(pas de trace disponible)")
            }
        }
        return null
    }

    fun clear(ctx: Context) { file(ctx).delete() }
}
