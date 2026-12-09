// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunaalbum.core.util
import kotlinx.coroutines.CancellationException

/**
 * Cancellation-safe wrapper for suspending boundary calls: always rethrows
 * [CancellationException] so structured concurrency is never broken, while
 * business failures (BleException / WifiJoinException / IOException / …)
 * land in `Result.failure` like `runCatching` would.
 *
 * NOTE: unlike the android-kotlin-standard template (which catches only
 * IOException/SecurityException/IllegalStateException), this boundary wraps
 * pipelines that throw app-specific exceptions — hence the broad catch with
 * a scoped suppression. Timeout-as-failure sites (withTimeout inside the
 * block) must NOT use this wrapper; they keep `runCatching` behind an
 * `allow-runcatching` annotation.
 */
@Suppress("TooGenericExceptionCaught") // boundary wrapper: app-specific exceptions are business failures
suspend inline fun <T> suspendRunCatching(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
