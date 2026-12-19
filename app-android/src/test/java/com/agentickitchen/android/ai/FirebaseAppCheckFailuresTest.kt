package com.agentickitchen.android.ai

import com.agentickitchen.android.appVerificationMessage
import com.agentickitchen.shared.ai.AiFailureType
import com.agentickitchen.shared.ai.AiResult
import com.agentickitchen.shared.ai.KitchenImage
import com.agentickitchen.shared.ai.ShoppingPhotoRequest
import com.google.firebase.ai.type.ServerException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class FirebaseAppCheckFailuresTest {
    // The SDK makes its ServerException constructor internal in Kotlin.
    private fun server(message: String, cause: Throwable? = null): ServerException =
        ServerException::class.java.getDeclaredConstructor(String::class.java, Throwable::class.java)
            .newInstance(message, cause)

    private fun failedReceipt(expectedCategory: String, fail: () -> Nothing): AiResult.Failure = runBlocking {
        val original = FirebaseAiDiagnostics.emit
        val logs = mutableListOf<String>()
        FirebaseAiDiagnostics.emit = { _, message -> logs.add(message) }
        try {
            val provider = FirebaseAiProvider(FirebaseModelGateway { _, _, _ -> fail() })
            val request = ShoppingPhotoRequest(KitchenImage(byteArrayOf(1), "image/jpeg"), "English", true)
            val failure = requireNotNull(provider.scanShoppingPhoto(request).failureOrNull())
            assertTrue(logs.single().contains("kind=RECEIPT result=FAILURE category=$expectedCategory "))
            assertFalse(logs.single().contains("sensitive"))
            assertFalse(failure.toString().contains("sensitive"))
            failure
        } finally {
            FirebaseAiDiagnostics.emit = original
        }
    }

    @Test
    fun explicitRejectionIsSanitizedAndNotRetryable() {
        val failure = failedReceipt("APP_CHECK_REJECTED") {
            throw server("Invalid Firebase App Check token: sensitive")
        }
        assertEquals(AiFailureType.ProviderUnavailable, failure.type)
        assertFalse(failure.retryable)
        assertEquals(FirebaseAppCheckFailures.REJECTED, failure.technicalMessage)
    }

    @Test
    fun attestationFailureInCauseIsRecognized() {
        val failure = failedReceipt("APP_CHECK_REJECTED") {
            throw server("Forbidden", Exception("Error returned from API. code: 403 body: App attestation failed."))
        }
        assertFalse(failure.retryable)
    }

    @Test
    fun separateExchangeFailureIsDistinguishedFromDirectRejectionAndDoesNotStick() {
        failedReceipt("APP_CHECK_REJECTED_DURING_REQUEST") {
            FirebaseAppCheckFailures.observeExchangeFailure(Exception("code: 403 body: App attestation failed. sensitive"))
            throw server("Forbidden")
        }
        val later = failedReceipt("SERVER_EXCEPTION") { throw server("403 Forbidden") }
        assertTrue(later.retryable)
        assertNull(later.technicalMessage)
    }

    @Test
    fun networkFailureIsNotAnAttestationRejection() {
        val failure = failedReceipt("IO_NETWORK") {
            FirebaseAppCheckFailures.observeExchangeFailure(IOException("sensitive"))
            throw IOException("sensitive")
        }
        assertEquals(AiFailureType.NetworkUnavailable, failure.type)
        assertTrue(failure.retryable)
    }

    @Test
    fun releaseCopyHasNoDeveloperSetupAdvice() {
        listOf(true, false).forEach { isTr ->
            val release = appVerificationMessage(isTr, debug = false)
            assertFalse(release.contains("debug", true))
            assertFalse(release.contains("Firebase"))
            assertTrue(release.contains("Google Play"))
            assertTrue(appVerificationMessage(isTr, debug = true).contains("Firebase App Check"))
        }
    }
}
