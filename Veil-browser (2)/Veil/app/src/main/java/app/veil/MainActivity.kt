package app.veil

import android.app.*
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import android.graphics.drawable.GradientDrawable
import android.view.inputmethod.InputMethodManager
import android.content.*
import android.net.Uri
import android.os.*
import android.view.*
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*
import androidx.webkit.*
import java.io.ByteArrayInputStream

class MainActivity : Activity() {
    // A tab is just data. Only the few most recently used ones own a WebView.
    private class Tab(var url: String, var title: String, val incognito: Boolean) {
        var web: WebView? = null
        var state: Bundle? = null
    }
    private val tabs = mutableListOf<Tab>()
    private val live = mutableListOf<Tab>() // most recent first
    private val maxLive = 4
    private var now = 0
    private lateinit var bar: EditText
    private lateinit var stage: FrameLayout
    private lateinit var root: LinearLayout
    private val prefs by lazy { getSharedPreferences("veil", MODE_PRIVATE) }
    private val web get() = tabs[now].web!!
    private var count = 0
    private lateinit var progress: ProgressBar
    private lateinit var home: TextView
    private lateinit var shield: TextView
    private lateinit var tabButton: TextView
    private var full: Player? = null
    private val frames = java.util.WeakHashMap<WebView, MutableSet<JavaScriptReplyProxy>>()
    private lateinit var topBar: View
    private lateinit var bottomBar: View
    private var barsShown = true
    private var travel = 0
    private var toggledAt = 0L
    private var fullDone: WebChromeClient.CustomViewCallback? = null
    private val dark get() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val paper get() = if (dark) 0xFF15202B.toInt() else 0xFFF3F6F8.toInt()
    private val field get() = if (dark) 0xFF243447.toInt() else 0xFFFFFFFF.toInt()
    private val ink get() = if (dark) 0xFFE8EEF3.toInt() else 0xFF15202B.toInt()
    private val teal = 0xFF0F8B7E.toInt()

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun pill(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(24).toFloat() }
    private fun label(t: String, size: Float, act: (() -> Unit)? = null) = TextView(this).apply {
        text = t; textSize = size; setTextColor(ink); gravity = Gravity.CENTER
        minHeight = dp(48); minWidth = dp(48)
        if (act != null) setOnClickListener { act() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (supports(WebViewFeature.MULTI_PROFILE)) runCatching { ProfileStore.getInstance().deleteProfile("private") }
        bar = EditText(this).apply {
            hint = "Search or enter address"; textSize = 14f
            setSingleLine(); setSelectAllOnFocus(true)
            setTextColor(ink); background = pill(field); setPadding(dp(14), 0, dp(14), 0)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> go(text.toString()); true }
        }
        shield = label("", 12f) { toggleMask() }.apply { minHeight = 0; minWidth = 0 }
        val top = LinearLayout(this).apply {
            setPadding(dp(8), dp(3), dp(8), dp(3)); gravity = Gravity.CENTER_VERTICAL
            addView(bar, LinearLayout.LayoutParams(0, dp(36), 1f))
            addView(shield, LinearLayout.LayoutParams(-2, dp(32)).apply { marginStart = dp(6) })
        }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progress.visibility = View.INVISIBLE
        stage = FrameLayout(this)
        home = label("Veil\n\nType an address or search above.\nLong-press a link to open it in the background.", 18f)
        home.setBackgroundColor(paper); home.setPadding(dp(32), 0, dp(32), 0)
        val nav = LinearLayout(this)
        fun button(t: String, name: String, act: () -> Unit) = label(t, 20f, act).also {
            it.minHeight = 0
            it.contentDescription = name; nav.addView(it, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        button("‹", "Back") { if (web.canGoBack()) web.goBack() }
        button("›", "Forward") { if (web.canGoForward()) web.goForward() }
        button("+", "New tab") { newTab() }
        tabButton = button("1", "Tabs") { showTabs() }
        button("⋮", "Menu") { menu() }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(paper)
            addView(top)
            addView(stage, LinearLayout.LayoutParams(-1, 0, 1f)); addView(nav)
        }
        topBar = top; bottomBar = nav
        setContentView(root)
        Blocker.on = prefs.getBoolean("block", true)
        Blocker.load(filesDir)
        // Service worker requests skip the tab's own request filter.
        ServiceWorkerController.getInstance().setServiceWorkerClient(object : ServiceWorkerClient() {
            override fun shouldInterceptRequest(r: WebResourceRequest) =
                if (Blocker.blocks(r.url.host ?: "")) blank() else null
        })
        mask(prefs.getBoolean("mask", true)) {
            saved("tabs").forEach { val p = it.split("\t"); tabs.add(Tab(p[0], p.getOrElse(1) { "" }, false)) }
            val link = intent?.dataString
            if (link != null || tabs.isEmpty()) newTab(link) else show(prefs.getInt("current", 0).coerceIn(0, tabs.size - 1))
            chip()
        }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); i.dataString?.let { if (tabs.isNotEmpty()) newTab(it) } }

