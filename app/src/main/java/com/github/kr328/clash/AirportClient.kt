package com.github.kr328.clash

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Logs in to a v2board / xboard style panel and returns the current subscription link.
 * Must be called from a background thread.
 */
object AirportClient {
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13; SM-G988B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    fun normalize(panel: String): String {
        var base = panel.trim()

        if (!base.startsWith("http://") && !base.startsWith("https://")) {
            base = "https://$base"
        }

        return base.trimEnd('/')
    }

    fun fetchSubscribeUrl(panel: String, email: String, password: String): String {
        val base = normalize(panel)

        val body = JSONObject()
            .put("email", email)
            .put("password", password)
            .toString()

        val login = request("POST", "$base/api/v1/passport/auth/login", body, null)
        val loginJson = parse(login.second)
            ?: throw IOException("HTTP ${login.first}: 面板返回的不是正常数据，可能有人机验证，或不是 v2board 类面板")

        if (login.first !in 200..299) {
            throw IOException(loginJson.optString("message", "HTTP ${login.first}"))
        }

        val data = loginJson.optJSONObject("data")
            ?: throw IOException(loginJson.optString("message", "登录失败"))

        val auth = data.optString("auth_data")
        val token = data.optString("token")

        if (auth.isNotEmpty()) {
            try {
                val sub = request("GET", "$base/api/v1/user/getSubscribe", null, auth)
                val url = parse(sub.second)?.optJSONObject("data")?.optString("subscribe_url")

                if (!url.isNullOrEmpty()) return url
            } catch (e: IOException) {
            }
        }

        if (token.isNotEmpty()) {
            return "$base/api/v1/client/subscribe?token=$token"
        }

        throw IOException("登录成功，但没有取到订阅链接")
    }

    private fun parse(text: String): JSONObject? {
        return try {
            JSONObject(text)
        } catch (e: Exception) {
            null
        }
    }

    private fun request(method: String, url: String, body: String?, auth: String?): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection

        try {
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "application/json")

            if (auth != null) {
                conn.setRequestProperty("Authorization", auth)
            }

            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

            return Pair(code, text)
        } finally {
            conn.disconnect()
        }
    }
}
