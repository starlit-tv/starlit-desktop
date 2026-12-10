package com.nuvio.app.core.ui

import coil3.network.NetworkClient
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkRequestBody
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import com.nuvio.app.core.network.DesktopIPv4FirstDns
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer

internal object DesktopImageNetworkClient : NetworkClient {
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(DesktopIPv4FirstDns())
            .connectionPool(ConnectionPool(16, 2, TimeUnit.MINUTES))
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 48
                    maxRequestsPerHost = 12
                },
            )
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    override suspend fun <T> executeRequest(
        request: NetworkRequest,
        block: suspend (response: NetworkResponse) -> T,
    ): T {
        val okHttpRequest = request.toOkHttpRequest()
        return httpClient.newCall(okHttpRequest).awaitResponse().use { response ->
            block(response.toCoilResponse())
        }
    }

    private suspend fun NetworkRequest.toOkHttpRequest(): Request {
        val builder = Request.Builder().url(url)
        var contentType: String? = null
        headers.asMap().forEach { (name, values) ->
            if (name.equals("Content-Type", ignoreCase = true)) {
                contentType = values.lastOrNull()
            }
            values.forEach { value ->
                builder.addHeader(name, value)
            }
        }
        val requestBody = body?.toOkHttpRequestBody(contentType)
        builder.method(method, requestBody)
        return builder.build()
    }

    private suspend fun NetworkRequestBody.toOkHttpRequestBody(contentType: String?): RequestBody {
        val buffer = Buffer()
        writeTo(buffer)
        return buffer.readByteArray().toRequestBody(contentType?.toMediaTypeOrNull())
    }

    private fun Response.toCoilResponse(): NetworkResponse {
        val networkHeaders = NetworkHeaders.Builder().apply {
            for (index in 0 until headers.size) {
                add(headers.name(index), headers.value(index))
            }
        }.build()
        return NetworkResponse(
            code = code,
            requestMillis = sentRequestAtMillis,
            responseMillis = receivedResponseAtMillis,
            headers = networkHeaders,
            body = body?.source()?.let(::NetworkResponseBody),
            delegate = this,
        )
    }

    private suspend fun Call.awaitResponse(): Response =
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { cancel() }
            enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (!cont.isCancelled) {
                            cont.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        cont.resume(response) { _, _, _ ->
                            response.close()
                        }
                    }
                },
            )
        }
}