    private fun blank() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    private fun toggleBlocking() {
        Blocker.on = !Blocker.on
        prefs.edit().putBoolean("block", Blocker.on).apply()
        tabs.forEach { sleep(it) } // tabs are rebuilt with the new setting
        show(now)
        say("Ad blocking " + if (Blocker.on) "on" else "off")
    }

    private fun supports(f: String) = WebViewFeature.isFeatureSupported(f)

    private fun mask(on: Boolean, done: () -> Unit) {
        if (!supports(WebViewFeature.PROXY_OVERRIDE)) { say("Update Android System WebView to use Traffic Mask"); done(); return }
        prefs.edit().putBoolean("mask", on).apply()
        val c = ProxyController.getInstance()
        if (on) c.setProxyOverride(ProxyConfig.Builder()
            .addProxyRule("127.0.0.1:${MaskProxy.start()}", ProxyConfig.MATCH_HTTPS).build(), mainExecutor, done)
        else c.clearProxyOverride(mainExecutor, done)
    }

    private fun chip() {
        val on = prefs.getBoolean("mask", true) && supports(WebViewFeature.PROXY_OVERRIDE)
        shield.text = if (on) "Mask on" else "Mask off"
        shield.setTextColor(if (on) 0xFFFFFFFF.toInt() else ink)
        shield.background = pill(if (on) teal else field)
        shield.setPadding(dp(12), 0, dp(12), 0)
    }

    private fun toggleMask() {
        if (tabs.isEmpty()) return
        mask(!prefs.getBoolean("mask", true)) { chip(); web.reload() }
    }

    private fun newTab(url: String? = null, incognito: Boolean = false, background: Boolean = false) {
        if (incognito && !supports(WebViewFeature.MULTI_PROFILE)) return say("Private tabs need a newer WebView")
        tabs.add(Tab(url ?: "", "", incognito))
        tabButton.text = "${tabs.size}"
        if (background) say("Opened in background (${tabs.size} tabs)") else show(tabs.size - 1)
    }

