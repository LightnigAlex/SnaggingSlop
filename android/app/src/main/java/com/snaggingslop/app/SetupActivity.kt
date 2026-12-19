package com.snaggingslop.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** First-run (and "Change server") screen: asks for the TrueNAS app address. */
class SetupActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var urlField: EditText
    private lateinit var userField: EditText
    private lateinit var passField: EditText
    private lateinit var status: TextView
    private lateinit var connect: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_setup)
        Insets.edgeToEdge(this, findViewById(R.id.setup_root), padForSystemBars = true)

        urlField = findViewById(R.id.url)
        userField = findViewById(R.id.user)
        passField = findViewById(R.id.pass)
        status = findViewById(R.id.status)
        connect = findViewById(R.id.connect)

        prefs.serverUrl?.let { urlField.setText(it) }
        prefs.username?.let { userField.setText(it) }
        prefs.password?.let { passField.setText(it) }

        val editing = intent.getBooleanExtra(EXTRA_EDIT, false) && prefs.serverUrl != null
        findViewById<Button>(R.id.cancel).apply {
            visibility = if (editing) View.VISIBLE else View.GONE
            setOnClickListener { finish() }
        }

        connect.setOnClickListener { tryConnect() }
        urlField.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO) { tryConnect(); true } else false
        }
    }

    private fun showStatus(msg: String?) {
        status.text = msg ?: ""
        status.visibility = if (msg == null) View.GONE else View.VISIBLE
    }

    private fun tryConnect() {
        val url = Prefs.normalise(urlField.text.toString())
        if (url == null) {
            showStatus("That doesn't look like an address. Try something like 192.168.1.50:3080")
            return
        }
        val user = userField.text.toString().trim()
        val pass = passField.text.toString()
        showStatus(null)
        connect.isEnabled = false
        connect.text = "Checking…"

        thread {
            val problem = check(url, user, pass)
            runOnUiThread {
                connect.isEnabled = true
                connect.setText(R.string.connect)
                if (problem == null) {
                    save(url, user, pass)
                } else {
                    showStatus(problem)
                    AlertDialog.Builder(this)
                        .setTitle(R.string.cant_connect)
                        .setMessage("$problem\n\nSave this address anyway?")
                        .setPositiveButton("Save anyway") { _, _ -> save(url, user, pass) }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    /** Returns null if the server looks right, otherwise a human-readable problem. */
    private fun check(url: String, user: String, pass: String): String? {
        try {
            val health = (URL("$url/api/health").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
            }
            val code = health.responseCode
            val body = (if (code in 200..299) health.inputStream else health.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code != 200 || !body.contains("\"ok\"")) {
                return "Something answered at $url, but it doesn't look like the Snagging app."
            }
        } catch (e: Exception) {
            return "Couldn't connect to $url (${e.javaClass.simpleName}: ${e.message}). " +
                "Check the address and port, and that your phone is on the same network as the NAS."
        }
        try {
            val meta = (URL("$url/api/meta").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
                if (user.isNotEmpty()) {
                    val token = android.util.Base64.encodeToString("$user:$pass".toByteArray(), android.util.Base64.NO_WRAP)
                    setRequestProperty("Authorization", "Basic $token")
                }
            }
            if (meta.responseCode == 401) {
                return if (user.isEmpty()) "The server needs a username and password."
                else "The username or password was rejected."
            }
        } catch (_: Exception) {
            // health was fine; let the main screen deal with anything else
        }
        return null
    }

    private fun save(url: String, user: String, pass: String) {
        prefs.serverUrl = url
        prefs.username = user
        prefs.password = pass
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    companion object {
        const val EXTRA_EDIT = "edit"
    }
}
