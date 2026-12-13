package com.example.animastor.network

import android.util.Log
import com.example.animastor.BuildConfig
import com.example.animastor.repository.BackendApi
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object RetrofitClient {

    val gson: Gson = GsonBuilder()
        .create()

    // Injected by AnimastorApp (Application.onCreate) before any network use.
    // The backend authenticates via an HttpOnly session cookie (`animastor_sid`)
    // and a guest cookie (`animastor_gid`); OkHttp drops cookies by default, so
    // without a jar the app would lose its session on every cold start.
    private var cookieJar: CookieJar = CookieJar.NO_COOKIES

    fun setCookieJar(jar: CookieJar) {
        cookieJar = jar
    }

    val httpClient: OkHttpClient by lazy {
        // BODY logging only in debug builds. Note: in OkHttp 4.x a BODY-level
        // interceptor reads the whole response body (source.request(Long.MAX_VALUE))
        // before returning it — streaming endpoints must use [streamHttpClient].
        val logging = HttpLoggingInterceptor { msg -> Log.i("HTTP", msg) }
        logging.level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BODY
            else HttpLoggingInterceptor.Level.NONE
        logging.redactHeader("Cookie")
        logging.redactHeader("Set-Cookie")
        logging.redactHeader("Authorization")

        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(2, TimeUnit.MINUTES)
            .readTimeout(15, TimeUnit.MINUTES)
            .callTimeout(15, TimeUnit.MINUTES)
            .retryOnConnectionFailure(true)
            .cookieJar(cookieJar)
            // О1: no okhttp3.Cache here (every request goes to the network);
            // polling paths additionally carry Cache-Control: no-store.
            .addInterceptor(NoStoreInterceptor())
            // Which client wrote — for the events of the book (BookEvents).
            .addInterceptor(ClientIdInterceptor())
            // 401 outside /auth → one login prompt (web parity: client.ts).
            .addInterceptor(LoginRequiredInterceptor { com.example.animastor.repository.AuthStore.requestLogin() })
            .addInterceptor(logging)
            .build()
    }

    /**
     * Client for SSE / streamed responses (AI chat stream, progress stream):
     * same cookie jar, timeouts and connection pool as [httpClient], but without
     * HttpLoggingInterceptor, which would buffer the body until EOF.
     */
    val streamHttpClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .apply { interceptors().removeAll { it is HttpLoggingInterceptor } }
            .build()
    }

    private val retrofit: Retrofit by lazy {
        Retrofit.Builder()
            .baseUrl(BuildConfig.BASE_URL)
            .client(httpClient)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
    }

    val api: BackendApi by lazy {
        retrofit.create(BackendApi::class.java)
    }

    /**
     * Client for the non-idempotent window runs (POST /bootstrap,
     * /bootstrap-next-window, /resume-bootstrap): same jar, timeouts, pool and
     * interceptors as [httpClient], but `retryOnConnectionFailure(false)` —
     * OkHttp must never silently re-send such a POST after a connection
     * failure (a re-sent POST is a second run of the window; bootstrap
     * idempotency, animastor-docs architecture/BOOTSTRAP_IDEMPOTENCY.md).
     */
    val noRetryHttpClient: OkHttpClient by lazy {
        httpClient.newBuilder().retryOnConnectionFailure(false).build()
    }

    /** [BackendApi] over [noRetryHttpClient] — used by Repository for the bootstrap calls. */
    val bootstrapApi: BackendApi by lazy {
        retrofit.newBuilder().client(noRetryHttpClient).build().create(BackendApi::class.java)
    }

    /** VBook v4 hero API (raw responses, null-keeping bodies — repository/HeroApi.kt). */
    val heroApi: com.example.animastor.repository.HeroApi by lazy {
        retrofit.create(com.example.animastor.repository.HeroApi::class.java)
    }

    val baseUrl: String get() = BuildConfig.BASE_URL
}
