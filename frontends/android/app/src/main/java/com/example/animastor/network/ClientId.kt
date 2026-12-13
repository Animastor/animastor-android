package com.example.animastor.network

import okhttp3.Interceptor
import okhttp3.Response
import java.security.SecureRandom

/**
 * This process, for the server: every write carries it in `X-Client-Id`, the event
 * «the book was changed» brings it back and the app knows its own edits
 * ([BookEvents]). New on every start, stored nowhere. Web twin: api/client.ts CLIENT_ID.
 */
object ClientId {
    const val HEADER = "X-Client-Id"
    val value: String = "android-" + ByteArray(12).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
}

/** Adds [ClientId] to every request that is not a read. */
class ClientIdInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        if (req.method == "GET" || req.method == "HEAD") return chain.proceed(req)
        return chain.proceed(req.newBuilder().header(ClientId.HEADER, ClientId.value).build())
    }
}
