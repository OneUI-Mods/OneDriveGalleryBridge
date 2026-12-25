package net.ryuya_dev.galleryonedrive

import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** 認証応答を受け取った後、世代が変わっていない場合に限り保存する。 */
internal class RefreshedToken(val value: String, val save: () -> Boolean = { true })

/** 同じ連携世代の要求で更新結果を共有する。通信中は連携解除を妨げない。 */
internal class TokenRefreshCoordinator {
    @Volatile var generation = 0L
        private set
    private var active: CompletableFuture<String>? = null

    @Synchronized
    fun changeSession(commit: () -> Boolean): Boolean {
        if (!commit()) return false
        generation++
        active?.completeExceptionally(SignInRequired())
        active = null
        return true
    }

    fun token(expected: Long, refresh: () -> RefreshedToken): String {
        var owner = false
        val flight = synchronized(this) {
            if (expected != generation) throw SignInRequired()
            active ?: CompletableFuture<String>().also {
                active = it
                owner = true
            }
        }
        if (owner) {
            try {
                val result = refresh()
                synchronized(this) {
                    if (expected != generation) throw SignInRequired()
                    if (!result.save()) throw IOException("Could not save Microsoft session")
                    flight.complete(result.value)
                }
            } catch (error: Throwable) {
                flight.completeExceptionally(error)
            } finally {
                synchronized(this) {
                    if (active === flight) active = null
                }
            }
        }
        val token = try {
            flight.get()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Microsoft authentication interrupted", error)
        } catch (error: ExecutionException) {
            when (val cause = error.cause) {
                is IOException -> throw cause
                is Error -> throw cause
                else -> throw IOException("Microsoft authentication unavailable", cause)
            }
        }
        if (expected != generation) throw SignInRequired()
        return token
    }
}
