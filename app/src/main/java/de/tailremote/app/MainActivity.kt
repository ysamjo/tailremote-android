package de.tailremote.app

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import java.util.concurrent.atomic.AtomicLong

class MainActivity : Activity() {

    companion object {
        const val DEFAULT_URL = "https://families-macbook-air.tail8d09ea.ts.net:7443"
        const val PREFS = "tailremote"
        const val KEY_URL = "url"
    }

    private lateinit var renderer: SurfaceViewRenderer
    private lateinit var webView: WebView
    private lateinit var root: FrameLayout
    private lateinit var overlay: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var errorText: TextView
    private lateinit var spinner: ProgressBar
    private lateinit var imeEdit: EditText
    private lateinit var modButtons: Map<Int, Button>

    private var eglBase: EglBase? = null
    @Volatile private var client: WebRtcClient? = null
    private lateinit var touch: TouchController
    @Volatile private var nativeRunning = false

    @Volatile private var connecting = false
    private val sessionGen = AtomicLong(0)

    private val targetUrl: String
        get() = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_URL, DEFAULT_URL) ?: DEFAULT_URL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        setContentView(root)
        immersive()
    }

    override fun onResume() {
        super.onResume()
        if (nativeRunning) {
            client?.requestKeyframe()
        } else if (!connecting && webView.visibility != View.VISIBLE) {
            startSession()
        }
    }

    override fun onPause() {
        super.onPause()
    }

    override fun onDestroy() {
        sessionGen.incrementAndGet()
        val prev = client
        client = null
        nativeRunning = false
        connecting = false
        val egl = eglBase
        eglBase = null
        if (prev != null) {
            prev.close(onDisposed = { runCatching { egl?.release() } })
            runCatching { renderer.release() }
        } else {
            runCatching { renderer.release() }
            runCatching { egl?.release() }
        }
        super.onDestroy()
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

    // ------------------------------------------------------------------
    // UI
    // ------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildUi() {
        root = FrameLayout(this)

        renderer = SurfaceViewRenderer(this)
        val egl = EglBase.create()
        eglBase = egl
        renderer.init(egl.eglBaseContext, null)
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        touch = TouchController(renderer) { bytes, unreliable -> client?.send(bytes, unreliable) }
        root.addView(
            renderer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // Unsichtbares Eingabefeld als IME-Anker für die Bildschirmtastatur
        imeEdit = EditText(this).apply {
            alpha = 0f
            setTextIsSelectable(false)
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable) {
                    if (s.isNotEmpty()) {
                        client?.send(InputProtocol.text(s.toString()) ?: return, false)
                        s.clear()
                    }
                }
            })
        }
        root.addView(imeEdit, FrameLayout.LayoutParams(1, 1))

        buildWebView()
        buildOverlay()
        buildControlBar()
    }

    private fun buildWebView() {
        webView = WebView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.BLACK)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
            }
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
                    runOnUiThread { request.grant(request.resources) }
                }
            }
        }
        root.addView(
            webView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun buildOverlay() {
        statusText = TextView(this).apply {
            textSize = 16f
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

        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F20B0F14"))
            setPadding(48, 48, 48, 48)
            addView(TextView(this@MainActivity).apply {
                text = "TailRemote"
                textSize = 26f
                setTextColor(Color.parseColor("#4FD1C5"))
                gravity = Gravity.CENTER
            })
            addView(TextView(this@MainActivity).apply {
                text = targetUrl
                textSize = 12f
                setTextColor(Color.parseColor("#9AA7B4"))
                gravity = Gravity.CENTER
                setPadding(0, 6, 0, 24)
            })
            addView(spinner, centerParams())
            addView(statusText, matchParams().apply { setMargins(0, 20, 0, 0) })
            addView(errorText)
            addView(btn("Erneut versuchen") { startSession(force = true) }, matchParams().apply { topMargin = 32 })
            addView(btn("Tailscale öffnen") { TailnetGate.openApp(this@MainActivity) }, matchParams().apply { topMargin = 12 })
            addView(btn("Browser-Fallback") { showWebViewFallback() }, matchParams().apply { topMargin = 12 })
            addView(btn("URL ändern") { askUrl() }, matchParams().apply { topMargin = 12 })
        }
        root.addView(overlay)
    }

    private fun buildControlBar() {
        val defs = linkedMapOf(
            InputProtocol.MOD_META to "⌘",
            InputProtocol.MOD_CTRL to "⌃",
            InputProtocol.MOD_ALT to "⌥",
            InputProtocol.MOD_SHIFT to "⇧",
        )
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#660B0F14"))
            setPadding(8, 4, 8, 4)
            gravity = Gravity.CENTER_VERTICAL
        }
        val modMap = mutableMapOf<Int, Button>()
        for ((bit, label) in defs) {
            val b = Button(this).apply {
                text = label
                transformationMethod = null
                textSize = 15f
                setOnClickListener { toggleModifier(bit, this) }
            }
            modMap[bit] = b
            row.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        val keyBtn = Button(this).apply {
            text = "⌨"
            transformationMethod = null
            setOnClickListener { toggleIme() }
        }
        row.addView(keyBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        modButtons = modMap
        root.addView(
            row,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )
    }

    private fun centerParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { gravity = Gravity.CENTER }

    private fun matchParams() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    )

    private fun toggleModifier(bit: Int, button: Button) {
        val webCode = when (bit) {
            InputProtocol.MOD_META -> "MetaLeft"
            InputProtocol.MOD_CTRL -> "ControlLeft"
            InputProtocol.MOD_ALT -> "AltLeft"
            else -> "ShiftLeft"
        }
        val latched = (touch.modifiers and bit) != 0
        if (latched) {
            touch.modifiers = touch.modifiers and bit.inv()
            client?.send(InputProtocol.key(false, webCode, 0, false) ?: return, false)
            button.alpha = 0.55f
        } else {
            touch.modifiers = touch.modifiers or bit
            client?.send(InputProtocol.key(true, webCode, 0, false) ?: return, false)
            button.alpha = 1f
        }
    }

    private fun toggleIme() {
        if (imeEdit.hasFocus()) {
            imeEdit.clearFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(imeEdit.windowToken, 0)
        } else {
            imeEdit.requestFocus()
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(imeEdit, InputMethodManager.SHOW_IMPLICIT)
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
                startSession()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun showWebViewFallback() {
        val prev = client
        client = null
        nativeRunning = false
        connecting = false
        if (prev != null) Thread { prev.close() }.start()
        overlay.visibility = View.GONE
        renderer.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.loadUrl(targetUrl)
    }

    // ------------------------------------------------------------------
    // Session-Aufbau
    // ------------------------------------------------------------------

    private fun startSession(force: Boolean = false) {
        if (connecting && !force) return
        sessionGen.incrementAndGet()
        connecting = true
        nativeRunning = false
        val prev = client
        client = null
        runOnUiThread {
            webView.visibility = View.GONE
            renderer.visibility = View.VISIBLE
            overlay.visibility = View.VISIBLE
            spinner.visibility = View.VISIBLE
            statusText.text = "Verbinde…"
        }

        Thread {
            prev?.close()
            val (host, port) = hostPort(targetUrl)
            if (host.isBlank()) {
                fail("Keine gültige URL", "Bitte URL prüfen.")
                connecting = false
                return@Thread
            }

            status("Prüfe Tailnet…")
            if (!TailnetGate.isHostReachable(host, port)) {
                status("Tailscale ist aus – verbinde Tailnet…")
                if (!TailnetGate.isInstalled(this)) {
                    fail("Tailscale nicht gefunden", "Tailscale-App installieren und anmelden.")
                    connecting = false
                    return@Thread
                }
                TailnetGate.sendConnect(this)
                if (!pollReachable(host, port, 15_000)) {
                    status("Starte Tailscale…")
                    TailnetGate.openApp(this)
                    Thread.sleep(2500)
                    TailnetGate.sendConnect(this)
                    if (!pollReachable(host, port, 30_000)) {
                        fail(
                            "Verbindung nicht möglich",
                            "Tailscale verbindet nicht. App öffnen, auf Verbinden tippen und zurückkehren."
                        )
                        connecting = false
                        return@Thread
                    }
                }
            }

            // Native WebRTC-Session
            val api = TailRemoteApi(targetUrl)
            var display: TailRemoteApi.Display? = null
            var lastError: Exception? = null
            var attempt = 0
            while (attempt < 3 && display == null) {
                attempt++
                try {
                    val st = api.status()
                    display = st.displays.firstOrNull { it.primary } ?: st.displays.first()
                } catch (e: Exception) {
                    lastError = e
                    if (e is TailRemoteApi.ApiException && e.status == 401) break
                    if (attempt < 3) Thread.sleep(1200)
                }
            }
            val d = display
            if (d == null) {
                val e = lastError
                if (e is TailRemoteApi.ApiException && e.status == 401) {
                    askToken(api)
                } else {
                    fail("Host nicht erreichbar", e?.message ?: "unbekannt")
                }
                connecting = false
                return@Thread
            }

            runOnUiThread {
                touch.videoAspect = if (d.height > 0) d.width.toFloat() / d.height else 16f / 9f
                status("WebRTC-Verbindung…")
                var created: WebRtcClient? = null
                val c = WebRtcClient(this, api, eglBase!!.eglBaseContext, renderer, object : WebRtcClient.Listener {
                    override fun onConnected() {}
                    override fun onFirstFrame(width: Int, height: Int) {
                        if (client !== created) return
                        if (height > 0) touch.videoAspect = width.toFloat() / height.toFloat()
                        nativeRunning = true
                        connecting = false
                        runOnUiThread { overlay.visibility = View.GONE }
                    }
                    override fun onVideoSizeChanged(width: Int, height: Int) {
                        if (client !== created) return
                        if (height > 0) touch.videoAspect = width.toFloat() / height.toFloat()
                    }
                    override fun onClosed(reason: String) {
                        if (client !== created) return
                        client = null
                        nativeRunning = false
                        connecting = false
                        created?.close()
                        if (reason == "AUTH_REQUIRED") {
                            askToken(api)
                        } else {
                            fail("Getrennt", reason)
                        }
                    }
                })
                created = c
                client = c
                c.connect(d.id)
            }
        }.start()
    }

    private fun askToken(api: TailRemoteApi) {
        runOnUiThread {
            val input = EditText(this).apply { hint = "Zugangscode (6 Zeichen)" }
            AlertDialog.Builder(this)
                .setTitle("TailRemote-Auth")
                .setView(input)
                .setPositiveButton("Verbinden") { _, _ ->
                    Thread {
                        try {
                            api.auth(input.text.toString().trim())
                            startSession()
                        } catch (e: Exception) {
                            fail("Auth fehlgeschlagen", e.message ?: "")
                        }
                    }.start()
                }
                .setNegativeButton("Abbrechen", null)
                .show()
        }
    }

    private fun hostPort(url: String): Pair<String, Int> = try {
        val u = android.net.Uri.parse(url)
        Pair(u.host ?: "", if (u.port > 0) u.port else 443)
    } catch (_: Exception) {
        Pair("", 443)
    }

    private fun pollReachable(host: String, port: Int, durationMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + durationMs
        while (System.currentTimeMillis() < deadline) {
            if (TailnetGate.isHostReachable(host, port)) return true
            Thread.sleep(1500)
        }
        return TailnetGate.isHostReachable(host, port)
    }

    private fun status(text: String) = runOnUiThread {
        statusText.text = text
        errorText.text = ""
        spinner.visibility = View.VISIBLE
        overlay.visibility = View.VISIBLE
    }

    private fun fail(title: String, detail: String) = runOnUiThread {
        statusText.text = title
        errorText.text = detail
        spinner.visibility = View.GONE
        overlay.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------------
    // Hardware-Tastatur
    // ------------------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (nativeRunning && webView.visibility != View.VISIBLE) {
            val code = KeyCodes.webCode(event.keyCode)
            if (code != null) {
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0) {
                            client?.send(InputProtocol.key(true, code, KeyCodes.modifiers(event), false) ?: return false, false)
                        } else {
                            client?.send(InputProtocol.key(true, code, KeyCodes.modifiers(event), true) ?: return false, false)
                        }
                        return true
                    }
                    KeyEvent.ACTION_UP -> {
                        client?.send(InputProtocol.key(false, code, KeyCodes.modifiers(event), false) ?: return false, false)
                        return true
                    }
                }
            }
            // Unbekannte Tasten (Umlaute etc.) über TEXT-Kanal
            val chars = event.unicodeChar
            if (event.action == KeyEvent.ACTION_DOWN && chars > 0 && chars != '\n'.code) {
                client?.send(InputProtocol.text(String(Character.toChars(chars))) ?: return false, false)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
