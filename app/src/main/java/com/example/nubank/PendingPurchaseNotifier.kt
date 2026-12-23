package com.example.nubank

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.domain.MoneyFormatter
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * Gerencia notificações próprias do Cadê Minha Grana? para avisar sobre movimentações
 * capturadas do Nubank que aguardam revisão e confirmação manual do usuário.
 *
 * Princípios:
 * - Privacidade estrita: nunca registra valores ou estabelecimentos em logs; oculta detalhes na tela bloqueada.
 * - Segurança: utiliza PendingIntent explícito e imutável autenticado por token interno privado do app.
 * - Idempotência: IDs estáveis derivados do identificador da pendência e criação idempotente de canal.
 */
object PendingPurchaseNotifier {

    private const val TAG = "PendingPurchaseNotifier"

    const val CHANNEL_ID = "nubank_pending_review"
    const val GROUP_KEY_PENDING = "com.aistudio.gastospessoais.NUBANK_PENDING_GROUP"
    const val GROUP_SUMMARY_ID = 99_999

    const val ACTION_REVIEW_PENDING_NUBANK = "com.aistudio.gastospessoais.action.REVIEW_NUBANK_PENDING"
    const val ACTION_REVIEW_PENDING_LIST = "com.aistudio.gastospessoais.action.REVIEW_NUBANK_LIST"
    const val EXTRA_PENDING_ID = "extra_nubank_pending_id"
    const val EXTRA_INTERNAL_TOKEN = "extra_internal_review_token"

    private const val KEY_OWN_ALERTS_ENABLED = "nubank_own_alerts_enabled"
    private const val KEY_POST_NOTIF_PERMISSION_ASKED = "post_notifications_permission_asked"
    private const val SECURITY_PREFS = "nubank_internal_intent_security"
    private const val KEY_INTERNAL_INTENT_TOKEN = "internal_intent_hmac_token"

    sealed interface PublishResult {
        data class Published(val notificationId: Int) : PublishResult
        data object SkippedDisabled : PublishResult
        data object SkippedPermissionDenied : PublishResult
        data object Failed : PublishResult
    }

    data class PendingNotificationCopy(
        val title: String,
        val contentText: String,
        val bigText: String,
        val publicTitle: String,
        val publicText: String,
        val actionLabel: String
    )

    fun isOwnAlertsEnabled(context: Context): Boolean {
        return context.getSharedPreferences(NubankNotificationListenerService.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_OWN_ALERTS_ENABLED, true)
    }

