package com.michlind.packagetracker.data.cloudsync

import com.michlind.packagetracker.domain.cloudsync.AssistantPromptBuilder
import com.michlind.packagetracker.domain.cloudsync.AssistantReadBack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reads the assistant's link the way an assistant does: a plain HTTPS GET of
 * the address from the prompt, with the key in it and nothing else. No
 * sign-in, no token and no Firebase client, so a 200 here means the key alone
 * really opens the summary. The address holds the key: it is never logged and
 * never part of an error.
 */
@Singleton
class AssistantLinkReader @Inject constructor() {

    // Its own client: no interceptors (so nothing logs the address), no cookies, no cache.
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun read(projectId: String, key: String): AssistantReadBack = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(AssistantPromptBuilder.linkAddress(projectId, key)).get().build()
        try {
            client.newCall(request).execute().use { response ->
                AssistantReadBack.of(response.code, response.body.string())
            }
        } catch (e: java.io.IOException) {
            // The message of a network error can quote the address.
            throw java.io.IOException("Couldn't reach the cloud (${e.javaClass.simpleName})")
        }
    }
}
