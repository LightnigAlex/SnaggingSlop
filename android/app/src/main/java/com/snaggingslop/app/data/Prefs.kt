package com.snaggingslop.app.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ServerConfig(val url: String, val username: String? = null, val password: String? = null) {
    fun authHeader(): String? = username?.takeIf { it.isNotEmpty() }?.let {
        "Basic " + Base64.encodeToString("$it:${password ?: ""}".toByteArray(), Base64.NO_WRAP)
    }
}

/** Server address + optional login, in private app storage. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("snags", Context.MODE_PRIVATE)
    private val _server = MutableStateFlow(load())
    val server: StateFlow<ServerConfig?> = _server

    private fun load(): ServerConfig? {
        val url = sp.getString("server_url", null) ?: return null
        return ServerConfig(url, sp.getString("auth_user", null), sp.getString("auth_pass", null))
    }

    fun save(config: ServerConfig) {
        sp.edit()
            .putString("server_url", config.url)
            .putString("auth_user", config.username ?: "")
            .putString("auth_pass", config.password ?: "")
            .apply()
        _server.value = config
    }

    companion object {
        /**
         * "192.168.1.50:3080", "http://nas.local:3080/" or "https://snags.example.com/#/x"
         * -> a clean origin such as "http://192.168.1.50:3080", or null if unusable.
         */
        fun normalise(input: String): String? {
            var s = input.trim()
            if (s.isEmpty()) return null
            if (!s.contains("://")) s = "http://$s"
            val uri = Uri.parse(s)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.takeIf { it.isNotEmpty() } ?: return null
            val port = if (uri.port != -1) ":${uri.port}" else ""
            return "$scheme://$host$port"
        }
    }
}
