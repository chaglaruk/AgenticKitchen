package com.agentickitchen.android.app

import com.agentickitchen.android.ai.FirebaseAppCheckFailures
import com.google.android.gms.tasks.Task
import com.google.firebase.appcheck.AppCheckProvider
import com.google.firebase.appcheck.AppCheckToken
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import java.util.concurrent.Executor

internal fun installFirebaseAppCheckProvider() {
    val factory = DebugAppCheckProviderFactory.getInstance()
    FirebaseAppCheck.getInstance().installAppCheckProviderFactory { app ->
        ObservedDebugProvider(factory.create(app))
    }
}

// Firebase AI may report token exchange errors separately from the model request.
// Observe only failures of the existing task. Never read or replace the token.
internal class ObservedDebugProvider(private val delegate: AppCheckProvider) : AppCheckProvider {
    private val direct = Executor { it.run() }

    override fun getToken(): Task<AppCheckToken> = observe(delegate.getToken())

    override fun getLimitedUseToken(): Task<AppCheckToken> = observe(delegate.getLimitedUseToken())

    private fun observe(task: Task<AppCheckToken>): Task<AppCheckToken> {
        task.addOnFailureListener(direct) { FirebaseAppCheckFailures.observeExchangeFailure(it) }
        return task
    }
}