    fun setOwnAlertsEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(NubankNotificationListenerService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_OWN_ALERTS_ENABLED, enabled)
            .apply()
    }

    fun hasAskedPostNotificationsPermission(context: Context): Boolean {
        return context.getSharedPreferences(NubankNotificationListenerService.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_POST_NOTIF_PERMISSION_ASKED, false)
    }

    fun markPostNotificationsPermissionAsked(context: Context) {
        context.getSharedPreferences(NubankNotificationListenerService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_POST_NOTIF_PERMISSION_ASKED, true)
            .apply()
    }

    fun hasPostNotificationsPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun getAppNotificationSettingsIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
        }
    }

    fun notificationIdFor(pendingId: String): Int {
        val hash = pendingId.hashCode() and 0x7FFFFFFF
        return 100_000 + (hash % 1_800_000_000)
    }

    fun ensureChannelExists(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) {
            return
        }

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.pending_notif_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = context.getString(R.string.pending_notif_channel_desc)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        notificationManager.createNotificationChannel(channel)
    }

    fun buildNotificationCopy(
        context: Context,
        item: PendingBankNotification
    ): PendingNotificationCopy {
        val p = item.parsedMovement
        val safeMerchant = p.invoiceNameSuggested
            ?.trim()
            ?.takeIf { it.isNotBlank() && NubankNotificationParser.cleanMerchantCandidate(it) != null }

        val amountText = p.amountCents?.let { MoneyFormatter.formatCents(it) }
        val paymentLabel = when (p.paymentMethodSuggested) {
            "credit_card" -> "Crédito"
            "pix_debit" -> when (p.movementType) {
                NubankMovementType.PIX_SENT,
                NubankMovementType.PIX_RECEIVED -> "Pix"
                else -> "Débito"
            }
            else -> null
        }

        val title = if (safeMerchant != null) {
            context.getString(R.string.pending_notif_title_purchase)
        } else {
            context.getString(R.string.pending_notif_title_generic)
        }

        val detailParts = listOfNotNull(paymentLabel, safeMerchant)
        val detailLine = detailParts.joinToString(" · ")

        val contentText: String
        val bigText: String
        when {
            amountText != null && detailLine.isNotEmpty() -> {
                contentText = "$amountText · $detailLine"
                bigText = "$amountText\n$detailLine"
            }
            amountText != null -> {
                contentText = "$amountText · Toque para revisar"
                bigText = "$amountText\nMovimentação aguardando sua revisão"
            }
            detailLine.isNotEmpty() -> {
                contentText = "$detailLine · Valor a revisar"
                bigText = "$detailLine\nValor a revisar"
            }
            else -> {
                contentText = "Toque para revisar os detalhes"
                bigText = "Movimentação aguardando sua revisão"
            }
        }

        return PendingNotificationCopy(
            title = title,
            contentText = contentText,
            bigText = bigText,
            publicTitle = context.getString(R.string.app_name),
            publicText = context.getString(R.string.pending_notif_public_text),
            actionLabel = context.getString(R.string.pending_notif_action_review)
        )
    }

    fun notifyPendingMovement(
        context: Context,
        item: PendingBankNotification,
        activePendingCount: Int,
        isUpdate: Boolean = false
    ): PublishResult {
        if (!isOwnAlertsEnabled(context)) {
            return PublishResult.SkippedDisabled
        }
        if (!hasPostNotificationsPermission(context)) {
            return PublishResult.SkippedPermissionDenied
        }
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return PublishResult.Failed

        return try {
            ensureChannelExists(context)

            val notifId = notificationIdFor(item.id)
            val copy = buildNotificationCopy(context, item)
            val reviewIntent = buildReviewIntent(context, item.id)
            val contentPendingIntent = PendingIntent.getActivity(
                context,
                notifId,
                reviewIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val publicNotification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_pending)
                .setContentTitle(copy.publicTitle)
                .setContentText(copy.publicText)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_pending)
                .setContentTitle(copy.title)
                .setContentText(copy.contentText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(copy.bigText))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicNotification)
                .setContentIntent(contentPendingIntent)
                .addAction(0, copy.actionLabel, contentPendingIntent)
                .setAutoCancel(true)
                .setOnlyAlertOnce(isUpdate)
                .setGroup(GROUP_KEY_PENDING)
                .setWhen(item.capturedAtMillis)
                .setShowWhen(true)

            loadAppLargeIcon(context)?.let { builder.setLargeIcon(it) }

            notificationManager.notify(notifId, builder.build())

            updateGroupSummary(
                context = context,
                notificationManager = notificationManager,
                activePendingCount = activePendingCount
            )

            PublishResult.Published(notifId)
        } catch (_: SecurityException) {
            Log.w(TAG, "Permissão de notificação indisponível ao publicar aviso")
            PublishResult.SkippedPermissionDenied
        } catch (_: Exception) {
            Log.w(TAG, "Falha não fatal ao publicar notificação de pendência")
            PublishResult.Failed
        }
    }

    fun cancelForItem(
        context: Context,
        pendingId: String,
        remainingActiveCount: Int? = null
    ) {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try {
            notificationManager.cancel(notificationIdFor(pendingId))
            if (remainingActiveCount != null) {
                updateGroupSummary(
                    context = context,
                    notificationManager = notificationManager,
                    activePendingCount = remainingActiveCount
                )
            }
        } catch (_: Exception) {
            Log.w(TAG, "Falha não fatal ao cancelar notificação de pendência")
        }
    }

    private fun updateGroupSummary(
        context: Context,
        notificationManager: NotificationManager,
        activePendingCount: Int
    ) {
        if (activePendingCount < 2) {
            notificationManager.cancel(GROUP_SUMMARY_ID)
            return
        }
        if (!isOwnAlertsEnabled(context) || !hasPostNotificationsPermission(context)) {
            notificationManager.cancel(GROUP_SUMMARY_ID)
            return
        }

        val summaryIntent = buildReviewListIntent(context)
        val summaryPendingIntent = PendingIntent.getActivity(
            context,
            GROUP_SUMMARY_ID,
            summaryIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val publicSummary = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_pending)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.pending_notif_public_text))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val summaryNotification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_pending)
            .setContentTitle(context.getString(R.string.pending_notif_summary_title))
            .setContentText("$activePendingCount compras aguardando revisão")
            .setGroup(GROUP_KEY_PENDING)
            .setGroupSummary(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicSummary)
            .setContentIntent(summaryPendingIntent)
            .build()

        notificationManager.notify(GROUP_SUMMARY_ID, summaryNotification)
    }

    fun buildReviewIntent(context: Context, pendingId: String): Intent {
        return Intent(context, MainActivity::class.java).apply {
            action = ACTION_REVIEW_PENDING_NUBANK
            data = Uri.parse("cmg://nubank/review/${Uri.encode(pendingId)}")
            setPackage(context.packageName)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_PENDING_ID, pendingId)
            putExtra(EXTRA_INTERNAL_TOKEN, getOrCreateInternalToken(context))
        }
    }

    fun buildReviewListIntent(context: Context): Intent {
        return Intent(context, MainActivity::class.java).apply {
            action = ACTION_REVIEW_PENDING_LIST
            data = Uri.parse("cmg://nubank/review-list")
            setPackage(context.packageName)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_INTERNAL_TOKEN, getOrCreateInternalToken(context))
        }
    }

    sealed interface DeepLinkRequest {
        data class OpenPendingItem(val pendingId: String) : DeepLinkRequest
        data object OpenPendingList : DeepLinkRequest
    }

    /**
     * Valida intents recebidos pela Activity principal contra forjamento externo.
     * Exige token interno privado do app e formato UUID estrito para identificadores de pendência.
     */
    fun extractValidatedDeepLink(context: Context, intent: Intent?): DeepLinkRequest? {
        if (intent == null) return null
        val action = intent.action ?: return null
        if (action != ACTION_REVIEW_PENDING_NUBANK && action != ACTION_REVIEW_PENDING_LIST) {
            return null
        }

        val incomingToken = intent.getStringExtra(EXTRA_INTERNAL_TOKEN) ?: return null
        val expectedToken = getOrCreateInternalToken(context)
        val tokenMatches = MessageDigest.isEqual(
            incomingToken.toByteArray(StandardCharsets.UTF_8),
            expectedToken.toByteArray(StandardCharsets.UTF_8)
        )
        if (!tokenMatches) {
            Log.w(TAG, "Intent de revisão rejeitado por token inválido")
            return null
        }

        if (action == ACTION_REVIEW_PENDING_LIST) {
            return DeepLinkRequest.OpenPendingList
        }

        val rawId = intent.getStringExtra(EXTRA_PENDING_ID)?.trim().orEmpty()
        if (!isValidUuid(rawId)) {
            Log.w(TAG, "Intent de revisão rejeitado por identificador inválido")
            return null
        }

        return DeepLinkRequest.OpenPendingItem(rawId)
    }

    private fun isValidUuid(candidate: String): Boolean {
        if (candidate.length != 36) return false
        return try {
            UUID.fromString(candidate).toString().equals(candidate, ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    private fun getOrCreateInternalToken(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(SECURITY_PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_INTERNAL_INTENT_TOKEN, null)
        if (!existing.isNullOrBlank()) return existing

        val random = ByteArray(32)
        SecureRandom().nextBytes(random)
        val generated = Base64.encodeToString(random, Base64.NO_WRAP)
        prefs.edit().putString(KEY_INTERNAL_INTENT_TOKEN, generated).apply()
        return generated
    }

    private fun loadAppLargeIcon(context: Context): Bitmap? {
        return try {
            val drawable = ContextCompat.getDrawable(context, R.mipmap.ic_launcher) ?: return null
            if (drawable is BitmapDrawable) {
                drawable.bitmap
            } else {
                val bitmap = Bitmap.createBitmap(
                    drawable.intrinsicWidth.coerceAtLeast(1),
                    drawable.intrinsicHeight.coerceAtLeast(1),
                    Bitmap.Config.ARGB_8888
                )
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, canvas.width, canvas.height)
                drawable.draw(canvas)
                bitmap
            }
        } catch (_: Exception) {
            null
        }
    }
}
