package com.example.database

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed class DriveAuthOutcome {
    data class Authorized(val accessToken: String) : DriveAuthOutcome()
    data class NeedsResolution(val pendingIntent: PendingIntent) : DriveAuthOutcome()
    data class Error(val message: String, val isCancelled: Boolean = false) : DriveAuthOutcome()
}

/**
 * Reactive state holder shared between foreground ViewModel and background WorkManager worker.
 */
object GoogleDriveBackupState {
    const val PREFS_NAME = "expenses_prefs"
    const val KEY_DRIVE_CONNECTED = "drive_connected"
    const val KEY_DRIVE_EMAIL = "drive_connected_email"
    const val KEY_DRIVE_AUTO_ENABLED = "drive_auto_backup_enabled"
    const val KEY_DRIVE_ON_CHANGE = "drive_backup_on_change"
    const val KEY_DRIVE_FREQUENCY = "drive_backup_frequency" // "DAILY" or "WEEKLY"
    const val KEY_DRIVE_FOLDER_ID = "drive_backup_folder_id"
    const val KEY_DRIVE_LAST_INFO = "drive_last_backup_info"
    const val KEY_DRIVE_STATUS_ERROR = "drive_status_error"

    const val FREQ_DAILY = "DAILY"
    const val FREQ_WEEKLY = "WEEKLY"

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _connectedEmail = MutableStateFlow<String?>(null)
    val connectedEmail: StateFlow<String?> = _connectedEmail.asStateFlow()

    private val _isAutoBackupEnabled = MutableStateFlow(false)
    val isAutoBackupEnabled: StateFlow<Boolean> = _isAutoBackupEnabled.asStateFlow()

    private val _isOnChangeEnabled = MutableStateFlow(true)
    val isOnChangeEnabled: StateFlow<Boolean> = _isOnChangeEnabled.asStateFlow()

    private val _backupFrequency = MutableStateFlow(FREQ_DAILY)
    val backupFrequency: StateFlow<String> = _backupFrequency.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _lastBackupInfo = MutableStateFlow<String?>(null)
    val lastBackupInfo: StateFlow<String?> = _lastBackupInfo.asStateFlow()

    private val _statusError = MutableStateFlow<String?>(null)
    val statusError: StateFlow<String?> = _statusError.asStateFlow()

    fun syncFromPrefs(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _isConnected.value = prefs.getBoolean(KEY_DRIVE_CONNECTED, false)
        _connectedEmail.value = prefs.getString(KEY_DRIVE_EMAIL, null)
        _isAutoBackupEnabled.value = prefs.getBoolean(KEY_DRIVE_AUTO_ENABLED, false)
        _isOnChangeEnabled.value = prefs.getBoolean(KEY_DRIVE_ON_CHANGE, true)
        _backupFrequency.value = prefs.getString(KEY_DRIVE_FREQUENCY, FREQ_DAILY) ?: FREQ_DAILY
        _lastBackupInfo.value = prefs.getString(KEY_DRIVE_LAST_INFO, null)
        _statusError.value = prefs.getString(KEY_DRIVE_STATUS_ERROR, null)
    }

    fun setSyncing(syncing: Boolean) {
        _isSyncing.value = syncing
    }

