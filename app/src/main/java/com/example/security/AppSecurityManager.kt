package com.example.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.util.Base64
import android.view.WindowManager
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Provides genuine local security & privacy controls:
 * 1. Device Credential / Biometric lock via Android KeyguardManager + PBKDF2-SHA256 App PIN fallback.
 * 2. Recent-apps screen masking (FLAG_SECURE).
 * 3. Optional AES-256-GCM + PBKDF2WithHmacSHA256 (120,000 iterations) encrypted JSON backups.
 */
object AppSecurityManager {

    private const val PREFS_NAME = "expenses_prefs"
    const val KEY_LOCK_ENABLED = "security_app_lock_enabled"
    const val KEY_HIDE_RECENTS = "security_hide_in_recents"
    const val KEY_PIN_HASH = "security_pin_hash_b64"
    const val KEY_PIN_SALT = "security_pin_salt_b64"
    const val ENCRYPTED_BACKUP_FORMAT = "cade_minha_grana_encrypted_v1"

    private const val PBKDF2_ITERATIONS = 120_000
    private const val AES_KEY_BITS = 256
    private const val GCM_TAG_BITS = 128

    fun isAppLockEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOCK_ENABLED, false)
    }

    fun setAppLockEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LOCK_ENABLED, enabled)
            .apply()
    }

    fun isHideInRecentsEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_HIDE_RECENTS, false)
    }

    fun setHideInRecentsEnabled(context: Context, activity: Activity?, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HIDE_RECENTS, enabled)
            .apply()
        activity?.let { applyWindowPrivacyFlag(it, enabled) }
    }

    fun applyWindowPrivacyFlag(activity: Activity, hideInRecents: Boolean) {
        if (hideInRecents) {
            activity.window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun isDeviceCredentialAvailable(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return km?.isDeviceSecure == true
    }

    @Suppress("DEPRECATION")
    fun createDeviceCredentialIntent(context: Context): Intent? {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return null
        if (!km.isDeviceSecure) return null
        return km.createConfirmDeviceCredentialIntent(
            "Desbloquear Cadê Minha Grana?",
            "Confirme sua biometria, padrão ou PIN do aparelho para acessar seus dados financeiros."
        )
    }

    fun hasCustomPin(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return !prefs.getString(KEY_PIN_HASH, null).isNullOrBlank() &&
            !prefs.getString(KEY_PIN_SALT, null).isNullOrBlank()
    }

    fun saveCustomPin(context: Context, rawPin: String) {
        val cleanPin = rawPin.filter { it.isDigit() }
        require(cleanPin.length in 4..6) { "O PIN deve conter entre 4 e 6 dígitos." }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = deriveKeyBytes(cleanPin.toCharArray(), salt)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PIN_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString(KEY_PIN_HASH, Base64.encodeToString(hash, Base64.NO_WRAP))
            .apply()
    }

    fun clearCustomPin(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PIN_SALT)
            .remove(KEY_PIN_HASH)
            .apply()
    }

    fun verifyCustomPin(context: Context, candidatePin: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saltB64 = prefs.getString(KEY_PIN_SALT, null) ?: return false
        val expectedHashB64 = prefs.getString(KEY_PIN_HASH, null) ?: return false
        return try {
            val salt = Base64.decode(saltB64, Base64.NO_WRAP)
            val expectedHash = Base64.decode(expectedHashB64, Base64.NO_WRAP)
            val candidateHash = deriveKeyBytes(candidatePin.toCharArray(), salt)
            MessageDigest.isEqual(expectedHash, candidateHash)
        } catch (_: Exception) {
            false
        }
    }

    // --- AES-256-GCM ENCRYPTED BACKUP ENVELOPE ---

    fun isEncryptedBackupJson(jsonText: String): Boolean {
        val trimmed = jsonText.trim()
        if (!trimmed.startsWith("{")) return false
        return try {
            JSONObject(trimmed).optString("backupFormat") == ENCRYPTED_BACKUP_FORMAT
        } catch (_: Exception) {
            false
        }
    }

    fun encryptBackupPayload(plainJson: String, password: String): String {
        require(password.length >= 4) { "A senha do backup deve ter ao menos 4 caracteres." }
        val random = SecureRandom()
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val keyBytes = deriveKeyBytes(password.toCharArray(), salt)
        val secretKey = SecretKeySpec(keyBytes, "AES")

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))

        val envelope = JSONObject().apply {
            put("backupFormat", ENCRYPTED_BACKUP_FORMAT)
            put("kdf", "PBKDF2WithHmacSHA256")
            put("iterations", PBKDF2_ITERATIONS)
            put("cipher", "AES/GCM/NoPadding")
            put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            put("ciphertext", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
        }
        return envelope.toString(2)
    }

    fun decryptBackupPayload(encryptedEnvelopeJson: String, password: String): String {
        val root = JSONObject(encryptedEnvelopeJson.trim())
        if (root.optString("backupFormat") != ENCRYPTED_BACKUP_FORMAT) {
            throw IllegalArgumentException("Arquivo não é um backup criptografado válido.")
        }
        val iterations = root.optInt("iterations", PBKDF2_ITERATIONS)
        val salt = Base64.decode(root.getString("salt"), Base64.NO_WRAP)
        val iv = Base64.decode(root.getString("iv"), Base64.NO_WRAP)
        val ciphertext = Base64.decode(root.getString("ciphertext"), Base64.NO_WRAP)

        val keyBytes = deriveKeyBytes(password.toCharArray(), salt, iterations)
        val secretKey = SecretKeySpec(keyBytes, "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainBytes = cipher.doFinal(ciphertext)
        return String(plainBytes, Charsets.UTF_8)
    }

    private fun deriveKeyBytes(
        passwordChars: CharArray,
        salt: ByteArray,
        iterations: Int = PBKDF2_ITERATIONS
    ): ByteArray {
        val spec = PBEKeySpec(passwordChars, salt, iterations, AES_KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return try {
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
