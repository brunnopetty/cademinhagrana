package com.example.nubank

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class NubankNotificationListenerService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var isConnected = false

    companion object {
        private const val TAG = "NubankNotifListener"
        const val PREFS_NAME = "nubank_integration_prefs"
        const val KEY_INTEGRATION_ENABLED = "nubank_sync_enabled"

        private var storeInstance: NubankPendingQueueStore? = null
        private var storeFilesDirPath: String? = null

        fun getStore(context: Context): NubankPendingQueueStore {
            val appCtx = context.applicationContext
            val currentPath = appCtx.filesDir.absolutePath
            val existing = storeInstance
            if (existing != null && storeFilesDirPath == currentPath) {
                return existing
            }
            return synchronized(this) {
                val synced = storeInstance
                if (synced != null && storeFilesDirPath == currentPath) {
                    synced
                } else {
                    NubankPendingQueueStore(appCtx).also {
                        storeInstance = it
                        storeFilesDirPath = currentPath
                    }
                }
            }
        }

        @androidx.annotation.VisibleForTesting
        internal fun resetStoreCacheForTests() {
            synchronized(this) {
                storeInstance = null
                storeFilesDirPath = null
            }
        }

        fun isIntegrationEnabled(context: Context): Boolean {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_INTEGRATION_ENABLED, true)
        }

        fun setIntegrationEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_INTEGRATION_ENABLED, enabled)
                .apply()
        }

        fun isNotificationServiceEnabled(context: Context): Boolean {
            val pkgName = context.packageName
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            if (!flat.isNullOrEmpty()) {
                val names = flat.split(":")
                for (name in names) {
                    val cn = ComponentName.unflattenFromString(name)
                    if (cn != null && cn.packageName == pkgName) {
                        return true
                    }
                }
            }
            return false
        }

        fun getSettingsIntent(): Intent {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            } else {
                Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        if (sbn == null) return

        // Executa interpretação, persistência encriptada e aviso próprio fora da thread principal
        serviceScope.launch {
            processStatusBarNotification(sbn)
        }
    }

    internal suspend fun processStatusBarNotification(
        sbn: StatusBarNotification
    ): NubankPendingQueueStore.EnqueueOutcome? {
        return try {
            // 1. Filtra estritamente o pacote oficial do Nubank
            if (sbn.packageName != NubankNotificationParser.NUBANK_PACKAGE_NAME) return null

            // 2. Verifica se a captura Nubank está habilitada pelo usuário
            if (!isIntegrationEnabled(applicationContext)) return null

            // 3. Ignora notificações silenciosas ou sem conteúdo
            val notification = sbn.notification ?: return null
            val extras = notification.extras ?: return null

            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()

            // 4. Só segue o que passa nas palavras escolhidas em Ajustes
            val rules = NubankKeywordFilter.load(applicationContext)
            if (!NubankKeywordFilter.decide(rules, title, text, bigText, subText).captures) return null

            val postTime = sbn.postTime
            val notificationKey = sbn.key ?: "${sbn.id}_${sbn.postTime}"

            val parsed = NubankNotificationParser.parse(
                title = title,
                text = text,
                bigText = bigText,
                subText = subText,
                notificationKey = notificationKey,
                postTimeMillis = postTime
            )

            // Não enfileira notificações puramente informativas sem valor
            if (parsed.movementType == NubankMovementType.INFORMATIVE_NO_MOVEMENT) {
                return null
            }

            val store = getStore(applicationContext)
            val outcome = store.enqueueWithOutcome(parsed)

            when (outcome) {
                is NubankPendingQueueStore.EnqueueOutcome.Added -> {
                    val activeCount = store.getPendingList().count { !it.isConfirmed && !it.isDiscarded }
                    PendingPurchaseNotifier.notifyPendingMovement(
                        context = applicationContext,
                        item = outcome.item,
                        activePendingCount = activeCount,
                        isUpdate = false
                    )
                }
                is NubankPendingQueueStore.EnqueueOutcome.Updated -> {
                    val activeCount = store.getPendingList().count { !it.isConfirmed && !it.isDiscarded }
                    PendingPurchaseNotifier.notifyPendingMovement(
                        context = applicationContext,
                        item = outcome.item,
                        activePendingCount = activeCount,
                        isUpdate = true
                    )
                }
                is NubankPendingQueueStore.EnqueueOutcome.DuplicateIgnored,
                is NubankPendingQueueStore.EnqueueOutcome.PersistenceFailed -> {
                    // Nunca publica notificação em duplicata ou falha de persistência
                }
            }

            outcome
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Falha ao processar notificação bancária")
            null
        }
    }
}