    fun markConnected(context: Context, email: String?, enableAutoByDefault: Boolean = true) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
            .putBoolean(KEY_DRIVE_CONNECTED, true)
            .remove(KEY_DRIVE_STATUS_ERROR)
        if (!email.isNullOrBlank()) {
            editor.putString(KEY_DRIVE_EMAIL, email)
            _connectedEmail.value = email
        }
        if (enableAutoByDefault) {
            editor.putBoolean(KEY_DRIVE_AUTO_ENABLED, true)
            _isAutoBackupEnabled.value = true
        }
        editor.apply()
        _isConnected.value = true
        _statusError.value = null
    }

    fun disconnect(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_DRIVE_CONNECTED, false)
            .putBoolean(KEY_DRIVE_AUTO_ENABLED, false)
            .remove(KEY_DRIVE_EMAIL)
            .remove(KEY_DRIVE_FOLDER_ID)
            .remove(KEY_DRIVE_STATUS_ERROR)
            .apply()
        _isConnected.value = false
        _connectedEmail.value = null
        _isAutoBackupEnabled.value = false
        _statusError.value = null
    }

    fun setAutoBackupEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_DRIVE_AUTO_ENABLED, enabled).apply()
        _isAutoBackupEnabled.value = enabled
    }

    fun setOnChangeEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_DRIVE_ON_CHANGE, enabled).apply()
        _isOnChangeEnabled.value = enabled
    }

    fun setBackupFrequency(context: Context, frequency: String) {
        val normalized = if (frequency == FREQ_WEEKLY) FREQ_WEEKLY else FREQ_DAILY
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_DRIVE_FREQUENCY, normalized).apply()
        _backupFrequency.value = normalized
    }

    fun recordBackupSuccess(context: Context, infoText: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_DRIVE_LAST_INFO, infoText)
            .remove(KEY_DRIVE_STATUS_ERROR)
            .apply()
        _lastBackupInfo.value = infoText
        _statusError.value = null
    }

    fun recordError(context: Context, errorText: String?) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (errorText.isNullOrBlank()) {
            prefs.edit().remove(KEY_DRIVE_STATUS_ERROR).apply()
            _statusError.value = null
        } else {
            prefs.edit().putString(KEY_DRIVE_STATUS_ERROR, errorText).apply()
            _statusError.value = errorText
        }
    }
}

/**
 * Performs Google Drive OAuth2 authorization (drive.file scope) and REST API v3 JSON backup/restore.
 */
