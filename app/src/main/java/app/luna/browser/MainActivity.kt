package app.luna.browser

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------- дизайн-токены ----------
private val BG = 0xFF0E1015.toInt()
private val SURF = 0xFF171A21.toInt()
private val SURF2 = 0xFF222733.toInt()
private val PRIV = 0xFF1B1530.toInt()
private val TEXT = 0xFFE6E9EF.toInt()
private val MUTED = 0xFF8B93A3.toInt()
private val ACC = 0xFFA9C7FF.toInt()
private val WARN = 0xFFFFB454.toInt()

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
private const val DIALOG_THEME = android.R.style.Theme_DeviceDefault_Dialog_Alert
private const val REQ_FILE = 71
private const val REQ_PERMS = 72
private const val ERR_TITLE = "Не удалось загрузить страницу"
private const val DESKTOP_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
private val EXTERNAL_OK = setOf("mailto", "tel", "sms", "smsto", "geo", "market")
private val DEFAULT_SITES = listOf(
    "Google" to "https://www.google.com",
    "YouTube" to "https://www.youtube.com",
    "Wikipedia" to "https://ru.wikipedia.org",
    "GitHub" to "https://github.com",
    "Яндекс" to "https://ya.ru",
    "DuckDuckGo" to "https://duckduckgo.com",
    "Reddit" to "https://www.reddit.com",
    "OpenStreetMap" to "https://www.openstreetmap.org"
)

class Tab(val id: Int, val priv: Boolean, val web: WebView) {
    var title = ""
    var url = ""
    var pending: String? = null // отложенная загрузка восстановленной вкладки
    var desktop = false
    var progress = 100
}

internal class Act(val label: String, val run: () -> Unit)
internal class Row(val title: String, val sub: String, val open: () -> Unit, val delete: (() -> Unit)? = null)

class MainActivity : Activity() {

    private lateinit var store: Store
    private lateinit var defaultUA: String

    private val tabs = mutableListOf<Tab>()
    private var cur: Tab? = null
    private var nextId = 1
    private val closed = mutableListOf<String>()

    private lateinit var root: FrameLayout
    private lateinit var topBar: LinearLayout
    private lateinit var bottomBar: LinearLayout
    private lateinit var address: EditText
    private lateinit var clearBtn: TextView
    private lateinit var starBtn: TextView
    private lateinit var reloadBtn: TextView
    private lateinit var tabCountView: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var content: FrameLayout
    private lateinit var home: ScrollView
    private lateinit var findBar: LinearLayout
    private lateinit var findInput: EditText
    private lateinit var findCount: TextView
    private lateinit var fullHost: FrameLayout

    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var permCb: ((Boolean) -> Unit)? = null

    // =====================================================================
    // Жизненный цикл
    // =====================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        defaultUA = WebSettings.getDefaultUserAgent(this)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        buildUi()
        CookieManager.getInstance().setAcceptCookie(true)

        val f = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(dlReceiver, f, Context.RECEIVER_EXPORTED)
        else registerReceiver(dlReceiver, f)

        val link = intent?.data?.toString()
        if (link != null && isWebUrl(link)) {
            newTab(false, link)
        } else {
            val (urls, idx) = store.loadTabs()
            if (urls.isEmpty()) {
                newTab(false)
            } else {
                urls.forEach { newTab(false, it.ifEmpty { null }, lazy = true, activate = false) }
                select(tabs[idx.coerceIn(0, tabs.lastIndex)])
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val link = intent?.data?.toString()
        if (link != null && isWebUrl(link)) newTab(false, link)
    }

    override fun onPause() {
        super.onPause()
        val normal = tabs.filter { !it.priv }
        if (normal.isNotEmpty()) {
            val idx = normal.indexOf(cur).let { if (it < 0) 0 else it }
            store.saveTabs(normal.map { it.pending ?: it.url }, idx)
        }
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        try { unregisterReceiver(dlReceiver) } catch (e: Exception) { }
        tabs.forEach { try { it.web.destroy() } catch (e: Exception) { } }
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val t = cur
        when {
            customView != null -> hideCustomView()
            findBar.visibility == View.VISIBLE -> closeFind()
            t != null && t.url.isNotEmpty() && t.web.canGoBack() -> t.web.goBack()
            t != null && tabs.size > 1 -> closeTab(t)
            t != null && t.url.isNotEmpty() -> { // единственная вкладка: назад = на главный экран
                t.url = ""
                t.title = ""
                t.web.loadUrl("about:blank")
                showCurrent()
            }
            else -> super.onBackPressed()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_FILE) {
            fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCb = null
        } else {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            val cb = permCb
            permCb = null
            cb?.invoke(grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED })
        }
    }

    // =====================================================================
    // Построение интерфейса
    // =====================================================================

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(color: Int, r: Int, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(r).toFloat()
            if (stroke != 0) setStroke(dp(1), stroke)
        }

    private fun ripple(): Drawable? {
        val ta = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
        val d = ta.getDrawable(0)
        ta.recycle()
        return d
    }

