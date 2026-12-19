package com.agentickitchen.android.ai

import java.util.concurrent.atomic.AtomicLong

/** Only the counter crosses SDK callbacks. No exception, message, token or app ID is retained. */
internal object FirebaseAppCheckFailures {
    const val REJECTED = "firebase_app_check_rejected"
    const val CONCURRENT_REJECTION = "firebase_app_check_rejected_during_request"

    private val rejections = AtomicLong()
    private val forbidden = Regex("""\b(?:code:\s*|http\s+)403\b""", RegexOption.IGNORE_CASE)
    private val explicitRejection = Regex(
        """\bapp[ _-]?check\b.{0,80}\b(?:invalid|rejected|failed|missing|denied|expired|unauthenticated)\b|""" +
            """\b(?:invalid|missing|expired|rejected)\b.{0,40}\bapp[ _-]?check\b|\battestation failed\b""",
        RegexOption.IGNORE_CASE
    )

    fun checkpoint(): Long = rejections.get()

    fun observeExchangeFailure(error: Exception) {
        if (error.hasRejection() || forbidden.containsMatchIn(error.message.orEmpty())) {
            rejections.incrementAndGet()
        }
    }

    // A debug token rejection is app-wide. It may belong to a parallel Firebase operation.
    // Keep it distinct from a rejection explicitly returned for this request.
    fun classify(error: Throwable, before: Long): String? = when {
        error.hasRejection() -> REJECTED
        checkpoint() != before -> CONCURRENT_REJECTION
        else -> null
    }

    private fun Throwable.hasRejection(): Boolean =
        generateSequence(this) { it.cause }.take(5).any {
            explicitRejection.containsMatchIn(it.message.orEmpty().take(1024))
        }
}
