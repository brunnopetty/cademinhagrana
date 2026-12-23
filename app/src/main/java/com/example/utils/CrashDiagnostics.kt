package com.example.utils

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.util.Log
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Centralized crash & non-fatal error diagnostics helper.
 * - Installs the uncaught exception handler at most once per process using ApplicationContext
 *   (avoiding Activity leaks or recursive handler chaining on ChromeOS window resizes).
 * - Stores both a pending crash trace (for startup recovery) and a persistent diagnostic history
 *   accessible anytime inside Ajustes > Diagnóstico.
 */
object CrashDiagnostics {
    private const val PREFS_NAME = "expenses_prefs"
    const val KEY_PENDING_CRASH = "last_crash_trace"
    const val KEY_CRASH_HISTORY = "last_crash_history"
    const val KEY_CRASH_TIMESTAMP = "last_crash_timestamp"
    const val KEY_LAST_NON_FATAL = "last_non_fatal_error"

    @Volatile
    private var handlerInstalled = false

    fun installGlobalHandler(context: Context) {
        if (handlerInstalled) return
        synchronized(this) {
            if (handlerInstalled) return
            val appContext = context.applicationContext
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                try {
                    val report = buildDiagnosticReport(
                        context = appContext,
                        title = "ERRO FATAL (ENCERRAMENTO INESPERADO)",
                        source = "Thread: ${thread.name}",
                        throwable = throwable
                    )
                    val stamp = formatNow()
                    appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY_PENDING_CRASH, report)
                        .putString(KEY_CRASH_HISTORY, report)
                        .putString(KEY_CRASH_TIMESTAMP, stamp)
                        .commit()
                } catch (e: Throwable) {
                    Log.e("CrashDiagnostics", "Failed saving crash trace", e)
                } finally {
                    previousHandler?.uncaughtException(thread, throwable)
                }
            }
            handlerInstalled = true
        }
    }

    fun recordNonFatal(context: Context, source: String, throwable: Throwable) {
        try {
            val appContext = context.applicationContext
            val report = buildDiagnosticReport(
                context = appContext,
                title = "AVISO TÉCNICO CAPTURADO (APP MANTIDO ABERTO)",
                source = source,
                throwable = throwable
            )
            val stamp = formatNow()
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAST_NON_FATAL, report)
                .putString(KEY_CRASH_TIMESTAMP, stamp)
                .apply()
        } catch (e: Exception) {
            Log.w("CrashDiagnostics", "Failed recording non-fatal error", e)
        }
    }

    fun getPendingCrash(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PENDING_CRASH, null)
            ?.takeIf { it.isNotBlank() }
    }

    fun acknowledgePendingCrash(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val pending = prefs.getString(KEY_PENDING_CRASH, null)
        val editor = prefs.edit().remove(KEY_PENDING_CRASH)
        // Preserve in history if history was empty (e.g., upgraded from older version)
        if (!pending.isNullOrBlank() && prefs.getString(KEY_CRASH_HISTORY, null).isNullOrBlank()) {
            editor.putString(KEY_CRASH_HISTORY, pending)
            editor.putString(KEY_CRASH_TIMESTAMP, formatNow())
        }
        editor.apply()
    }

    fun getSavedDiagnosticHistory(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val crashHistory = prefs.getString(KEY_CRASH_HISTORY, null)?.takeIf { it.isNotBlank() }
        val nonFatal = prefs.getString(KEY_LAST_NON_FATAL, null)?.takeIf { it.isNotBlank() }
        return when {
            crashHistory != null && nonFatal != null -> "$crashHistory\n\n====================\n\n$nonFatal"
            crashHistory != null -> crashHistory
            nonFatal != null -> nonFatal
            else -> null
        }
    }

    fun getLastDiagnosticTimestamp(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CRASH_TIMESTAMP, null)
            ?.takeIf { it.isNotBlank() }
    }

    fun clearAllDiagnostics(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PENDING_CRASH)
            .remove(KEY_CRASH_HISTORY)
            .remove(KEY_LAST_NON_FATAL)
            .remove(KEY_CRASH_TIMESTAMP)
            .apply()
    }

    fun isChromeOsDevice(context: Context): Boolean {
        return try {
            val pm = context.packageManager
            pm.hasSystemFeature("org.chromium.arc") ||
                pm.hasSystemFeature("org.chromium.arc.device_management") ||
                Build.DEVICE.contains("cheets", ignoreCase = true) ||
                Build.PRODUCT.contains("sdk_gphone", ignoreCase = true).not() && Build.BRAND.equals("chromium", ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    fun buildEnvironmentSummary(context: Context): String {
        val isChromeOs = isChromeOsDevice(context)
        return buildString {
            appendLine("App: Cadê Minha Grana?")
            appendLine("Ambiente: ${if (isChromeOs) "ChromeOS (Container Android ARCVM)" else "Android Nativo"}")
            appendLine("Dispositivo: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Sistema: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        }.trim()
    }

    fun buildDiagnosticReport(
        context: Context,
        title: String,
        source: String,
        throwable: Throwable
    ): String {
        val stack = Log.getStackTraceString(throwable).ifBlank {
            "${throwable::class.java.name}: ${throwable.message ?: "sem mensagem"}"
        }
        return buildString {
            appendLine("=== $title ===")
            appendLine("Data/Hora: ${formatNow()}")
            appendLine("Origem: $source")
            appendLine(buildEnvironmentSummary(context))
            appendLine("Resumo: ${throwable::class.java.simpleName}: ${throwable.message ?: "sem detalhes adicionais"}")
            appendLine("--- Stack Trace ---")
            append(stack.trim())
        }
    }

    fun copyToClipboard(context: Context, label: String, text: String): Boolean {
        return try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
                Toast.makeText(context, "Relatório copiado para a área de transferência!", Toast.LENGTH_SHORT).show()
                true
            } else {
                Toast.makeText(context, "Área de transferência indisponível neste aparelho.", Toast.LENGTH_SHORT).show()
                false
            }
        } catch (e: Exception) {
            Log.e("CrashDiagnostics", "Clipboard copy failed", e)
            Toast.makeText(context, "Não foi possível copiar automaticamente. Selecione o texto manualmente.", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun formatNow(): String {
        return SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale("pt", "BR")).format(Date())
    }
}