class GoogleDriveBackupManager(
    private val context: Context,
    private val database: AppDatabase = AppDatabase.getDatabase(context.applicationContext)
) {
    private val appContext = context.applicationContext
    private val localBackupManager = DatabaseBackupManager(appContext, database)

    companion object {
        private const val TAG = "GoogleDriveBackupMgr"
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val BACKUP_FOLDER_NAME = "Cadê Minha Grana - Backups"
        const val AUTO_BACKUP_FILE_NAME = "cade_minha_grana_backup_auto.json"

        private const val DRIVE_FILES_URL = "https://www.googleapis.com/drive/v3/files"
        private const val DRIVE_UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files"
        private const val DRIVE_ABOUT_URL = "https://www.googleapis.com/drive/v3/about"

        private val uploadMutex = Mutex()

        private val httpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(25, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(45, TimeUnit.SECONDS)
                .build()
        }
    }

    /**
     * Requests a Google Drive OAuth2 access token using Play Services Identity AuthorizationClient.
     * In the background, returns Authorized(token) silently if already granted, or NeedsResolution if user consent is required.
     */
    suspend fun requestDriveAuthorization(preferredEmail: String? = null): DriveAuthOutcome {
        val scopes = listOf(Scope(DRIVE_FILE_SCOPE))
        val savedEmail = preferredEmail
            ?: appContext.getSharedPreferences(GoogleDriveBackupState.PREFS_NAME, Context.MODE_PRIVATE)
                .getString(GoogleDriveBackupState.KEY_DRIVE_EMAIL, null)

        return try {
            val result = try {
                val builder = AuthorizationRequest.builder().setRequestedScopes(scopes)
                if (!savedEmail.isNullOrBlank()) {
                    builder.setAccount(Account(savedEmail, "com.google"))
                }
                Identity.getAuthorizationClient(appContext).authorize(builder.build()).awaitTask()
            } catch (accountErr: Exception) {
                if (!savedEmail.isNullOrBlank()) {
                    Log.w(TAG, "Account-scoped authorization failed, retrying general authorization", accountErr)
                    val fallbackReq = AuthorizationRequest.builder().setRequestedScopes(scopes).build()
                    Identity.getAuthorizationClient(appContext).authorize(fallbackReq).awaitTask()
                } else {
                    throw accountErr
                }
            }

            handleAuthorizationResult(result)
        } catch (e: ApiException) {
            val isCancelled = e.statusCode == CommonStatusCodes.CANCELED
            Log.w(TAG, "Drive authorization ApiException (${e.statusCode}): ${e.message}", e)
            DriveAuthOutcome.Error(
                message = if (isCancelled) {
                    "Autorização cancelada."
                } else {
                    "Falha ao autorizar acesso ao Google Drive (código ${e.statusCode})."
                },
                isCancelled = isCancelled
            )
        } catch (e: Exception) {
            Log.e(TAG, "Drive authorization error", e)
            DriveAuthOutcome.Error(
                message = "Não foi possível conectar ao Google Play Services: ${e.localizedMessage ?: "erro desconhecido"}"
            )
        }
    }

    fun extractAuthorizationFromIntent(data: Intent?): DriveAuthOutcome {
        if (data == null) {
            return DriveAuthOutcome.Error("Autorização cancelada.", isCancelled = true)
        }
        return try {
            val result = Identity.getAuthorizationClient(appContext).getAuthorizationResultFromIntent(data)
            handleAuthorizationResult(result)
        } catch (e: ApiException) {
            val isCancelled = e.statusCode == CommonStatusCodes.CANCELED
            Log.w(TAG, "getAuthorizationResultFromIntent ApiException (${e.statusCode})", e)
            DriveAuthOutcome.Error(
                message = if (isCancelled) "Autorização cancelada." else "Não foi possível concluir a autorização do Google Drive.",
                isCancelled = isCancelled
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing authorization result intent", e)
            DriveAuthOutcome.Error("Erro ao processar autorização: ${e.localizedMessage ?: "erro desconhecido"}")
        }
    }

    private fun handleAuthorizationResult(result: AuthorizationResult): DriveAuthOutcome {
        if (result.hasResolution()) {
            val pi = result.pendingIntent
            if (pi != null) {
                return DriveAuthOutcome.NeedsResolution(pi)
            }
        }
        val token = result.accessToken
        return if (!token.isNullOrBlank()) {
            DriveAuthOutcome.Authorized(token)
        } else {
            DriveAuthOutcome.Error("Token de acesso ao Google Drive não retornado.")
        }
    }

    suspend fun fetchConnectedUserEmail(accessToken: String): String? = withContext(Dispatchers.IO) {
        try {
            val url = DRIVE_ABOUT_URL.toHttpUrl().newBuilder()
                .addQueryParameter("fields", "user(displayName,emailAddress)")
                .build()
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                val userObj = JSONObject(body).optJSONObject("user") ?: return@withContext null
                userObj.optString("emailAddress").takeIf { it.isNotBlank() }
                    ?: userObj.optString("displayName").takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not fetch Drive user email", e)
            null
        }
    }

    /**
     * Uploads or updates the complete Room SQLite database as a lossless UTF-8 .json file in Google Drive.
     */
    suspend fun uploadJsonBackup(
        initialAccessToken: String,
        isAutomatic: Boolean
    ): BackupOperationResult = withContext(Dispatchers.IO) {
        uploadMutex.withLock {
            GoogleDriveBackupState.setSyncing(true)
            try {
                val (jsonPayload, counts) = localBackupManager.buildJsonBackupPayload()
                var token = initialAccessToken

                var result = performDriveUpload(token, jsonPayload, counts, isAutomatic)
                if (!result.first && result.second == 401) {
                    Log.w(TAG, "Drive returned 401; clearing stale token and refreshing once")
                    runCatching { GoogleAuthUtil.clearToken(appContext, token) }
                    when (val refreshed = requestDriveAuthorization()) {
                        is DriveAuthOutcome.Authorized -> {
                            token = refreshed.accessToken
                            result = performDriveUpload(token, jsonPayload, counts, isAutomatic)
                        }
                        is DriveAuthOutcome.NeedsResolution -> {
                            val msg = "Permissão do Google Drive expirada. Toque em 'Fazer backup agora' em Ajustes para reconectar."
                            GoogleDriveBackupState.recordError(appContext, msg)
                            return@withLock BackupOperationResult(false, msg)
                        }
                        is DriveAuthOutcome.Error -> {
                            GoogleDriveBackupState.recordError(appContext, refreshed.message)
                            return@withLock BackupOperationResult(false, refreshed.message)
                        }
                    }
                }

                result.third
            } catch (e: Exception) {
                Log.e(TAG, "Failed uploading JSON backup to Google Drive", e)
                val errMsg = "Falha no envio ao Google Drive: ${e.localizedMessage ?: "verifique sua conexão"}"
                GoogleDriveBackupState.recordError(appContext, errMsg)
                BackupOperationResult(false, errMsg)
            } finally {
                GoogleDriveBackupState.setSyncing(false)
            }
        }
    }

    private fun performDriveUpload(
        accessToken: String,
        jsonPayload: String,
        counts: Triple<Int, Int, Int>,
        isAutomatic: Boolean
    ): Triple<Boolean, Int, BackupOperationResult> {
        val (folderId, folderStatus) = ensureBackupFolder(accessToken)
        if (folderId == null) {
            val msg = if (folderStatus == 401 || folderStatus == 403) {
                "Sem permissão no Google Drive (HTTP $folderStatus). Reconecte sua conta."
            } else {
                "Não foi possível acessar a pasta de backups no Google Drive (HTTP $folderStatus)."
            }
            if (folderStatus != 401) {
                GoogleDriveBackupState.recordError(appContext, msg)
            }
            return Triple(false, folderStatus, BackupOperationResult(false, msg))
        }

        val existingFileId = findExistingAutoBackupFileId(accessToken, folderId)
        val uploadCode = if (existingFileId != null) {
            updateExistingJsonFile(accessToken, existingFileId, jsonPayload)
        } else {
            createNewMultipartJsonFile(accessToken, folderId, jsonPayload)
        }

        if (uploadCode in 200..299) {
            val stamp = SimpleDateFormat("dd/MM/yyyy 'às' HH:mm", Locale("pt", "BR")).format(Date())
            val modePrefix = if (isAutomatic) "Último backup automático" else "Último envio ao Drive"
            val summary = "$modePrefix: $stamp"
            GoogleDriveBackupState.recordBackupSuccess(appContext, summary)
            return Triple(
                true,
                uploadCode,
                BackupOperationResult(
                    success = true,
                    message = "Backup JSON salvo no Google Drive! (${counts.first} gastos, ${counts.second} receitas, ${counts.third} categorias)",
                    expensesCount = counts.first,
                    incomesCount = counts.second,
                    categoriesCount = counts.third
                )
            )
        } else {
            val msg = "Erro ao gravar arquivo JSON no Google Drive (HTTP $uploadCode)."
            if (uploadCode != 401) {
                GoogleDriveBackupState.recordError(appContext, msg)
            }
            return Triple(false, uploadCode, BackupOperationResult(false, msg))
        }
    }

    /**
     * Downloads the most recent JSON backup created by the app in Google Drive and imports it into Room.
     */
    suspend fun restoreLatestJsonFromDrive(
        initialAccessToken: String,
        replaceExisting: Boolean
    ): BackupOperationResult = withContext(Dispatchers.IO) {
        uploadMutex.withLock {
            GoogleDriveBackupState.setSyncing(true)
            try {
                var token = initialAccessToken
                var searchOutcome = findLatestRestorableFile(token)
                if (searchOutcome.second == 401) {
                    runCatching { GoogleAuthUtil.clearToken(appContext, token) }
                    when (val refreshed = requestDriveAuthorization()) {
                        is DriveAuthOutcome.Authorized -> {
                            token = refreshed.accessToken
                            searchOutcome = findLatestRestorableFile(token)
                        }
                        else -> {
                            return@withLock BackupOperationResult(
                                false,
                                "Sessão expirada. Autorize novamente o acesso ao Google Drive."
                            )
                        }
                    }
                }

                val targetFileId = searchOutcome.first
                if (targetFileId == null) {
                    return@withLock BackupOperationResult(
                        false,
                        "Nenhum backup .json encontrado na sua conta do Google Drive."
                    )
                }

                val downloadUrl = "$DRIVE_FILES_URL/$targetFileId".toHttpUrl().newBuilder()
                    .addQueryParameter("alt", "media")
                    .build()
                val downloadReq = Request.Builder()
                    .url(downloadUrl)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()

                val jsonContent = httpClient.newCall(downloadReq).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@withLock BackupOperationResult(
                            false,
                            "Falha ao baixar backup do Google Drive (HTTP ${resp.code})."
                        )
                    }
                    resp.body?.string()?.trim().orEmpty()
                }

                if (jsonContent.isBlank() || !jsonContent.startsWith("{")) {
                    return@withLock BackupOperationResult(
                        false,
                        "O arquivo baixado do Google Drive está vazio ou em formato inválido."
                    )
                }

                val importRes = localBackupManager.importFromJsonText(jsonContent, replaceExisting)
                if (importRes.success) {
                    val stamp = SimpleDateFormat("dd/MM/yyyy 'às' HH:mm", Locale("pt", "BR")).format(Date())
                    GoogleDriveBackupState.recordBackupSuccess(
                        appContext,
                        "Restaurado do Drive em $stamp"
                    )
                }
                importRes
            } catch (e: Exception) {
                Log.e(TAG, "Failed restoring backup from Google Drive", e)
                BackupOperationResult(
                    false,
                    "Erro ao restaurar do Google Drive: ${e.localizedMessage ?: "verifique sua conexão"}"
                )
            } finally {
                GoogleDriveBackupState.setSyncing(false)
            }
        }
    }

    private fun ensureBackupFolder(accessToken: String): Pair<String?, Int> {
        val prefs = appContext.getSharedPreferences(GoogleDriveBackupState.PREFS_NAME, Context.MODE_PRIVATE)
        val cachedFolderId = prefs.getString(GoogleDriveBackupState.KEY_DRIVE_FOLDER_ID, null)

        if (!cachedFolderId.isNullOrBlank()) {
            val checkUrl = "$DRIVE_FILES_URL/$cachedFolderId".toHttpUrl().newBuilder()
                .addQueryParameter("fields", "id,trashed")
                .build()
            val checkReq = Request.Builder()
                .url(checkUrl)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            httpClient.newCall(checkReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string() ?: "{}")
                    if (!obj.optBoolean("trashed", false)) {
                        return cachedFolderId to resp.code
                    }
                } else if (resp.code == 401 || resp.code == 403) {
                    return null to resp.code
                }
            }
        }

        val escapedName = BACKUP_FOLDER_NAME.replace("'", "\\'")
        val query = "mimeType = 'application/vnd.google-apps.folder' and name = '$escapedName' and trashed = false"
        val searchUrl = DRIVE_FILES_URL.toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("spaces", "drive")
            .addQueryParameter("pageSize", "1")
            .addQueryParameter("fields", "files(id,name)")
            .build()

        val searchReq = Request.Builder()
            .url(searchUrl)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        httpClient.newCall(searchReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                return null to resp.code
            }
            val files = JSONObject(resp.body?.string() ?: "{}").optJSONArray("files")
            if (files != null && files.length() > 0) {
                val foundId = files.getJSONObject(0).getString("id")
                prefs.edit().putString(GoogleDriveBackupState.KEY_DRIVE_FOLDER_ID, foundId).apply()
                return foundId to resp.code
            }
        }

        // Create folder
        val folderMeta = JSONObject().apply {
            put("name", BACKUP_FOLDER_NAME)
            put("mimeType", "application/vnd.google-apps.folder")
        }
        val createUrl = DRIVE_FILES_URL.toHttpUrl().newBuilder()
            .addQueryParameter("fields", "id")
            .build()
        val createReq = Request.Builder()
            .url(createUrl)
            .header("Authorization", "Bearer $accessToken")
            .post(folderMeta.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        httpClient.newCall(createReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                return null to resp.code
            }
            val createdId = JSONObject(resp.body?.string() ?: "{}").optString("id").takeIf { it.isNotBlank() }
            if (createdId != null) {
                prefs.edit().putString(GoogleDriveBackupState.KEY_DRIVE_FOLDER_ID, createdId).apply()
            }
            return createdId to resp.code
        }
    }

    private fun findExistingAutoBackupFileId(accessToken: String, folderId: String): String? {
        val query = "'$folderId' in parents and name = '$AUTO_BACKUP_FILE_NAME' and trashed = false"
        val url = DRIVE_FILES_URL.toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("spaces", "drive")
            .addQueryParameter("orderBy", "modifiedTime desc")
            .addQueryParameter("pageSize", "1")
            .addQueryParameter("fields", "files(id,name,modifiedTime)")
            .build()

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val files = JSONObject(resp.body?.string() ?: "{}").optJSONArray("files") ?: return null
            return if (files.length() > 0) files.getJSONObject(0).optString("id").takeIf { it.isNotBlank() } else null
        }
    }

    private fun findLatestRestorableFile(accessToken: String): Pair<String?, Int> {
        val query = "mimeType = 'application/json' and trashed = false and (name = '$AUTO_BACKUP_FILE_NAME' or name contains 'cade_minha_grana_backup')"
        val url = DRIVE_FILES_URL.toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("spaces", "drive")
            .addQueryParameter("orderBy", "modifiedTime desc")
            .addQueryParameter("pageSize", "5")
            .addQueryParameter("fields", "files(id,name,modifiedTime)")
            .build()

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null to resp.code
            val files = JSONObject(resp.body?.string() ?: "{}").optJSONArray("files") ?: return null to resp.code
            val id = if (files.length() > 0) files.getJSONObject(0).optString("id").takeIf { it.isNotBlank() } else null
            return id to resp.code
        }
    }

    private fun updateExistingJsonFile(accessToken: String, fileId: String, jsonPayload: String): Int {
        val url = "$DRIVE_UPLOAD_URL/$fileId".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "media")
            .addQueryParameter("fields", "id,name,modifiedTime")
            .build()

        val body = jsonPayload.toByteArray(Charsets.UTF_8)
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .patch(body)
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                Log.w(TAG, "Drive PATCH update failed (HTTP ${resp.code})")
            }
            return resp.code
        }
    }

    internal fun buildMultipartRelatedBody(
        folderId: String,
        jsonPayload: String,
        boundary: String = "cmg_drive_backup_${System.currentTimeMillis()}"
    ): okhttp3.RequestBody {
        val safeBoundary = boundary.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val metadata = JSONObject().apply {
            put("name", AUTO_BACKUP_FILE_NAME)
            put("mimeType", "application/json")
            put("parents", JSONArray().put(folderId))
            put("description", "Backup automático JSON do banco SQLite Room - Cadê Minha Grana?")
        }

        val multipartString = buildString {
            append("--").append(safeBoundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(metadata.toString()).append("\r\n")
            append("--").append(safeBoundary).append("\r\n")
            append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            append(jsonPayload).append("\r\n")
            append("--").append(safeBoundary).append("--\r\n")
        }

        return multipartString.toByteArray(Charsets.UTF_8)
            .toRequestBody("multipart/related; boundary=$safeBoundary".toMediaType())
    }

    private fun createNewMultipartJsonFile(accessToken: String, folderId: String, jsonPayload: String): Int {
        val body = buildMultipartRelatedBody(folderId, jsonPayload)

        val url = DRIVE_UPLOAD_URL.toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", "id,name,modifiedTime")
            .build()

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .post(body)
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                Log.w(TAG, "Drive multipart POST failed (HTTP ${resp.code})")
            }
            return resp.code
        }
    }
}

private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result ->
        if (cont.isActive) cont.resume(result)
    }
    addOnFailureListener { exception ->
        if (cont.isActive) cont.resumeWithException(exception)
    }
    addOnCanceledListener {
        if (cont.isActive) cont.cancel()
    }
}
