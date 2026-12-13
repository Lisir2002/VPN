package com.riolu.vpn.net

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * 持久化 Cookie：登录态靠 Cookie 维持，进程被杀后仍要保持登录。
 * 落盘走 [SecretStore]，因为会话 Cookie 等同账号凭证。
 */
class PersistentCookieJar(private val store: SecretStore) : CookieJar {

    private val cookies = mutableListOf<Cookie>()
    private val lock = Any()

    init {
        restore()
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            for (cookie in cookies) {
                this.cookies.removeAll {
                    it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path
                }
                if (cookie.expiresAt > now) {
                    this.cookies.add(cookie)
                }
            }
            persist()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(lock) {
        val now = System.currentTimeMillis()
        cookies.filter { it.expiresAt > now && it.matches(url) }
    }

    fun clear() {
        synchronized(lock) {
            cookies.clear()
            store.remove(KEY)
        }
    }

    private fun persist() {
        val text = cookies.joinToString(RECORD_SEPARATOR) { cookie ->
            listOf(
                cookie.name,
                cookie.value,
                cookie.domain,
                cookie.path,
                cookie.expiresAt.toString(),
                cookie.secure.toString(),
                cookie.hostOnly.toString(),
                cookie.httpOnly.toString(),
            ).joinToString(FIELD_SEPARATOR)
        }
        store.put(KEY, text)
    }

    private fun restore() {
        val text = store.get(KEY) ?: return
        text.split(RECORD_SEPARATOR).forEach { record ->
            if (record.isBlank()) return@forEach
            val fields = record.split(FIELD_SEPARATOR)
            if (fields.size < 8) return@forEach
            runCatching {
                val builder = Cookie.Builder()
                    .name(fields[0])
                    .value(fields[1])
                    .path(fields[3])
                    .expiresAt(fields[4].toLong())
                if (fields[6].toBoolean()) {
                    builder.hostOnlyDomain(fields[2])
                } else {
                    builder.domain(fields[2])
                }
                if (fields[5].toBoolean()) builder.secure()
                if (fields[7].toBoolean()) builder.httpOnly()
                cookies.add(builder.build())
            }
        }
    }

    private companion object {
        const val KEY = "portal_cookies"
        const val FIELD_SEPARATOR = "\u0001"
        const val RECORD_SEPARATOR = "\u0002"
    }
}
