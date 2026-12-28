package com.example.core.util

/**
 * M17: the single shared place that turns an [AppError] into user-facing
 * feedback. Call sites used to repeat `emitToast(error.userMessageFa)`;
 * they now go through here so the presentation rule lives in one spot.
 *
 * Behavior is intentionally identical to the old inline code: the exact
 * Persian [AppError.userMessageFa] text is shown, nothing is added, and no
 * secret-bearing detail is ever included (see [AppError] contract).
 */
object AppErrorHandler {

    /** The exact user-facing message for [error]. */
    fun message(error: AppError): String = error.userMessageFa

    /** Show [error] through [emit] (the ViewModel toast channel). */
    fun show(error: AppError, emit: (String) -> Unit) {
        emit(message(error))
    }

    /**
     * Run [onOk] for [AppResult.Ok]; for [AppResult.Err] show the error via
     * [emit] and run [onError] (if given). Returns true when it was Ok.
     */
    inline fun <T> handle(
        result: AppResult<T>,
        noinline emit: (String) -> Unit,
        noinline onError: (AppError) -> Unit = {},
        onOk: (T) -> Unit
    ): Boolean = when (result) {
        is AppResult.Ok -> {
            onOk(result.value)
            true
        }
        is AppResult.Err -> {
            show(result.error, emit)
            onError(result.error)
            false
        }
    }
}
