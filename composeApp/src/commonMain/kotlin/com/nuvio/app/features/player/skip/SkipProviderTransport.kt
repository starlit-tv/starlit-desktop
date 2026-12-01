package com.nuvio.app.features.player.skip

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal sealed interface SkipApiResult<out T> {
    data class Data<T>(val value: T) : SkipApiResult<T>
    data object Missing : SkipApiResult<Nothing>
    data class Failed(val retryable: Boolean) : SkipApiResult<Nothing>
}

internal fun skipHttpFailure(status: Int): SkipApiResult<Nothing> = when {
    status == 404 -> SkipApiResult.Missing
    status == 408 || status in 500..599 -> SkipApiResult.Failed(retryable = true)
    else -> SkipApiResult.Failed(retryable = false)
}

/** Lookups have a short deadline and retry at most once; never retry a rate limit immediately. */
internal object SkipProviderTransport {
    private val client by lazy {
        HttpClient {
            expectSuccess = false
            install(HttpTimeout) {
                connectTimeoutMillis = 4_000
                requestTimeoutMillis = 5_000
                socketTimeoutMillis = 5_000
            }
        }
    }

    suspend fun <T> read(
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        decode: (String) -> T,
    ): SkipApiResult<T> {
        val first = attempt(url, headers, body, decode)
        if (first !is SkipApiResult.Failed || !first.retryable) return first
        delay(750)
        return attempt(url, headers, body, decode)
    }

    private suspend fun <T> attempt(
        url: String,
        headers: Map<String, String>,
        body: String?,
        decode: (String) -> T,
    ): SkipApiResult<T> {
        val response = try {
            client.request(url) {
                method = if (body == null) HttpMethod.Get else HttpMethod.Post
                header("Accept", "application/json")
                headers.forEach { (name, value) -> header(name, value) }
                if (body != null) setBody(body)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return SkipApiResult.Failed(retryable = true)
        }
        if (response.status.value !in 200..299) return skipHttpFailure(response.status.value)
        return try {
            SkipApiResult.Data(decode(response.bodyAsText()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            SkipApiResult.Failed(retryable = false)
        }
    }
}
