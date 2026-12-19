package com.snaggingslop.app

import android.content.Context
import android.net.Uri
import android.util.Base64

/** Server address and optional basic-auth login, kept in private app storage. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("snags", Context.MODE_PRIVATE)

    var serverUrl: String?
        get() = sp.getString("server_url", null)
        set(v) = sp.edit().putString("server_url", v).apply()

    var username: String?
        get() = sp.getString("auth_user", null)?.takeIf { it.isNotEmpty() }
        set(v) = sp.edit().putString("auth_user", v).apply()

    var password: String?
        get() = sp.getString("auth_pass", null)?.takeIf { it.isNotEmpty() }
        set(v) = sp.edit().putString("auth_pass", v).apply()

    fun authHeader(): String? {
        val u = username ?: return null
        val p = password ?: ""
        return "Basic " + Base64.encodeToString("$u:$p".toByteArray(), Base64.NO_WRAP)
    }

    companion object {
        /**
         * Turns "192.168.1.50:3080", "http://nas.local:3080/" or
         * "https://snags.example.com/#/room/3" into a clean origin like
         * "http://192.168.1.50:3080". Returns null if it isn't usable.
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
