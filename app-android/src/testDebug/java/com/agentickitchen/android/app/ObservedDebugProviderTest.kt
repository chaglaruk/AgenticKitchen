package com.agentickitchen.android.app

import com.agentickitchen.android.ai.FirebaseAppCheckFailures
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.firebase.appcheck.AppCheckProvider
import com.google.firebase.appcheck.AppCheckToken
import org.junit.Assert.*
import org.junit.Test

class ObservedDebugProviderTest {
    @Test
    fun observesFailureOnOriginalTaskWithoutAnotherExchange() {
        val regular = TaskCompletionSource<AppCheckToken>()
        val limited = TaskCompletionSource<AppCheckToken>()
        var calls = 0
        val provider = ObservedDebugProvider(object : AppCheckProvider {
            override fun getToken(): Task<AppCheckToken> {
                calls++
                return regular.task
            }
            override fun getLimitedUseToken() = limited.task
        })
        val before = FirebaseAppCheckFailures.checkpoint()
        assertSame(regular.task, provider.getToken())
        assertSame(limited.task, provider.getLimitedUseToken())
        regular.setException(Exception("code: 403 body: App attestation failed."))
        assertEquals(before + 1, FirebaseAppCheckFailures.checkpoint())
        assertEquals(1, calls)
        limited.setException(Exception("Too many attempts."))
        assertEquals(before + 1, FirebaseAppCheckFailures.checkpoint())
    }
}
