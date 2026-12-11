package com.github.damontecres.stashapp.util

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.github.damontecres.stashapp.StashApplication
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlin.coroutines.CoroutineContext

/**
 * A general [CoroutineExceptionHandler] which can optionally show [Toast]s when an exception is thrown
 *
 * Note: a toast will be shown for each parameter given, up to three!
 *
 * @param autoToast automatically show a toast with the exception's message
 * @param toast the toast to show when an exception occurs
 * @param makeToast make a toast to show when an exception occurs
 */
class StashCoroutineExceptionHandler(
    private val autoToast: Boolean = false,
    private val toast: Toast? = null,
    private val makeToast: ((Throwable) -> Toast)? = null,
) : CoroutineExceptionHandler {
    constructor(
        toast: Toast? = null,
        makeToast: ((Throwable) -> Toast)? = null,
    ) : this(false, toast, makeToast)

    override val key: CoroutineContext.Key<*>
        get() = CoroutineExceptionHandler

    override fun handleException(
        context: CoroutineContext,
        exception: Throwable,
    ) {
        if (exception is CancellationException) {
            // Don't log/toast cancellations
            return
        }
        Log.e(TAG, "Exception in coroutine", exception)
        if (toast != null || makeToast != null || autoToast) {
            // Show the toasts on the main thread without blocking. This handler is often invoked
            // on the main thread itself (coroutines launched from a Compose scope), where the
            // previous runBlocking { withContext(Dispatchers.Main) { ... } } deadlocked waiting
            // for the very thread it was blocking, freezing the app until Android killed it (ANR).
            val show = {
                try {
                    toast?.show()
                    makeToast?.let { it(exception).show() }
                    if (autoToast) {
                        Toast
                            .makeText(
                                StashApplication.getApplication(),
                                "Error: ${exception.message}",
                                Toast.LENGTH_LONG,
                            ).show()
                    }
                } catch (ex: Exception) {
                    Log.e(TAG, "Failed to show error toast", ex)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                show()
            } else {
                Handler(Looper.getMainLooper()).post { show() }
            }
        }
    }

    companion object {
        const val TAG = "StashCoroutineExceptionHandler"
    }
}