    private fun label(text: String, size: Float = 15f, color: Int = TEXT, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun navBtn(glyph: String, desc: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = glyph
            textSize = 22f
            setTextColor(TEXT)
            gravity = Gravity.CENTER
            contentDescription = desc
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
            background = ripple()
            setOnClickListener { onClick() }
        }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(BG); isFocusableInTouchMode = true }
        val main = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // --- верхняя панель ---
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(4), dp(6))
            setBackgroundColor(SURF)
        }
        val addrBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(SURF2, 22)
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        }
        address = EditText(this).apply {
            hint = "Поиск или адрес"
            setHintTextColor(MUTED)
            setTextColor(TEXT)
            textSize = 15f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(16), 0, dp(4), 0)
            setSelectAllOnFocus(true)
            layoutParams = LinearLayout.LayoutParams(0, MATCH, 1f)
        }
        address.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                submitAddress()
                true
            } else false
        }
        address.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                clearBtn.visibility = if (address.hasFocus() && !s.isNullOrEmpty()) View.VISIBLE else View.GONE
            }
        })
        address.setOnFocusChangeListener { _, focused ->
            clearBtn.visibility = if (focused && address.text.isNotEmpty()) View.VISIBLE else View.GONE
            if (!focused) cur?.let { applyChrome(it) }
        }
        clearBtn = TextView(this).apply {
            text = "✕"
            textSize = 16f
            setTextColor(MUTED)
            gravity = Gravity.CENTER
            contentDescription = "Очистить"
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(dp(40), MATCH)
            setOnClickListener { address.setText("") }
        }
        addrBox.addView(address)
        addrBox.addView(clearBtn)
        starBtn = TextView(this).apply {
            text = "☆"
            textSize = 22f
            setTextColor(ACC)
            gravity = Gravity.CENTER
            contentDescription = "Закладка"
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            background = ripple()
            setOnClickListener { toggleBookmark() }
        }
        topBar.addView(addrBox)
        topBar.addView(starBtn)

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(ACC)
            progressBackgroundTintList = ColorStateList.valueOf(SURF)
            visibility = View.INVISIBLE
        }

        // --- область контента ---
        content = FrameLayout(this)
        home = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true }
        content.addView(home, FrameLayout.LayoutParams(MATCH, MATCH))

        // --- поиск на странице ---
        findBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(SURF)
            setPadding(dp(12), 0, dp(4), 0)
            visibility = View.GONE
        }
        findInput = EditText(this).apply {
            hint = "Найти на странице"
            setHintTextColor(MUTED)
            setTextColor(TEXT)
            textSize = 15f
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        }
        findInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString() ?: ""
                if (q.isEmpty()) {
                    cur?.web?.clearMatches()
                    findCount.text = ""
                } else cur?.web?.findAllAsync(q)
            }
        })
        findCount = label("", 13f, MUTED).apply { setPadding(dp(6), 0, dp(6), 0) }
        findBar.addView(findInput)
        findBar.addView(findCount)
        findBar.addView(findBtn("▲", "Предыдущее") { cur?.web?.findNext(false) })
        findBar.addView(findBtn("▼", "Следующее") { cur?.web?.findNext(true) })
        findBar.addView(findBtn("✕", "Закрыть поиск") { closeFind() })

        // --- нижняя панель ---
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(SURF)
        }
        reloadBtn = navBtn("⟳", "Обновить или остановить") {
            val t = cur
            if (t != null && t.url.isNotEmpty()) {
                if (t.progress in 1..99) t.web.stopLoading() else t.web.reload()
            }
        }
        tabCountView = TextView(this).apply {
            textSize = 12f
            setTextColor(TEXT)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = rounded(Color.TRANSPARENT, 7, TEXT)
        }
        val tabBox = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
            background = ripple()
            isClickable = true
            contentDescription = "Вкладки"
            setOnClickListener { showTabs() }
            addView(tabCountView, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        }
        bottomBar.addView(navBtn("‹", "Назад") { cur?.takeIf { it.web.canGoBack() }?.web?.goBack() })
        bottomBar.addView(navBtn("›", "Вперёд") { cur?.takeIf { it.web.canGoForward() }?.web?.goForward() })
        bottomBar.addView(navBtn("⌂", "Главный экран") { goHome() })
        bottomBar.addView(reloadBtn)
        bottomBar.addView(tabBox)
        bottomBar.addView(navBtn("⋮", "Меню") { showMenu() })

        main.addView(topBar, LinearLayout.LayoutParams(MATCH, WRAP))
        main.addView(progressBar, LinearLayout.LayoutParams(MATCH, dp(3)))
        main.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))
        main.addView(findBar, LinearLayout.LayoutParams(MATCH, WRAP))
        main.addView(bottomBar, LinearLayout.LayoutParams(MATCH, WRAP))

        fullHost = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE }
        root.addView(main, FrameLayout.LayoutParams(MATCH, MATCH))
        root.addView(fullHost, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(root)
    }

    private fun findBtn(glyph: String, desc: String, onClick: () -> Unit) =
        TextView(this).apply {
            text = glyph
            textSize = 16f
            setTextColor(TEXT)
            gravity = Gravity.CENTER
            contentDescription = desc
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(48))
            background = ripple()
            setOnClickListener { onClick() }
        }

    // =====================================================================
    // Вкладки
    // =====================================================================

    private fun newTab(
        priv: Boolean,
        url: String? = null,
        lazy: Boolean = false,
        activate: Boolean = true
    ): Tab {
        val web = WebView(this)
        val t = Tab(nextId++, priv, web)
        configure(t)
        web.visibility = View.GONE
        content.addView(web, FrameLayout.LayoutParams(MATCH, MATCH))
        tabs.add(t)
        if (url != null) {
            t.url = url
            t.title = url
            if (lazy) t.pending = url else web.loadUrl(url)
        }
        if (activate) select(t)
        updateTabCount()
        return t
    }

    private fun select(t: Tab) {
        if (findBar.visibility == View.VISIBLE) closeFind()
        cur?.takeIf { it !== t }?.web?.onPause()
        cur = t
        t.pending?.let {
            t.pending = null
            applyUa(t)
            t.web.loadUrl(it)
        }
        t.web.onResume()
        showCurrent()
    }

    private fun closeTab(t: Tab) {
        val i = tabs.indexOf(t)
        if (i < 0) return
        if (!t.priv && t.url.isNotEmpty()) {
            closed.add(0, t.pending ?: t.url)
            if (closed.size > 10) closed.removeAt(10)
        }
        tabs.removeAt(i)
        content.removeView(t.web)
        try { t.web.stopLoading(); t.web.destroy() } catch (e: Exception) { }
        if (tabs.isEmpty()) {
            cur = null
            newTab(false)
        } else if (cur === t || cur == null) {
            select(tabs[minOf(i, tabs.size - 1)])
        }
        updateTabCount()
    }

    private fun updateTabCount() {
        tabCountView.text = tabs.size.toString()
    }

    private fun isHome(t: Tab) = t.url.isEmpty()

    /** Показывает текущую вкладку: либо главный экран, либо её WebView. */
    private fun showCurrent() {
        val t = cur ?: return
        tabs.forEach { it.web.visibility = if (it === t && !isHome(t)) View.VISIBLE else View.GONE }
        if (isHome(t)) {
            rebuildHome(t)
            home.visibility = View.VISIBLE
        } else {
            home.visibility = View.GONE
        }
        applyChrome(t)
    }

    private fun applyChrome(t: Tab) {
        if (!address.hasFocus()) address.setText(t.url)
        address.setTextColor(if (t.url.startsWith("http://")) WARN else TEXT)
        val bg = if (t.priv) PRIV else SURF
        topBar.setBackgroundColor(bg)
        bottomBar.setBackgroundColor(bg)
        findBar.setBackgroundColor(bg)
        starBtn.text = if (store.isBookmarked(t.url)) "★" else "☆"
        val loading = t.progress in 1..99
        reloadBtn.text = if (loading) "✕" else "⟳"
        progressBar.progress = t.progress
        progressBar.visibility = if (loading) View.VISIBLE else View.INVISIBLE
    }

    private fun goHome() {
        val t = cur ?: return
        t.url = ""
        t.title = ""
        t.progress = 100
        t.web.stopLoading()
        t.web.loadUrl("about:blank")
        showCurrent()
    }

    // =====================================================================
    // Главный экран
    // =====================================================================

    private fun rebuildHome(t: Tab) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(36), dp(20), dp(24))
        }
        col.addView(label("☾  LUNA", 34f, ACC, true).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0.12f
        })
        col.addView(label("Тихий и быстрый браузер", 14f, MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(24))
        })

        if (t.priv) {
            val card = label(
                "Приватная вкладка.\nИстория и закладки автоматически не сохраняются. " +
                    "Это не делает вас анонимным для сайтов, провайдера или сети. " +
                    "Cookies в Android WebView общие с обычными вкладками.",
                13f, TEXT
            ).apply {
                background = rounded(PRIV, 16, 0xFF3A2D66.toInt())
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            col.addView(card, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(20) })
        }

        val marks = store.bookmarks().take(8)
        val sites = if (marks.isNotEmpty()) marks.map { it.title to it.url } else DEFAULT_SITES
        col.addView(label(if (marks.isNotEmpty()) "Закладки" else "Быстрые сайты", 13f, MUTED).apply {
            setPadding(dp(4), 0, 0, dp(10))
        })
        sites.chunked(4).forEach { rowSites ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowSites.forEach { (name, url) -> r.addView(tile(name, url)) }
            repeat(4 - rowSites.size) {
                r.addView(View(this), LinearLayout.LayoutParams(0, dp(1), 1f))
            }
            col.addView(r, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
        }

        if (!t.priv) {
            val recent = store.history().take(5)
            if (recent.isNotEmpty()) {
                col.addView(label("Недавние", 13f, MUTED).apply { setPadding(dp(4), dp(12), 0, dp(6)) })
                recent.forEach { e ->
                    val item = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        background = rounded(SURF, 12)
                        setPadding(dp(14), dp(10), dp(14), dp(10))
                        setOnClickListener { openUrl(e.url) }
                    }
                    item.addView(label(e.title, 14f).apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.END })
                    item.addView(label(e.url, 12f, MUTED).apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.END })
                    col.addView(item, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) })
                }
            }
        }
        home.removeAllViews()
        home.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
    }

    private fun tile(name: String, url: String): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
            isClickable = true
            contentDescription = name
            setOnClickListener { openUrl(url) }
        }
        val icon = label(name.take(1).uppercase(), 20f, ACC, true).apply {
            gravity = Gravity.CENTER
            background = rounded(SURF2, 16)
        }
        box.addView(icon, LinearLayout.LayoutParams(dp(54), dp(54)))
        box.addView(label(name, 11f, MUTED).apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(6), dp(2), 0)
        })
        return box
    }

    // =====================================================================
    // Навигация и адресная строка
    // =====================================================================

    private fun openUrl(url: String) {
        cur?.let { navigate(it, url) }
    }

    private fun navigate(t: Tab, url: String) {
        t.pending = null
        t.url = url
        t.title = url
        t.progress = 1
        applyUa(t)
        t.web.loadUrl(url)
        showCurrent()
    }

    private fun applyUa(t: Tab) {
        t.web.settings.userAgentString = if (t.desktop) DESKTOP_UA else defaultUA
    }

    private fun submitAddress() {
        val t = cur ?: return
        val input = address.text.toString().trim()
        hideKeyboard()
        root.requestFocus()
        if (input.isEmpty()) return
        val target = resolveInput(input)
        if (target == null) {
            toast("Этот тип адреса заблокирован")
            applyChrome(t)
            return
        }
        navigate(t, target)
    }

    /** Превращает ввод в URL или поисковый запрос. Опасные схемы возвращают null. */
    private fun resolveInput(raw: String): String? {
        val s = raw.trim()
        val lower = s.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return if (Uri.parse(s).host.isNullOrEmpty()) null else s
        }
        val m = Regex("^([a-z][a-z0-9+.-]*):").find(lower)
        if (m != null && !Regex("^[^:/\\s]+:\\d+(/.*)?$").matches(s)) {
            val sch = m.groupValues[1]
            return if (sch in setOf("javascript", "data", "file", "content", "intent", "blob", "vbscript", "about")) null
            else store.searchUrl(s)
        }
        if (!s.contains(' ')) {
            val hostPart = s.substringBefore('/').substringBefore('?').substringBefore('#')
            val host = hostPart.substringBefore(':')
            val isIp = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(host)
            val isLocal = host.equals("localhost", ignoreCase = true)
            val looksDomain = host.contains('.') && !host.startsWith(".") && !host.endsWith(".") &&
                Regex("^[\\p{L}\\p{N}.-]+$").matches(host)
            if (isIp || isLocal) return "http://$s"
            if (looksDomain) return "https://$s"
        }
        return store.searchUrl(s)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // =====================================================================
    // Настройка WebView
    // =====================================================================

    private fun configure(t: Tab) {
        val w = t.web
        val s = w.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.setSupportZoom(true)
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.setSupportMultipleWindows(true)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.mediaPlaybackRequiresUserGesture = true
        s.textZoom = store.textZoom
        s.setGeolocationEnabled(true)
        if (Build.VERSION.SDK_INT >= 26) s.safeBrowsingEnabled = true
        if (t.priv) s.cacheMode = WebSettings.LOAD_NO_CACHE
        s.userAgentString = defaultUA
        w.setBackgroundColor(BG)
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, !store.blockThirdParty)

        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                val sch = (u.scheme ?: "").lowercase()
                if (sch == "http" || sch == "https" || sch == "blob") return false
                if (!req.isForMainFrame) return true
                if (u.toString() == "about:blank") return false
                if (sch in EXTERNAL_OK) {
                    if (req.hasGesture()) confirmExternal(u)
                    return true
                }
                toast("Заблокирован адрес со схемой «$sch»")
                return true
            }

            override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                val u = url ?: return
                if (u.startsWith("about:")) return
                t.url = u
                t.progress = 1
                if (t === cur) showCurrent()
            }

            override fun onPageFinished(v: WebView, url: String?) {
                val u = url ?: return
                if (u == "about:blank") { v.clearHistory(); return }
                if (u.startsWith("about:")) return
                t.progress = 100
                val title = v.title ?: u
                t.title = title
                if (!t.priv && isWebUrl(u) && title != ERR_TITLE) store.addHistory(title, u)
                if (t === cur) applyChrome(t)
            }

            override fun onReceivedError(v: WebView, req: WebResourceRequest, err: WebResourceError) {
                val d = err.description.toString()
                if (req.isForMainFrame && !d.contains("ERR_ABORTED")) showError(t, req.url.toString(), d)
            }

            // Ошибки сертификата НЕ обходятся: соединение останавливается.
            override fun onReceivedSslError(v: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                showError(t, error.url ?: t.url, "Ошибка сертификата безопасности. Соединение остановлено.")
            }

            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                toast("Вкладка завершилась с ошибкой и была закрыта")
                content.post { closeTab(t) }
                return true
            }
        }

        w.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView, p: Int) {
                t.progress = p
                if (t === cur) applyChrome(t)
            }

            override fun onReceivedTitle(v: WebView, title: String?) {
                t.title = title ?: ""
            }

            override fun onShowFileChooser(
                v: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams
            ): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = cb
                return try {
                    startActivityForResult(params.createIntent(), REQ_FILE)
                    true
                } catch (e: Exception) {
                    fileCb = null
                    cb.onReceiveValue(null)
                    toast("Нет приложения для выбора файлов")
                    true
                }
            }

            override fun onPermissionRequest(req: PermissionRequest) {
                runOnUiThread {
                    val host = req.origin.host ?: "сайт"
                    val want = req.resources.filter {
                        it == PermissionRequest.RESOURCE_VIDEO_CAPTURE || it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
                    }.toTypedArray()
                    if (want.isEmpty()) { req.deny(); return@runOnUiThread }
                    val need = mutableListOf<String>()
                    val names = mutableListOf<String>()
                    if (want.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) { need.add(Manifest.permission.CAMERA); names.add("камере") }
                    if (want.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) { need.add(Manifest.permission.RECORD_AUDIO); names.add("микрофону") }
                    askSite(host, "доступ к " + names.joinToString(" и "),
                        onYes = { requestPerms(need) { ok -> if (ok) req.grant(want) else req.deny() } },
                        onNo = { req.deny() })
                }
            }

            override fun onGeolocationPermissionsShowPrompt(origin: String, cb: GeolocationPermissions.Callback) {
                val host = Uri.parse(origin).host ?: origin
                askSite(host, "доступ к местоположению",
                    onYes = {
                        requestPerms(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) {
                            val ok = granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION)
                            cb.invoke(origin, ok, false)
                        }
                    },
                    onNo = { cb.invoke(origin, false, false) })
            }

            // Ссылки target=_blank открываются во новой вкладке; окна без действия пользователя блокируются.
            override fun onCreateWindow(v: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (!isUserGesture) return false
                val nt = newTab(t.priv)
                (resultMsg.obj as WebView.WebViewTransport).webView = nt.web
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) {
                tabs.firstOrNull { it.web === window }?.let { content.post { closeTab(it) } }
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) { callback.onCustomViewHidden(); return }
                customView = view
                customCb = callback
                fullHost.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
                fullHost.visibility = View.VISIBLE
                window.decorView.systemUiVisibility =
                    View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }

            override fun onHideCustomView() { hideCustomView() }

            override fun onJsAlert(v: WebView, url: String?, message: String?, r: JsResult): Boolean {
                AlertDialog.Builder(this@MainActivity, DIALOG_THEME)
                    .setTitle(hostOf(url)).setMessage(message)
                    .setPositiveButton("OK") { _, _ -> r.confirm() }
                    .setOnCancelListener { r.cancel() }.show()
                return true
            }

            override fun onJsConfirm(v: WebView, url: String?, message: String?, r: JsResult): Boolean {
                AlertDialog.Builder(this@MainActivity, DIALOG_THEME)
                    .setTitle(hostOf(url)).setMessage(message)
                    .setPositiveButton("OK") { _, _ -> r.confirm() }
                    .setNegativeButton("Отмена") { _, _ -> r.cancel() }
                    .setOnCancelListener { r.cancel() }.show()
                return true
            }

            override fun onJsPrompt(v: WebView, url: String?, message: String?, def: String?, r: JsPromptResult): Boolean {
                val input = EditText(this@MainActivity).apply { setText(def ?: ""); setTextColor(TEXT) }
                AlertDialog.Builder(this@MainActivity, DIALOG_THEME)
                    .setTitle(hostOf(url)).setMessage(message).setView(input)
                    .setPositiveButton("OK") { _, _ -> r.confirm(input.text.toString()) }
                    .setNegativeButton("Отмена") { _, _ -> r.cancel() }
                    .setOnCancelListener { r.cancel() }.show()
                return true
            }
        }

        w.setDownloadListener(DownloadListener { url, ua, cd, mime, _ -> startDownload(url, ua, cd, mime) })

        w.setFindListener { active, total, _ ->
            if (t === cur) findCount.text = if (total == 0) "0" else "${active + 1}/$total"
        }

        w.setOnLongClickListener {
            val r = w.hitTestResult
            val extra = r.extra
            if (extra == null || !isWebUrl(extra)) return@setOnLongClickListener false
            val acts = mutableListOf<Act>()
            when (r.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                    acts.add(Act("Открыть в новой вкладке") { newTab(t.priv, extra) })
                    acts.add(Act("Копировать ссылку") { copyText(extra) })
                    acts.add(Act("Поделиться ссылкой") { shareText(extra) })
                }
                WebView.HitTestResult.IMAGE_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    acts.add(Act("Скачать изображение") { startDownload(extra, w.settings.userAgentString, null, null) })
                    acts.add(Act("Копировать адрес изображения") { copyText(extra) })
                }
                else -> return@setOnLongClickListener false
            }
            showActs(extra.take(80), acts)
            true
        }
    }

    private fun hostOf(url: String?): String = Uri.parse(url ?: "").host ?: "Сообщение сайта"

    private fun showError(t: Tab, url: String, msg: String) {
        val u = TextUtils.htmlEncode(url)
        val m = TextUtils.htmlEncode(msg)
        val html = "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'>" +
            "<title>$ERR_TITLE</title><style>" +
            "body{background:#0E1015;color:#E6E9EF;font-family:sans-serif;padding:32px 24px;text-align:center}" +
            "h1{font-size:20px}p{color:#8B93A3;word-break:break-all}" +
            "a{display:inline-block;margin-top:20px;padding:12px 28px;border-radius:24px;background:#A9C7FF;color:#0E1015;text-decoration:none;font-weight:bold}" +
            "</style></head><body><h1>$ERR_TITLE</h1><p>$u</p><p>$m</p><a href=\"$u\">Повторить</a></body></html>"
        t.web.loadDataWithBaseURL(null, html, "text/html", "utf-8", url)
        t.url = url
        t.progress = 100
        if (t === cur) showCurrent()
    }

    private fun confirmExternal(u: Uri) {
        AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("Открыть во внешнем приложении?")
            .setMessage(u.toString().take(140))
            .setPositiveButton("Открыть") { _, _ ->
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) }
                catch (e: ActivityNotFoundException) { toast("Нет подходящего приложения") }
            }
            .setNegativeButton("Отмена", null).show()
    }

    private fun hideCustomView() {
        val v = customView ?: return
        fullHost.removeView(v)
        fullHost.visibility = View.GONE
        customView = null
        customCb?.onCustomViewHidden()
        customCb = null
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
    }

    // =====================================================================
    // Разрешения сайтов
    // =====================================================================

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun requestPerms(perms: List<String>, cb: (Boolean) -> Unit) {
        val missing = perms.filter { !granted(it) }
        if (missing.isEmpty()) { cb(true); return }
        permCb?.invoke(false)
        permCb = cb
        requestPermissions(missing.toTypedArray(), REQ_PERMS)
    }

    private fun askSite(host: String, what: String, onYes: () -> Unit, onNo: () -> Unit) {
        AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle(host)
            .setMessage("Сайт запрашивает $what.")
            .setPositiveButton("Разрешить") { _, _ -> onYes() }
            .setNegativeButton("Запретить") { _, _ -> onNo() }
            .setOnCancelListener { onNo() }
            .show()
    }

    // =====================================================================
    // Загрузки
    // =====================================================================

    private val dlReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val id = i.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            val dm = c.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.query(DownloadManager.Query().setFilterById(id))?.use { cur ->
                if (cur.moveToFirst()) {
                    val st = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val title = cur.getString(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)) ?: ""
                    toast(if (st == DownloadManager.STATUS_SUCCESSFUL) "Скачано в «Загрузки»: $title" else "Ошибка загрузки: $title")
                }
            }
        }
    }

    private fun startDownload(url: String, ua: String?, cd: String?, mime: String?) {
        val sch = Uri.parse(url).scheme?.lowercase()
        if (sch != "http" && sch != "https") {
            toast("Скачивание по схеме «$sch» не поддерживается")
            return
        }
        val name = URLUtil.guessFileName(url, cd, mime)
        AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("Скачать файл?")
            .setMessage(name)
            .setPositiveButton("Скачать") { _, _ -> doDownload(url, ua, mime, name) }
            .setNegativeButton("Отмена", null).show()
    }

    private fun doDownload(url: String, ua: String?, mime: String?, name: String) {
        val perms = if (Build.VERSION.SDK_INT < 29) listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE) else emptyList()
        requestPerms(perms) { ok ->
            if (!ok) { toast("Нет разрешения на запись в «Загрузки»"); return@requestPerms }
            try {
                val r = DownloadManager.Request(Uri.parse(url))
                if (!mime.isNullOrEmpty()) r.setMimeType(mime)
                if (!ua.isNullOrEmpty()) r.addRequestHeader("User-Agent", ua)
                CookieManager.getInstance().getCookie(url)?.let { r.addRequestHeader("Cookie", it) }
                r.setTitle(name)
                r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(r)
                toast("Загрузка начата: $name")
            } catch (e: Exception) {
                toast("Не удалось начать загрузку")
            }
        }
    }

    private fun openDownloads() {
        try {
            startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            toast("Откройте приложение «Файлы» → «Загрузки»")
        }
    }

    // =====================================================================
    // Меню и диалоги
    // =====================================================================

    private fun showActs(title: String?, acts: List<Act>) {
        val b = AlertDialog.Builder(this, DIALOG_THEME)
        if (title != null) b.setTitle(title)
        b.setItems(acts.map { it.label }.toTypedArray()) { _, i -> acts[i].run() }.show()
    }

    private fun showMenu() {
        val t = cur ?: return
        val marked = store.isBookmarked(t.url)
        showActs(null, listOf(
            Act("Новая вкладка") { newTab(false) },
            Act("Новая приватная вкладка") { newTab(true) },
            Act("Закладки") { showBookmarks() },
            Act("История") { showHistory() },
            Act("Загрузки") { openDownloads() },
            Act("Недавно закрытые") { showClosed() },
            Act(if (marked) "Убрать из закладок" else "Добавить в закладки") { toggleBookmark() },
            Act("Поиск на странице") { openFind() },
            Act(if (t.desktop) "Мобильная версия сайта" else "Версия для ПК") { toggleDesktop() },
            Act("Поделиться") { cur?.takeIf { it.url.isNotEmpty() }?.let { shareText(it.url) } },
            Act("Настройки") { showSettings() },
            Act("О программе") { showAbout() }
        ))
    }

    private fun listDialog(title: String, rows: () -> List<Row>, buttons: List<Act> = emptyList()) {
        val items = rows()
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val builder = AlertDialog.Builder(this, DIALOG_THEME).setTitle(title)
        lateinit var dialog: AlertDialog
        if (items.isEmpty()) {
            list.addView(label("Пока пусто", 15f, MUTED).apply { setPadding(dp(16), dp(16), dp(16), dp(16)) })
        }
        items.forEach { r ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ripple()
            }
            val txt = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(8), dp(8), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, WRAP, 1f)
            }
            txt.addView(label(r.title.ifBlank { r.sub }, 15f).apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.END })
            if (r.sub.isNotEmpty() && r.title.isNotBlank()) {
                txt.addView(label(r.sub, 12f, MUTED).apply { setSingleLine(true); ellipsize = TextUtils.TruncateAt.END })
            }
            row.addView(txt)
            row.setOnClickListener { dialog.dismiss(); r.open() }
            r.delete?.let { del ->
                row.addView(TextView(this).apply {
                    text = "✕"
                    textSize = 16f
                    setTextColor(MUTED)
                    gravity = Gravity.CENTER
                    contentDescription = "Удалить"
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                    setOnClickListener { dialog.dismiss(); del(); listDialog(title, rows, buttons) }
                })
            }
            list.addView(row)
        }
        builder.setView(ScrollView(this).apply { addView(list) })
        buttons.forEachIndexed { i, a ->
            when (i) {
                0 -> builder.setPositiveButton(a.label) { _, _ -> a.run() }
                1 -> builder.setNeutralButton(a.label) { _, _ -> a.run() }
                else -> builder.setNegativeButton(a.label) { _, _ -> a.run() }
            }
        }
        dialog = builder.create()
        dialog.show()
    }

    private fun confirm(msg: String, ok: () -> Unit) {
        AlertDialog.Builder(this, DIALOG_THEME).setMessage(msg)
            .setPositiveButton("Да") { _, _ -> ok() }
            .setNegativeButton("Отмена", null).show()
    }

    private fun showTabs() {
        listDialog(
            "Вкладки (${tabs.size})",
            {
                tabs.map { t ->
                    val name = t.title.ifBlank { if (t.url.isEmpty()) "Новая вкладка" else t.url }
                    Row(
                        (if (t.priv) "◐ " else if (t === cur) "● " else "") + name,
                        t.url,
                        { select(t) },
                        { closeTab(t) }
                    )
                }
            },
            listOf(
                Act("Новая") { newTab(false) },
                Act("Приватная") { newTab(true) },
                Act("Закрыть все") { confirm("Закрыть все вкладки?") { closeAllTabs() } }
            )
        )
    }

    private fun closeAllTabs() {
        tabs.toList().forEach { t ->
            if (!t.priv && t.url.isNotEmpty()) { closed.add(0, t.pending ?: t.url) }
            content.removeView(t.web)
            try { t.web.stopLoading(); t.web.destroy() } catch (e: Exception) { }
        }
        while (closed.size > 10) closed.removeAt(closed.size - 1)
        tabs.clear()
        cur = null
        newTab(false)
    }

    private fun showBookmarks() {
        listDialog(
            "Закладки",
            { store.bookmarks().map { b -> Row(b.title, b.url, { openUrl(b.url) }, { store.removeBookmark(b.url) }) } },
            listOf(Act("Закрыть") {})
        )
    }

    private fun showHistory() {
        val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
        listDialog(
            "История",
            {
                store.history().map { e ->
                    Row(e.title, fmt.format(Date(e.ts)) + "  " + e.url, { openUrl(e.url) }, { store.removeHistory(e) })
                }
            },
            listOf(Act("Закрыть") {}, Act("Очистить всё") {
                confirm("Удалить всю историю?") { store.clearHistory(); toast("История очищена") }
            })
        )
    }

    private fun showClosed() {
        listDialog(
            "Недавно закрытые",
            { closed.map { u -> Row(u, "", { newTab(false, u) }, null) } },
            listOf(Act("Закрыть") {})
        )
    }

    private fun toggleBookmark() {
        val t = cur ?: return
        if (!isWebUrl(t.url)) { toast("Откройте страницу, чтобы добавить её в закладки"); return }
        if (store.isBookmarked(t.url)) {
            store.removeBookmark(t.url)
            toast("Удалено из закладок")
        } else {
            store.addBookmark(t.title.ifBlank { t.url }, t.url)
            toast("Добавлено в закладки")
        }
        applyChrome(t)
    }

    private fun toggleDesktop() {
        val t = cur ?: return
        t.desktop = !t.desktop
        applyUa(t)
        if (t.url.isNotEmpty()) t.web.reload()
        toast(if (t.desktop) "Версия для ПК" else "Мобильная версия")
    }

    private fun openFind() {
        val t = cur ?: return
        if (t.url.isEmpty()) { toast("Сначала откройте страницу"); return }
        findBar.visibility = View.VISIBLE
        findInput.setText("")
        findInput.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(findInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun closeFind() {
        cur?.web?.clearMatches()
        findBar.visibility = View.GONE
        findCount.text = ""
        hideKeyboard()
        root.requestFocus()
    }

    private fun copyText(s: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("url", s))
        toast("Скопировано")
    }

    private fun shareText(s: String) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, s)
        }
        startActivity(Intent.createChooser(i, "Поделиться"))
    }

    // =====================================================================
    // Настройки
    // =====================================================================

    private fun showSettings() {
        showActs("Настройки", listOf(
            Act("Поисковая система: ${store.engineName()}") { pickEngine() },
            Act("Сторонние cookies: ${if (store.blockThirdParty) "блокируются" else "разрешены"}") {
                store.blockThirdParty = !store.blockThirdParty
                tabs.forEach { CookieManager.getInstance().setAcceptThirdPartyCookies(it.web, !store.blockThirdParty) }
                showSettings()
            },
            Act("Размер текста на сайтах: ${store.textZoom}%") { pickZoom() },
            Act("Очистить историю") {
                confirm("Удалить всю историю?") { store.clearHistory(); toast("История очищена") }
            },
            Act("Очистить cookies и кэш") {
                confirm("Удалить cookies, данные сайтов и кэш? Вы выйдете из аккаунтов на сайтах.") {
                    CookieManager.getInstance().removeAllCookies(null)
                    WebStorage.getInstance().deleteAllData()
                    tabs.forEach { it.web.clearCache(true) }
                    toast("Очищено")
                }
            },
            Act("Сбросить настройки") {
                confirm("Сбросить настройки поиска, cookies и размера текста? Закладки останутся.") {
                    store.resetSettings()
                    tabs.forEach {
                        it.web.settings.textZoom = store.textZoom
                        CookieManager.getInstance().setAcceptThirdPartyCookies(it.web, true)
                    }
                    toast("Настройки сброшены")
                }
            }
        ))
    }

    private fun pickEngine() {
        val names = store.engines.map { it.first } + "Свой шаблон…"
        val checked = if (store.engineIndex == -1) names.lastIndex else store.engineIndex.coerceIn(0, store.engines.lastIndex)
        AlertDialog.Builder(this, DIALOG_THEME).setTitle("Поисковая система")
            .setSingleChoiceItems(names.toTypedArray(), checked) { d, i ->
                d.dismiss()
                if (i < store.engines.size) store.engineIndex = i else customEngineDialog()
            }.show()
    }

    private fun customEngineDialog() {
        val input = EditText(this).apply {
            hint = "https://example.com/search?q=%s"
            setHintTextColor(MUTED)
            setTextColor(TEXT)
            setText(store.customEngine)
            setSingleLine(true)
        }
        AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("Свой шаблон поиска")
            .setMessage("Адрес должен начинаться с https:// и содержать %s на месте запроса.")
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                val v = input.text.toString().trim()
                if (v.startsWith("https://") && v.contains("%s") && !Uri.parse(v).host.isNullOrEmpty()) {
                    store.customEngine = v
                    store.engineIndex = -1
                } else toast("Неверный шаблон")
            }
            .setNegativeButton("Отмена", null).show()
    }

    private fun pickZoom() {
        val values = intArrayOf(85, 100, 115, 130, 150)
        AlertDialog.Builder(this, DIALOG_THEME).setTitle("Размер текста на сайтах")
            .setItems(values.map { "$it%" }.toTypedArray()) { _, i ->
                store.textZoom = values[i]
                tabs.forEach { it.web.settings.textZoom = values[i] }
            }.show()
    }

    private fun showAbout() {
        val engine = if (Build.VERSION.SDK_INT >= 26) {
            WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } ?: "неизвестно"
        } else "системный WebView"
        AlertDialog.Builder(this, DIALOG_THEME)
            .setTitle("LUNA Browser 1.0.0")
            .setMessage(
                "Движок: Android System WebView (Chromium)\n$engine\n\n" +
                    "Приватные вкладки не сохраняют историю, но не делают вас анонимным: " +
                    "cookies в WebView общие для всех вкладок.\n\n" +
                    "Пароли браузер не хранит. Встроенных VPN, блокировщика рекламы и антивируса нет; " +
                    "проверку опасных сайтов выполняет Google Safe Browsing в системном WebView."
            )
            .setPositiveButton("OK", null).show()
    }
}
