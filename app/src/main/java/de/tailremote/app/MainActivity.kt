package de.tailremote.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

class MainActivity : Activity() {

    companion object {
        const val DEFAULT_URL = "https://families-macbook-air.tail8d09ea.ts.net:7443"
        const val PREFS = "tailremote"
        const val KEY_URL = "url"
    }

    private lateinit var webView: WebView
    private lateinit var overlay: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var errorText: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var btnRetry: Button
    private lateinit var btnTailscale: Button
    private lateinit var btnUrl: Button

    @Volatile private var connecting = false
    @Volatile private var loaded = false

    private val targetUrl: String
        get() = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_URL, DEFAULT_URL) ?: DEFAULT_URL

    private fun hostPort(url: String): Pair<String, Int> = try {
        val u = Uri.parse(url)
        Pair(u.host ?: "", if (u.port > 0) u.port else 443)
    } catch (_: Exception) {
        Pair("", 443)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        val root = FrameLayout(this)
        root.addView(
            webView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(overlay)
        setContentView(root)
        immersive()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        // Nach Rueckkehr aus der Tailscale-App (z. B. VPN-Ersteinrichtung) erneut versuchen.
        if (!loaded && !connecting) startConnect()
    }

    override fun onPause() {
        webView.onPause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    private fun immersive() {
        window.insetsController?.let { c ->
            c.hide(WindowInsets.Type.systemBars())
            c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildUi() {
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#000000"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = false
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                loadWithOverviewMode = true
                useWideViewPort = true
                setSupportZoom(false)
            }
            setNetworkAvailable(true)
            webViewClient = TailWebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    // WebRTC (Mikrofon/Kamera) fuer TailRemote erlauben
                    runOnUiThread { request.grant(request.resources) }
                }
            }
        }

        statusText = TextView(this).apply {
            textSize = 17f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        errorText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#9AA7B4"))
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 0)
        }
        spinner = ProgressBar(this)

        fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            transformationMethod = null
            setOnClickListener { onClick() }
        }
        btnRetry = btn("Erneut versuchen") { startConnect() }
        btnTailscale = btn("Tailscale öffnen") { TailnetGate.openApp(this) }
        btnUrl = btn("URL ändern") { askUrl() }

        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E60B0F14"))
            setPadding(48, 48, 48, 48)
            addView(TextView(this@MainActivity).apply {
                text = "TailRemote"
                textSize = 26f
                setTextColor(Color.parseColor("#4FD1C5"))
                gravity = Gravity.CENTER
            })
            addView(TextView(this@MainActivity).apply {
                text = hostPort(targetUrl).first
                textSize = 13f
                setTextColor(Color.parseColor("#9AA7B4"))
                gravity = Gravity.CENTER
                setPadding(0, 6, 0, 28)
            })
            addView(spinner, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER })
            addView(statusText, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 20, 0, 0) })
            addView(errorText)
            addView(btnRetry, rowParams().apply { topMargin = 36 })
            addView(btnTailscale, rowParams().apply { topMargin = 12 })
            addView(btnUrl, rowParams().apply { topMargin = 12 })
        }
    }

    private fun rowParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    )

    private fun showOverlay(status: String, error: String? = null, showButtons: Boolean = false) {
        runOnUiThread {
            statusText.text = status
            errorText.text = error ?: ""
            errorText.visibility = if (error == null) View.GONE else View.VISIBLE
            spinner.visibility = if (showButtons) View.GONE else View.VISIBLE
            btnRetry.visibility = if (showButtons) View.VISIBLE else View.GONE
            btnTailscale.visibility = if (showButtons) View.VISIBLE else View.GONE
            btnUrl.visibility = if (showButtons) View.VISIBLE else View.GONE
            overlay.visibility = View.VISIBLE
        }
    }

    private fun hideOverlay() {
        runOnUiThread {
            loaded = true
            overlay.visibility = View.GONE
        }
    }

    private fun askUrl() {
        val input = EditText(this).apply { setText(targetUrl) }
        AlertDialog.Builder(this)
            .setTitle("TailRemote-URL")
            .setView(input)
            .setPositiveButton("Speichern") { _, _ ->
                getSharedPreferences(PREFS, MODE_PRIVATE)
                    .edit().putString(KEY_URL, input.text.toString().trim()).apply()
                loaded = false
                startConnect()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // ---------------------------------------------------------------------
    // Tailscale-Verbindungslogik
    // ---------------------------------------------------------------------

    private fun startConnect() {
        if (connecting) return
        connecting = true
        loaded = false
        Thread {
            val (host, port) = hostPort(targetUrl)
            if (host.isBlank()) {
                showOverlay("Keine gültige URL", "Bitte URL prüfen.", showButtons = true)
                connecting = false
                return@Thread
            }

            showOverlay("Verbinde mit $host…")
            if (TailnetGate.isHostReachable(host, port)) {
                loadTarget()
                connecting = false
                return@Thread
            }

            // Host nicht erreichbar -> Tailscale ist vermutlich aus. Anmachen.
            if (!TailnetGate.isInstalled(this)) {
                showOverlay(
                    "Tailscale nicht gefunden",
                    "Installiere die Tailscale-App aus dem Play Store und melde dich an.",
                    showButtons = true
                )
                connecting = false
                return@Thread
            }

            showOverlay("Tailscale ist aus – verbinde Tailnet…")
            TailnetGate.sendConnect(this)

            // Phase 1: 15 s pollen (reicht meist, wenn Tailscale im Hintergrund lebt)
            if (pollReachable(host, port, 15_000)) {
                loadTarget()
                connecting = false
                return@Thread
            }

            // Phase 2: Tailscale-App wecken (bringt den Prozess zuverlaessig hoch,
            // noetig auch beim VPN-Ersteinrichten), erneut Broadcast + 30 s pollen
            showOverlay("Starte Tailscale…")
            TailnetGate.openApp(this)
            Thread.sleep(2500)
            TailnetGate.sendConnect(this)
            if (pollReachable(host, port, 30_000)) {
                loadTarget()
            } else {
                showOverlay(
                    "Verbindung nicht möglich",
                    "Tailscale verbindet nicht.\nÖffne Tailscale, tippe auf Verbinden und kehre zurück – TailRemote versucht es dann automatisch.",
                    showButtons = true
                )
            }
            connecting = false
        }.start()
    }

    private fun pollReachable(host: String, port: Int, durationMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + durationMs
        while (System.currentTimeMillis() < deadline) {
            if (TailnetGate.isHostReachable(host, port)) return true
            Thread.sleep(1500)
        }
        return TailnetGate.isHostReachable(host, port)
    }

    private fun loadTarget() {
        showOverlay("Lade TailRemote…")
        runOnUiThread { webView.loadUrl(targetUrl) }
    }

    // ---------------------------------------------------------------------
    // WebView
    // ---------------------------------------------------------------------

    private inner class TailWebViewClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            // Alles ausser dem TailRemote-Host extern oeffnen
            val host = hostPort(targetUrl).first
            return if (url.startsWith("http") && (Uri.parse(url).host == host)) {
                false
            } else {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                true
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (url.startsWith("http")) hideOverlay()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) {
                loaded = false
                showOverlay(
                    "Verbindung verloren",
                    "${error.description}\n\nTailRemote versucht es beim nächsten App-Start erneut.",
                    showButtons = true
                )
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            // ts.net-Zertifikate sind gueltig; echte SSL-Fehler nicht schlucken
            handler.cancel()
            loaded = false
            showOverlay("Zertifikatsfehler", error.toString(), showButtons = true)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
