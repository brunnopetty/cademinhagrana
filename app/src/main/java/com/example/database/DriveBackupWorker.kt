package com.example.database

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

import com.example.utils.CrashDiagnostics
import kotlinx.coroutines.CancellationException

/**
 * Background CoroutineWorker that silently acquires a fresh Google Drive OAuth token
 * and uploads the Room SQLite database as a lossless .json backup when online.
 */
class DriveBackupWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            val prefs = applicationContext.getSharedPreferences(
                GoogleDriveBackupState.PREFS_NAME,
                Context.MODE_PRIVATE
            )
            val isConnected = prefs.getBoolean(GoogleDriveBackupState.KEY_DRIVE_CONNECTED, false)
            val isAutoEnabled = prefs.getBoolean(GoogleDriveBackupState.KEY_DRIVE_AUTO_ENABLED, false)

            if (!isConnected || !isAutoEnabled) {
                return Result.success()
            }

            val driveManager = GoogleDriveBackupManager(applicationContext)
            when (val auth = driveManager.requestDriveAuthorization()) {
                is DriveAuthOutcome.Authorized -> {
                    val res = driveManager.uploadJsonBackup(
                        initialAccessToken = auth.accessToken,
                        isAutomatic = true
                    )
                    if (res.success) {
                        Result.success()
                    } else if (runAttemptCount < 3) {
                        Result.retry()
                    } else {
                        Result.failure()
                    }
                }
                is DriveAuthOutcome.NeedsResolution -> {
                    GoogleDriveBackupState.recordError(
                        applicationContext,
                        "Autorização do Google Drive pendente. Abra Ajustes e toque em 'Fazer backup agora' para reconectar."
                    )
                    Result.failure()
                }
                is DriveAuthOutcome.Error -> {
                    if (!auth.isCancelled && runAttemptCount < 2) {
                        Result.retry()
                    } else {
                        GoogleDriveBackupState.recordError(applicationContext, auth.message)
                        Result.failure()
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e("DriveBackupWorker", "Unexpected error in background Drive backup worker", t)
            CrashDiagnostics.recordNonFatal(applicationContext, "DriveBackupWorker", t)
            GoogleDriveBackupState.recordError(
                applicationContext,
                "Falha inesperada no backup automático: ${t.localizedMessage ?: t::class.java.simpleName}"
            )
            if (runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
}

/**
 * Coordinates debounced on-change OneTimeWorkRequests and daily/weekly PeriodicWorkRequests.
 */
object DriveBackupScheduler {
    private const val TAG = "DriveBackupScheduler"
    const val UNIQUE_CHANGE_WORK = "cade_minha_grana_drive_change_backup"
    const val UNIQUE_PERIODIC_WORK = "cade_minha_grana_drive_periodic_backup"

    private fun connectedConstraints(): Constraints {
        return Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
    }

    /**
     * Triggered whenever local Room data (expenses, incomes, categories, credit cards) changes.
     * Debounces by 15 seconds so rapid edits coalesce into a single JSON upload once connected.
     */
    fun onLocalDataChanged(context: Context) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(
            GoogleDriveBackupState.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        val isConnected = prefs.getBoolean(GoogleDriveBackupState.KEY_DRIVE_CONNECTED, false)
        val isAutoEnabled = prefs.getBoolean(GoogleDriveBackupState.KEY_DRIVE_AUTO_ENABLED, false)
        val isOnChangeEnabled = prefs.getBoolean(GoogleDriveBackupState.KEY_DRIVE_ON_CHANGE, true)

        if (!isConnected || !isAutoEnabled || !isOnChangeEnabled) return

        try {
            val request = OneTimeWorkRequestBuilder<DriveBackupWorker>()
                .setInitialDelay(15, TimeUnit.SECONDS)
                .setConstraints(connectedConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(appContext).enqueueUniqueWork(
                UNIQUE_CHANGE_WORK,
                ExistingWorkPolicy.REPLACE,
                request
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to enqueue debounced Drive backup work", e)
        }
    }

    /**
     * Schedules or updates the periodic (daily or weekly) background JSON backup to Google Drive.
     */
    fun syncPeriodicSchedule(context: Context) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(
            GoogleDriveBackupState.PREFS_NAME,
            Context.MODE_PRIVATE
        )
        val isConnected = prefs.getBoolean(GoogleDriveBackupState.KEY_DRIVE_CONNECTED, false)
        val isAutoEnabled = prefs.getBoolean(GoogleDriveBackupState.KEY_DRIVE_AUTO_ENABLED, false)
        val frequency = prefs.getString(
            GoogleDriveBackupState.KEY_DRIVE_FREQUENCY,
            GoogleDriveBackupState.FREQ_DAILY
        ) ?: GoogleDriveBackupState.FREQ_DAILY

        try {
            val workManager = WorkManager.getInstance(appContext)
            if (!isConnected || !isAutoEnabled) {
                workManager.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
                workManager.cancelUniqueWork(UNIQUE_CHANGE_WORK)
                return
            }

            val repeatHours = if (frequency == GoogleDriveBackupState.FREQ_WEEKLY) 24L * 7L else 24L
            val periodicRequest = PeriodicWorkRequestBuilder<DriveBackupWorker>(
                repeatHours,
                TimeUnit.HOURS
            )
                .setInitialDelay(repeatHours, TimeUnit.HOURS)
                .setConstraints(connectedConstraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            workManager.enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                periodicRequest
            )
        } catch (e: Exception) {
            Log.w(TAG, "Unable to sync periodic Drive backup schedule", e)
        }
    }

    fun cancelAllBackupWork(context: Context) {
        try {
            val wm = WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork(UNIQUE_CHANGE_WORK)
            wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to cancel Drive backup work", e)
        }
    }
}
