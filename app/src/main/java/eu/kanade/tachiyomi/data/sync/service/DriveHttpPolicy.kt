package eu.kanade.tachiyomi.data.sync.service

import com.google.api.client.http.HttpRequestInitializer

/** Apply to both token exchanges and Drive requests. Never log request bodies or credentials. */
internal object DriveHttpPolicy {
    fun guarded(delegate: HttpRequestInitializer? = null): HttpRequestInitializer =
        HttpRequestInitializer { request ->
            delegate?.initialize(request)
            request.setNumberOfRetries(0)
            request.setFollowRedirects(false)
            request.setLoggingEnabled(false)
            request.setCurlLoggingEnabled(false)
        }
}