    private fun create(tab: Tab): WebView {
        val w = WebView(this)
        val incognito = tab.incognito
        if (incognito) WebViewCompat.setProfile(w, "private")
        w.setOnScrollChangeListener { _, _, y, _, oldY -> onScrolled(y, y - oldY) }
        if (supports(WebViewFeature.WEB_MESSAGE_LISTENER) && supports(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addWebMessageListener(w, "veilPlayer", setOf("*")) { view, _, _, _, reply ->
                frames.getOrPut(view) { mutableSetOf() }.add(reply)
            }
            WebViewCompat.addDocumentStartJavaScript(w, Player.SCRIPT, setOf("*"))
        }
        if (Blocker.on && supports(WebViewFeature.DOCUMENT_START_SCRIPT))
            WebViewCompat.addDocumentStartJavaScript(w, Blocker.YOUTUBE, setOf("https://youtube.com", "https://*.youtube.com"))
        w.setOnLongClickListener {
            val type = w.hitTestResult.type
            if (type != WebView.HitTestResult.SRC_ANCHOR_TYPE && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)
                return@setOnLongClickListener false
            w.requestFocusNodeHref(Handler(Looper.getMainLooper()) { m ->
                m.data.getString("url")?.let { newTab(address(it), incognito, background = true) }; true
            }.obtainMessage())
            true
        }
        w.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            useWideViewPort = true; loadWithOverviewMode = true
            builtInZoomControls = true; displayZoomControls = false
            allowFileAccess = false; setGeolocationEnabled(false)
            mediaPlaybackRequiresUserGesture = true
        }
        val cookies = if (incognito) WebViewCompat.getProfile(w).cookieManager else CookieManager.getInstance()
        cookies.setAcceptThirdPartyCookies(w, false)
        // Stops WebRTC from exposing network addresses (also disables web video calls).
        if (supports(WebViewFeature.DOCUMENT_START_SCRIPT)) WebViewCompat.addDocumentStartJavaScript(w,
            "window.RTCPeerConnection=undefined;window.webkitRTCPeerConnection=undefined;", setOf("*"))
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                val h = r.url.host ?: return null
                if (r.isForMainFrame || !Blocker.blocks(h)) return null
                count++
                return blank()
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.scheme == "http") { v.loadUrl(r.url.buildUpon().scheme("https").build().toString()); return true }
                if ((r.url.scheme == "mailto" || r.url.scheme == "tel") && r.hasGesture())
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, r.url)) }
                return r.url.scheme != "https"
            }
            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (r.isForMainFrame) say("Couldn't load page: ${e.description}")
            }
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                tab.state = null; sleep(tab, keep = false)
                v.post { if (tabs.getOrNull(now) === tab) show(now) }
                return true
            }
            override fun doUpdateVisitedHistory(v: WebView, url: String, reload: Boolean) {
                tab.url = url
                if (v == tabs.getOrNull(now)?.web) bar.setText(url)
                if (!incognito && !reload && url.startsWith("https")) save("history", url)
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(v: WebView, t: String) { tab.title = t }
            override fun onProgressChanged(v: WebView, p: Int) {
                if (v !== tabs.getOrNull(now)?.web) return
                progress.progress = p; progress.visibility = if (p < 100) View.VISIBLE else View.INVISIBLE
            }
            override fun onShowCustomView(v: View, cb: CustomViewCallback) {
                if (full != null) return cb.onCustomViewHidden()
                full = Player(this@MainActivity, v) { c -> frames[w]?.toList()?.forEach { runCatching { it.postMessage(c) } } }
                fullDone = cb; setContentView(full); immersive(true)
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            override fun onHideCustomView() { exitFull() }
        }
        w.setDownloadListener { link, agent, disposition, mime, _ ->
            if (!link.startsWith("https")) return@setDownloadListener say("Can't download this link")
            val name = URLUtil.guessFileName(link, disposition, mime)
            val req = DownloadManager.Request(Uri.parse(link))
                .addRequestHeader("User-Agent", agent)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, name)
            cookies.getCookie(link)?.let { req.addRequestHeader("Cookie", it) }
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            say("Downloading $name (not masked)")
        }
        if (tab.state?.let { w.restoreState(it) } == null && tab.url.isNotEmpty()) w.loadUrl(tab.url)
        return w
    }

    @Suppress("DEPRECATION")
    private fun immersive(on: Boolean) {
        window.decorView.systemUiVisibility = if (on) View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else 0
    }

    override fun onPictureInPictureModeChanged(on: Boolean, config: Configuration) {
        super.onPictureInPictureModeChanged(on, config); full?.pip(on)
    }

    // Bars change only after a deliberate scroll, so the page is resized once, not on every frame.
    private fun onScrolled(y: Int, dy: Int) {
        if (SystemClock.uptimeMillis() - toggledAt < 350 || bar.hasFocus()) return
        travel = if ((dy > 0) == (travel > 0)) travel + dy else dy
        if (y <= 0 || travel < -dp(32)) bars(true) else if (travel > dp(48) && y > dp(96)) bars(false)
    }

    private fun bars(show: Boolean) {
        if (show == barsShown) return
        barsShown = show; travel = 0; toggledAt = SystemClock.uptimeMillis()
        topBar.visibility = if (show) View.VISIBLE else View.GONE
        bottomBar.visibility = topBar.visibility
    }

    private fun exitFull() {
        if (full == null) return
        full?.removeAllViews(); full = null; setContentView(root); immersive(false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        window.attributes = window.attributes.apply { screenBrightness = -1f }
        fullDone?.onCustomViewHidden(); fullDone = null
    }

    private fun show(i: Int) {
        now = i
        val tab = tabs[i]
        live.firstOrNull()?.web?.onPause()
        val w = tab.web ?: create(tab).also { tab.web = it }
        live.remove(tab); live.add(0, tab)
        while (live.size > maxLive) sleep(live.last())
        stage.removeAllViews(); stage.addView(w); stage.addView(home); stage.addView(progress, FrameLayout.LayoutParams(-1, dp(3), Gravity.TOP)); bars(true); w.onResume(); bar.setText(tab.url); bar.clearFocus()
        home.visibility = if (tab.url.isEmpty()) View.VISIBLE else View.GONE
        tabButton.text = "${tabs.size}"; progress.visibility = View.INVISIBLE
    }

    private fun sleep(tab: Tab, keep: Boolean = true) {
        val w = tab.web ?: return
        if (keep) tab.state = Bundle().also { w.saveState(it) }
        (w.parent as? ViewGroup)?.removeView(w)
        w.destroy(); tab.web = null; live.remove(tab)
    }

    override fun onStop() {
        super.onStop()
        if (tabs.isNotEmpty()) prefs.edit().putString("tabs", tabs.filter { !it.incognito && it.url.isNotEmpty() }
            .joinToString("\n") { it.url + "\t" + it.title.replace(Regex("\\s"), " ") })
            .putInt("current", tabs.take(now).count { !it.incognito && it.url.isNotEmpty() }).apply()
    }

    private fun address(text: String): String {
        val t = text.trim()
        return when {
            t.isEmpty() || t.startsWith("https://") -> t
            t.startsWith("http://") -> "https://" + t.removePrefix("http://")
            '.' in t && ' ' !in t -> "https://$t"
            else -> "https://search.brave.com/search?q=" + Uri.encode(t)
        }
    }

    private fun go(text: String) {
        if (text.isBlank()) return
        val url = address(text)
        tabs[now].url = url; home.visibility = View.GONE
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(bar.windowToken, 0)
        bar.clearFocus(); web.loadUrl(url)
    }

    private fun list(title: String, items: List<String>, pick: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setItems(items.toTypedArray()) { _, i -> pick(i) }.show()
    }

    private fun showTabs() {
        val view = ListView(this)
        val dialog = AlertDialog.Builder(this).setTitle("Tabs").setView(view)
            .setPositiveButton("New tab") { _, _ -> newTab() }
            .setNeutralButton("New private tab") { _, _ -> newTab(incognito = true) }.create()
        view.adapter = object : BaseAdapter() {
            override fun getCount() = tabs.size
            override fun getItem(i: Int) = tabs[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup): View {
                val t = tabs[i]
                val name = (if (t.incognito) "Private: " else "") + t.title.ifEmpty { t.url.ifEmpty { "New tab" } }
                return LinearLayout(this@MainActivity).apply {
                    addView(label(name, 16f) { show(i); dialog.dismiss() }.apply {
                        gravity = Gravity.CENTER_VERTICAL; setSingleLine(); setPadding(dp(20), 0, 0, 0)
                        if (i == now) setTextColor(teal)
                    }, LinearLayout.LayoutParams(0, dp(52), 1f))
                    addView(label("✕", 18f) { close(i); notifyDataSetChanged() }.apply { contentDescription = "Close tab" })
                }
            }
        }
        dialog.show()
        view.setSelection(now)
    }

    private fun close(i: Int) {
        sleep(tabs.removeAt(i), keep = false)
        if (i < now) now--
        if (tabs.isEmpty()) newTab() else show(now.coerceIn(0, tabs.size - 1))
    }

    private fun saved(key: String) = prefs.getString(key, "")!!.split("\n").filter { it.isNotEmpty() }
    private fun save(key: String, url: String) =
        prefs.edit().putString(key, (listOf(url) + (saved(key) - url)).take(200).joinToString("\n")).apply()

    private fun menu() {
        list("$count ads and trackers blocked", listOf("Add bookmark", "Bookmarks", "History", "Downloads",
            "Desktop site", "Find in page", "Share", "Erase my data", "Ad blocking: " + if (Blocker.on) "on" else "off")) { i ->
            val url = tabs[now].url
            when (i) {
                0 -> if (url.isNotEmpty()) { save("marks", url); say("Bookmarked") }
                1, 2 -> saved(if (i == 1) "marks" else "history").let { l ->
                    if (l.isEmpty()) say("Nothing here yet") else list(if (i == 1) "Bookmarks" else "History", l) { go(l[it]) }
                }
                3 -> startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
                4 -> web.settings.apply {
                    userAgentString = if ("X11" in userAgentString) null else "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Safari/537.36"
                    web.reload()
                }
                5 -> find()
                8 -> toggleBlocking()
                6 -> if (url.isNotEmpty()) startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), "Share"))
                7 -> AlertDialog.Builder(this).setMessage("Erase history, cookies, site storage and cache?")
                    .setPositiveButton("Erase") { _, _ ->
                        prefs.edit().remove("history").apply()
                        CookieManager.getInstance().removeAllCookies(null); WebStorage.getInstance().deleteAllData()
                        web.clearCache(true); say("Erased")
                    }.setNegativeButton("Cancel", null).show()
            }
        }
    }

    private fun find() {
        val box = EditText(this).apply { hint = "Text to find"; setSingleLine() }
        val target = web
        val d = AlertDialog.Builder(this).setView(box).setPositiveButton("Next", null).setNegativeButton("Done", null).create()
        d.setOnDismissListener { target.clearMatches() }
        d.show()
        var last = ""
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val q = box.text.toString()
            if (q == last) target.findNext(true) else { last = q; target.findAllAsync(q) }
        }
    }

    private fun say(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            full != null -> exitFull()
            tabs.isNotEmpty() && web.canGoBack() -> web.goBack()
            else -> moveTaskToBack(true)
        }
    }
}
