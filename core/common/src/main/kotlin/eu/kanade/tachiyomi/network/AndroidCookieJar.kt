package eu.kanade.tachiyomi.network

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

class AndroidCookieJar : CookieJar {

    private val manager = CookieManager.getInstance()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val urlString = url.toString()

        cookies.forEach { manager.setCookie(urlString, it.toString()) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        return get(url)
    }

    fun get(url: HttpUrl): List<Cookie> {
        val cookies = manager.getCookie(url.toString())

        return if (cookies != null && cookies.isNotEmpty()) {
            cookies.split(";").mapNotNull { Cookie.parse(url, it.trim()) }
        } else {
            emptyList()
        }
    }

    fun remove(url: HttpUrl, cookieNames: List<String>? = null, maxAge: Int = -1): Int {
        val urlString = url.toString()
        val cookies = manager.getCookie(urlString) ?: return 0

        return matchingCookieNames(cookies, cookieNames)
            .onEach { manager.setCookie(urlString, "$it=;Max-Age=$maxAge") }
            .count()
    }

    fun removeAll() {
        manager.removeAllCookies {}
    }
}

/** CookieManager returns a Cookie header, not Set-Cookie attributes.
 * Only select names here; domain/path metadata cannot be recovered from it.
 */
internal fun matchingCookieNames(header: String, requested: List<String>?): List<String> =
    header.split(';')
        .mapNotNull { entry ->
            val pair = entry.trim()
            val separator = pair.indexOf('=')
            if (separator <= 0) null else pair.substring(0, separator).trim().takeIf { it.isNotEmpty() }
        }
        .filter { requested == null || it in requested }
        .distinct()
