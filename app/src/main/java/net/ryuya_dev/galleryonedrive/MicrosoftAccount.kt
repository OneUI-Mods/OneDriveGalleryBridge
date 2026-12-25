package net.ryuya_dev.galleryonedrive

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ResponseTypeValues
import java.io.IOException
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SignInRequired : IOException()

private const val CLEANUP_PENDING = "catalog_cleanup_pending"

internal fun disconnectSession(store: SharedPreferences): Boolean =
    store.commitOrRestore("session", "pending", CLEANUP_PENDING) {
        remove("session")
        remove("pending")
        putBoolean(CLEANUP_PENDING, true)
    }

/** 削除の途中で終了しても再実行できるよう、すべての後処理が成功してから印を消す。 */
internal fun resumeCatalogCleanup(store: SharedPreferences, clear: () -> Boolean): Boolean {
    if (!store.getBoolean(CLEANUP_PENDING, false)) return true
    if (store.contains("session")) return false
    return try {
        clear() && store.commitOrRestore(CLEANUP_PENDING) { remove(CLEANUP_PENDING) }
    } catch (_: Exception) {
        false
    }
}

internal class MicrosoftAccount(context: Context) {
    private val context = context.applicationContext
    val prefs = context.getSharedPreferences("microsoft-account", Context.MODE_PRIVATE)

    val clientId: String get() = prefs.getString("client", "").orEmpty()
    val connected: Boolean get() = prefs.contains("session")
    val cleanupPending: Boolean get() = prefs.getBoolean(CLEANUP_PENDING, false)
    val generation: Long get() = tokens.generation

    fun authorization(service: AuthorizationService, clientId: String): Intent {
        val client = UUID.fromString(clientId.trim()).toString()
        require(!connected && !cleanupPending && client == clientId.trim().lowercase())
        val request = AuthorizationRequest.Builder(CONFIG, client, ResponseTypeValues.CODE, REDIRECT)
            .setScope("https://graph.microsoft.com/Files.Read offline_access")
            .setPrompt("select_account")
            .build()
        check(prefs.edit().putString("client", client).putString("pending", request.state).commit())
        return service.getAuthorizationRequestIntent(request)
    }

    fun complete(service: AuthorizationService, data: Intent, completed: (Boolean) -> Unit) {
        val response = AuthorizationResponse.fromIntent(data)
        if (response == null || response.request.clientId != clientId ||
            response.request.state != prefs.getString("pending", null) || response.request.redirectUri != REDIRECT) {
            completed(false)
            return
        }
        val state = AuthState(response, AuthorizationException.fromIntent(data))
        service.performTokenRequest(response.createTokenExchangeRequest()) { token, error ->
            state.update(token, error)
            val saved = if (state.isAuthorized && state.refreshToken != null) tokens.changeSession {
                !cleanupPending && response.request.state == prefs.getString("pending", null) &&
                    runCatching { save(state) }.getOrDefault(false)
            } else false
            completed(saved)
        }
    }

    fun accessToken(expectedGeneration: Long = generation): String =
        tokens.token(expectedGeneration) {
            val encrypted = synchronized(tokens) {
                if (generation != expectedGeneration) throw SignInRequired()
                prefs.getString("session", null) ?: throw SignInRequired()
            }
            refreshToken(encrypted)
        }

    private fun refreshToken(encrypted: String): RefreshedToken {
        val original = decrypt(encrypted)
        val state = AuthState.jsonDeserialize(original)
        val signal = CountDownLatch(1)
        var result: String? = null
        var failure: IOException? = null
        val service = AuthorizationService(context)
        try {
            state.performActionWithFreshTokens(service) { access, _, error ->
                if (error != null || access == null) {
                    failure = when (error?.error) {
                        "invalid_grant", "interaction_required", "login_required" -> SignInRequired()
                        else -> IOException("Microsoft authentication unavailable", error)
                    }
                } else result = access
                signal.countDown()
            }
            if (!signal.await(35, TimeUnit.SECONDS)) throw IOException("Microsoft authentication timed out")
            failure?.let { throw it }
            // タイムアウト後に届いた応答からは保存処理を実行しない。
            return RefreshedToken(result ?: throw SignInRequired()) {
                state.jsonSerializeString() == original || save(state)
            }
        } finally {
            service.dispose()
        }
    }

    fun disconnect(expectedGeneration: Long = generation): Boolean = tokens.changeSession {
        expectedGeneration == generation && connected && disconnectSession(prefs)
    }

    private fun save(state: AuthState): Boolean {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        val session = cipher.iv + cipher.doFinal(state.jsonSerializeString().toByteArray(Charsets.UTF_8))
        return prefs.commitOrRestore("session", "pending") {
            putString("session", Base64.encodeToString(session, Base64.NO_WRAP))
            remove("pending")
        }
    }

    private fun decrypt(encoded: String): String {
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        if (bytes.size <= IV_LENGTH) throw SignInRequired()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, IV_LENGTH))
        return String(cipher.doFinal(bytes, IV_LENGTH, bytes.size - IV_LENGTH), Charsets.UTF_8)
    }

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        if (!create) throw SignInRequired()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    companion object {
        private const val KEY_ALIAS = "onedrive-oauth"
        private const val IV_LENGTH = 12
        private val tokens = TokenRefreshCoordinator()
        val REDIRECT: Uri = Uri.parse("dev.ryuya.galleryonedrive://oauth2redirect")
        private val CONFIG = AuthorizationServiceConfiguration(
            Uri.parse("https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize"),
            Uri.parse("https://login.microsoftonline.com/consumers/oauth2/v2.0/token"),
        )
    }
}
