package bd.desertfox.lightchat

import android.app.Activity
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import org.json.JSONArray
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toolbar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : Activity() {

    private lateinit var content: LinearLayout
    private lateinit var chatList: RecyclerView
    // v1.2.10 item 2: in-chat search state.
    private var searchBar: LinearLayout? = null
    private var searchEt: EditText? = null
    private var searchLabel: TextView? = null
    private val searchHits = ArrayList<Int>()
    private var searchIdx = -1
    private lateinit var emptyState: LinearLayout
    private lateinit var input: EditText
    private lateinit var sendBtn: TextView
    private lateinit var searchBtn: GlobeIcon
    // Batch C: manual web search — on for one message only, default off.
    // The user turns it on when they want that message searched; it resets
    // after sending, so ordinary messages never search.
    private var searchEnabled = false
    /** v1.2.1: web results for the message being streamed, kept so the
     *  finished reply can carry a numbered, tappable Sources footer. */
    private var pendingSources: List<WebResult> = emptyList()
    private lateinit var modelBtn: TextView
    /** Shown in the model selector after a reply served by a switched-away
     *  model, until the user picks again or the next reply needs no switch. */
    private var activeModelNote: String? = null
    private lateinit var scrim: View
    private lateinit var sidebarPanel: LinearLayout
    private lateinit var chatsList: ListView
    // v0.5.1: nullable — the chatList scroll listener is registered before
    // this view is created in buildUi(), so the listener must never assume
    // it is initialised (UninitializedPropertyAccessException on launch).
    private var scrollDownBtn: TextView? = null

    private var conv: Conversation? = null
    private var chatAdapter: ChatAdapter? = null
    private var flag: StopFlag? = null
    // Wishlist item 35: a stream that died while the app was away retries
    // ONCE when the user comes back — Android freezes background processes
    // and kills the socket (v1.3.1 TRACE: "Software caused connection abort").
    private var paused = false
    private var autoRetryPending = false
    // v0.6.0 (Batch B): sidebar search query; "" = show date-grouped list.
    private var sidebarQuery = ""
    // v0.6.0: collapsed folder ids (in-memory); folder for the next new chat.
    private val collapsedFolders = HashSet<String>()
    private var pendingFolderId = ""

    private val uiHandler = Handler(Looper.getMainLooper())
    private var lastPaint = 0L
    private var pendingPaint = false

    fun isStreaming(): Boolean = flag != null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // v0.5.1: crash handler FIRST, before anything that can throw —
        // in v0.5.0 it was only installed at the end of Store.load(), so a
        // crash during load left no crash.log and no trace at all.
        TraceLog.init(this)
        TraceLog.installCrashHandler()
        TraceLog.log("app", "start v" + BuildInfo.VERSION_NAME)
        // Batch C: keep the search toggle's state across a recreate.
        searchEnabled = savedInstanceState?.getBoolean("searchOn") ?: false
        // v0.6.1: the system may destroy this Activity while the camera app
        // is in front; restore the pending photo file so OK in the camera
        // still attaches it (before this, camFile was a plain field and was
        // lost, so the OK result silently attached nothing).
        savedInstanceState?.getString("camFile")?.let { p ->
            val f = java.io.File(p)
            if (f.parentFile == Attachments.dir(this)) {
                camFile = f
                camId = savedInstanceState.getString("camId")
                TraceLog.log("attach", "camera file restored after recreate: " + f.name)
            }
        }
        try {
            TraceLog.log("app", "Store.load start")
            Store.load(this)
            Router.resetDay()   // P1-3: daily counters roll even before any chat is sent
        Ui.applyTheme(Store.settings.theme, this)   // v1.2.6 item 21: open in the saved palette
        Ui.markBuilt(this)
            TraceLog.log("app", "Store.load done providers=" + Store.providers.size +
                " chats=" + Store.chats.size)
        } catch (e: Exception) {
            // A half-loaded Store is better than no app: continue with
            // whatever was loaded; the trace says what failed.
            TraceLog.log("app", "Store.load FAILED: " + e.javaClass.simpleName +
                ": " + (e.message ?: ""))
        }
        // Wishlist item 6: watch connectivity so an offline-send auto-flushes
        // the moment the network returns (the app only holds one callback
        // while it is open, no polling, no battery cost).
        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            // registerDefaultNetworkCallback needs API 24; older devices
            // fall back to send-time + resume-time checks only.
            if (cm != null && android.os.Build.VERSION.SDK_INT >= 24) {
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: Network) { postFlush() }
                    override fun onLost(n: Network) { postFlush() }
                }
                cm.registerDefaultNetworkCallback(cb)
                netWatch = cb
            }
        } catch (e: Exception) {
            TraceLog.log("net", "watcher failed: " + e.javaClass.simpleName)
        }
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "?" }
        Store.log("app start v" + ver)
        try {
            TraceLog.log("app", "buildUi start")
            buildUi()
            TraceLog.log("app", "buildUi done")
        } catch (e: Exception) {
            TraceLog.log("app", "buildUi FAILED: " + e.javaClass.simpleName +
                ": " + (e.message ?: ""))
            throw e
        }
        try {
            conv = Store.chats.firstOrNull()
            renderChat()
            refreshSidebar()
            TraceLog.log("app", "first render done chats=" + Store.chats.size)
            onFirstReady(savedInstanceState)
    } catch (e: Exception) {
            TraceLog.log("app", "first render FAILED: " + e.javaClass.simpleName +
                ": " + (e.message ?: ""))
            throw e
            onFirstReady(savedInstanceState)
    }
        onFirstReady(savedInstanceState)
    }

    /** v1.0.0: startup extras from the Models tab, the monthly catalog
     *  auto-sync and the LAN server auto-start. */
    private fun onFirstReady(savedInstanceState: Bundle?) {
        Ui.statusBar(this)
        // v1.2.1: restore the sticky web-search toggle from settings.
        if (savedInstanceState == null && Store.settings.searchOn) {
            searchEnabled = true
            refreshSearchBtn()
        }
        CatalogSync.maybeAuto(this)
        if (Store.settings.serverAutoStart && !LanServer.isRunning()) {
            LanServer.port = Store.settings.serverPort
            LanServer.start()
        }
        if (savedInstanceState != null) {
            if (intent?.getBooleanExtra("new_chat", false) == true) newChat()
            if (intent?.getBooleanExtra("new_folder", false) == true) newFolder()
            return
        }
        if (intent?.getBooleanExtra("new_chat", false) == true) newChat()
        if (intent?.getBooleanExtra("new_folder", false) == true) newFolder()
        // v1.2.1: shared with onNewIntent — this is what made the Models
        // screen's tap-to-chat dead when MainActivity was already alive.
        handleModelsHandoff()
    }

    /** v1.2.1: the Models screen hands a provider+model over; runs on both a
     *  fresh create and onNewIntent when the activity is reused. */
    private fun handleModelsHandoff() {
        val pi = intent?.getStringExtra("bc_provider") ?: return
        val mi = intent?.getStringExtra("bc_model") ?: return
        if (pi.isBlank() || mi.isBlank()) return
        try {
            val c = Store.newConversation("")
            c.providerId = pi
            c.modelId = mi
            Store.chats.add(0, c)
            Store.save()
            conv = c
            renderChat()
            refreshSidebar()
        } catch (e: Exception) {
            TraceLog.log("app", "models handoff failed: " + (e.message ?: ""))
        }
    }

    // v1.1.0: the FreeLLMAPI-style menu's "New Chat" row lands here.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("new_chat", false)) newChat()
        // v1.2.0: the sidebar's New Folder icon lands here too.
        if (intent.getBooleanExtra("new_folder", false)) newFolder()
        // v1.2.1: the Models screen's provider+model handoff lands here too.
        handleModelsHandoff()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // v0.6.1: keep the pending camera file across a destroy/recreate
        // while the camera app is open (see onCreate restore).
        camFile?.let { outState.putString("camFile", it.absolutePath) }
        camId?.let { outState.putString("camId", it) }
        // Batch C: search toggle state survives a recreate.
        outState.putBoolean("searchOn", searchEnabled)
    }

    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(Ui.BG)
        setContentView(root)
        EdgeToEdge.fit(root)

        content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setBackgroundColor(Ui.BG)
        root.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Top bar
        val bar = Toolbar(this)
        bar.setBackgroundColor(Ui.SURFACE)
        bar.title = ""
        val barLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56))
        content.addView(bar, barLp)
        // v1.2.0: a hairline under the top bar separates it from the chat.
        val barHair = android.view.View(this)
        barHair.setBackgroundColor(Ui.BORDER)
        content.addView(barHair, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 1)))

        // v1.2.8 item 26: drawn hamburger — the "☰" font glyph rendered with
        // uneven line lengths and read as misplaced; three equal rounded bars now.
        val burgerBtn = BurgerIcon(this)
        burgerBtn.contentDescription = "Sidebar"
        burgerBtn.setOnClickListener { openSidebar() }
        bar.addView(burgerBtn, Toolbar.LayoutParams(
            Ui.dp(this, 44), ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.START or Gravity.CENTER_VERTICAL))


        modelBtn = Ui.tv(this, "", 15f, Ui.TEXT)
        modelBtn.gravity = Gravity.CENTER
        modelBtn.maxLines = 1
        modelBtn.ellipsize = TextUtils.TruncateAt.MIDDLE
        // v1.2.0: the model selector reads as a pill, not bare text.
        modelBtn.background = Ui.round(Ui.SURFACE, 14f)
        modelBtn.setPadding(Ui.dp(this, 12), Ui.dp(this, 5), Ui.dp(this, 12), Ui.dp(this, 5))
        modelBtn.setOnClickListener { openModelPicker() }
        bar.addView(modelBtn, Toolbar.LayoutParams(
            Ui.dp(this, 210), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))

        // v1.2.10 item 2: in-chat search toggle, top-right of the bar.
        val chatSearchBtn = Ui.tv(this, "🔍", 17f, Ui.TEXT)
        chatSearchBtn.gravity = Gravity.CENTER
        chatSearchBtn.contentDescription = "Search in chat"
        chatSearchBtn.setOnClickListener { toggleChatSearch() }
        bar.addView(chatSearchBtn, Toolbar.LayoutParams(
            Ui.dp(this, 44), ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.END or Gravity.CENTER_VERTICAL))

        // v1.2.10 item 2: the inline search row — sits above the message
        // list, jumps through matches with ‹ ›.
        val sb = LinearLayout(this)
        sb.orientation = LinearLayout.HORIZONTAL
        sb.gravity = Gravity.CENTER_VERTICAL
        sb.setBackgroundColor(Ui.SURFACE)
        sb.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4))
        val et = EditText(this)
        et.hint = "Search in chat"
        et.setHintTextColor(Ui.DIM)
        et.setTextColor(Ui.TEXT)
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        et.background = Ui.round(Ui.INPUT_BG, 10f)
        et.isSingleLine = true
        et.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6))
        sb.addView(et, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val lab = Ui.tv(this, "", 12f, Ui.DIM)
        lab.setPadding(Ui.dp(this, 8), 0, 0, 0)
        sb.addView(lab)
        fun sIcon(g: String, onClick: () -> Unit) {
            val t = Ui.tv(this, g, 16f, Ui.TEXT)
            t.gravity = Gravity.CENTER
            t.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0)
            t.setOnClickListener { onClick() }
            sb.addView(t)
        }
        sIcon("‹") { jumpMatch(-1) }
        sIcon("›") { jumpMatch(1) }
        sIcon("✕") { toggleChatSearch() }
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { runChatSearch() }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        searchBar = sb
        searchEt = et
        searchLabel = lab
        sb.visibility = View.GONE
        content.addView(sb, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Chat list
        chatList = RecyclerView(this)
        chatList.setPadding(Ui.dp(this, 16), Ui.dp(this, 6), Ui.dp(this, 16), Ui.dp(this, 6))
        chatList.clipToPadding = false
        chatList.setBackgroundColor(Ui.BG)
        chatList.visibility = View.GONE
        // Item 9 (fork): RecyclerView with LinearLayoutManager. Animations are
        // off so a notify on every stream tick never spawns add/move animations.
        chatList.layoutManager = LinearLayoutManager(this)
        chatList.itemAnimator = null
        // P1-2: track whether the user scrolled away from the bottom, so the
        // floating ↓ button can appear instead of a forced scroll.
        chatList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                // v0.5.1: scrollDownBtn is created later in buildUi() — the
                // listener must tolerate it not existing yet.
                val btn = scrollDownBtn ?: return
                if (!isStreaming()) { btn.visibility = View.GONE; return }
                val lm = chatList.layoutManager as? LinearLayoutManager
                val last = lm?.findLastVisibleItemPosition() ?: -1
                btn.visibility = if (chatAtBottom(last, chatAdapter?.count ?: 0)) View.GONE else View.VISIBLE
            }
        })
        val listLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        content.addView(chatList, listLp)

        // Empty state
        emptyState = LinearLayout(this)
        emptyState.orientation = LinearLayout.VERTICAL
        emptyState.gravity = Gravity.CENTER
        emptyState.setBackgroundColor(Ui.BG)
        emptyState.setPadding(Ui.dp(this, 24), 0, Ui.dp(this, 24), 0)
        val greet = Ui.tv(this, "What's on your mind?", 20f, Ui.TEXT)
        greet.typeface = android.graphics.Typeface.DEFAULT_BOLD
        greet.gravity = android.view.Gravity.CENTER
        emptyState.addView(greet)
        // v1.2.2: the preset chips are gone — just the centered heading.
        content.addView(emptyState, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Input bar
        val bar2 = LinearLayout(this)
        bar2.orientation = LinearLayout.HORIZONTAL
        // v1.2.8 item 29: center the row — BOTTOM pinned the buttons to the
        // bottom edge once the input went multiline and the row read broken.
        bar2.gravity = Gravity.CENTER_VERTICAL
        bar2.setBackgroundColor(Ui.BG)
        bar2.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 8))

        chipsScroll = android.widget.HorizontalScrollView(this)
        chipsScroll.isHorizontalScrollBarEnabled = false
        chipsRow = LinearLayout(this)
        chipsRow.orientation = LinearLayout.HORIZONTAL
        chipsScroll.addView(chipsRow)
        chipsScroll.visibility = View.GONE
        content.addView(chipsScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        content.addView(bar2, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // v1.0.0: FreeLLMAPI-style bottom tab bar — Chat / Models / Server / Keys / Settings.
        content.addView(Ui.tabBar(this, "chat"))

        input = EditText(this)
        input.hint = "Message LightChat…"
        input.setHintTextColor(Ui.DIM)
        input.setTextColor(Ui.TEXT)
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        input.background = Ui.round(Ui.INPUT_BG, 22f)
        input.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12))
        input.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.maxLines = 5
        // v0.6.0: Enter sends (soft keyboard shows a Send key; hardware
        // Enter sends too, Shift+Enter still makes a newline).
        input.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                onSend(); true
            } else false
        }
        input.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
                event.action == android.view.KeyEvent.ACTION_DOWN && !event.isShiftPressed) {
                onSend(); true
            } else false
        }
        input.gravity = Gravity.CENTER_VERTICAL
        val plus = TextView(this)
        plus.text = "＋"
        plus.textSize = 20f
        plus.setTextColor(Ui.TEXT)
        plus.gravity = Gravity.CENTER
        plus.background = Ui.round(Ui.INPUT_BG, 22f)
        plus.setOnClickListener {
            val items = arrayOf("Photo from gallery", "Take photo", "Attach file")
            Dialogs.beautify(android.app.AlertDialog.Builder(this).setTitle("Add attachment")
                .setItems(items) { _, which ->
                    when (which) {
                        0 -> {
                            val i = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT)
                            i.type = "image/*"
                            i.putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
                            i.addCategory(android.content.Intent.CATEGORY_OPENABLE)
                            startActivityForResult(
                                android.content.Intent.createChooser(i, "Images"), REQ_IMAGES)
                        }
                        1 -> {
                            val pair = Attachments.newCameraFile(this)
                            camFile = pair.second
                            camId = pair.first
                            val uri = android.net.Uri.parse(
                                "content://bd.desertfox.lightchat.files/attachments/" + camFile!!.name)
                            val i = android.content.Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
                            i.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
                            i.clipData = android.content.ClipData.newRawUri("photo", uri)
                            // v0.6.1: the camera app WRITES to EXTRA_OUTPUT, so
                            // it needs the write grant too — read-only alone
                            // left the capture unable to save the photo.
                            i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                                or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                            TraceLog.log("attach", "camera start file=" + camFile!!.name)
                            try { startActivityForResult(i, REQ_CAMERA) }
                            catch (e: Exception) { Ui.toast(this, "No camera app found") }
                        }
                        2 -> {
                            val i = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                            i.addCategory(android.content.Intent.CATEGORY_OPENABLE)
                            i.type = "*/*"
                            startActivityForResult(i, REQ_FILE)
                        }
                    }
                }.setNegativeButton("Cancel", null).show())
        }
        val plp = LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 48))
        plp.gravity = Gravity.CENTER_VERTICAL
        plp.marginEnd = Ui.dp(this, 6)
        bar2.addView(plus, plp)

        // v1.2.1: manual web-search toggle — sticky now: it stays on across
        // messages and restarts until you tap it off. White when on (like
        // the send button), dim when off.
        // Item 12: prompt templates — a tap inserts one into the input box
        // at the cursor; it never auto-sends. The list is editable.
        val tplBtn = Ui.tv(this, "\u2630", 16f, Ui.TEXT)
        tplBtn.gravity = Gravity.CENTER
        tplBtn.background = Ui.round(Ui.SURFACE, 26f)
        tplBtn.setOnClickListener { templatesDialog() }
        val tlp = LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 48))
        tlp.gravity = Gravity.CENTER_VERTICAL
        tlp.marginEnd = Ui.dp(this, 6)
        bar2.addView(tplBtn, tlp)

        // v1.2.3: a drawn globe — the 🌐 emoji rendered violet on this device.
        searchBtn = GlobeIcon(this)
        searchBtn.contentDescription = "Web search"
        searchBtn.setOnClickListener {
            searchEnabled = !searchEnabled
            refreshSearchBtn()
            Store.settings.searchOn = searchEnabled
            Store.save()
            if (searchEnabled) Ui.toast(this, "Web search on — stays on until you turn it off")
        }
        val wlp = LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 48))
        wlp.gravity = Gravity.CENTER_VERTICAL
        wlp.marginEnd = Ui.dp(this, 6)
        bar2.addView(searchBtn, wlp)
        refreshSearchBtn()

        bar2.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        sendBtn = TextView(this)
        sendBtn.text = "➤"
        sendBtn.textSize = 18f
        // v0.6.0: white send button (ChatGPT-like) with a dark arrow.
        sendBtn.setTextColor(0xFF212121.toInt())
        sendBtn.gravity = Gravity.CENTER
        sendBtn.background = Ui.round(0xFFFFFFFF.toInt(), 26f)
        sendBtn.setOnClickListener { if (isStreaming()) stopStream() else onSend() }
        val slp = LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 48))
        slp.gravity = Gravity.CENTER_VERTICAL
        slp.marginStart = Ui.dp(this, 8)
        bar2.addView(sendBtn, slp)

        // Floating scroll-to-bottom button (P1-2): shown only when the user
        // has scrolled up while a reply is streaming.
        val sdb = TextView(this)
        sdb.text = "↓"
        sdb.textSize = 18f
        sdb.setTextColor(Ui.TEXT)
        sdb.gravity = Gravity.CENTER
        sdb.background = Ui.round(Ui.SURFACE, 20f)
        sdb.visibility = View.GONE
        sdb.setOnClickListener { scrollToBottom() }
        scrollDownBtn = sdb
        val sdbLp = FrameLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40))
        sdbLp.gravity = Gravity.BOTTOM or Gravity.END
        sdbLp.marginEnd = Ui.dp(this, 16)
        sdbLp.bottomMargin = Ui.dp(this, 96)
        root.addView(sdb, sdbLp)

        // Sidebar
        scrim = View(this)
        scrim.setBackgroundColor(0xB3000000.toInt())
        scrim.visibility = View.GONE
        scrim.setOnClickListener { closeSidebar() }
        root.addView(scrim, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val panelWidth = (resources.displayMetrics.widthPixels * 0.78f).toInt()
        sidebarPanel = LinearLayout(this)
        sidebarPanel.orientation = LinearLayout.VERTICAL
        sidebarPanel.setBackgroundColor(Ui.SIDEBAR)
        root.addView(sidebarPanel, FrameLayout.LayoutParams(
            panelWidth, ViewGroup.LayoutParams.MATCH_PARENT))

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 8))
        val title = Ui.tv(this, "LightChat", 18f, Ui.TEXT)
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        sidebarPanel.addView(header, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // v1.2.1: New chat / New folder are the two icons that used to sit
        // on the bottom bar — moved here as an icon row (their text buttons
        // are gone), and the bottom bar keeps only screens.
        val quickRow = LinearLayout(this)
        quickRow.orientation = LinearLayout.HORIZONTAL
        fun quickIcon(glyph: String, label: String, onClick: () -> Unit) {
            val col = LinearLayout(this)
            col.orientation = LinearLayout.VERTICAL
            col.gravity = Gravity.CENTER
            col.background = Ui.round(Ui.SURFACE, 10f)
            col.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8))
            val g = Ui.tv(this, glyph, 20f, Ui.TEXT)
            g.gravity = Gravity.CENTER
            col.addView(g)
            val l = Ui.tv(this, label, 11f, Ui.DIM)
            l.gravity = Gravity.CENTER
            col.addView(l)
            col.setOnClickListener { onClick() }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (quickRow.childCount == 1) lp.marginStart = Ui.dp(this, 6)
            quickRow.addView(col, lp)
        }
        quickIcon("✚", "New chat") { newChat() }
        quickIcon("📁", "New folder") { newFolder() }
        val qlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        qlp.setMargins(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4))
        sidebarPanel.addView(quickRow, qlp)

        // v0.6.0: sidebar search — filters chats by title as you type.
        val searchEt = EditText(this)
        searchEt.hint = "Search chats…"
        searchEt.setHintTextColor(Ui.DIM)
        searchEt.setTextColor(Ui.TEXT)
        searchEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        searchEt.background = Ui.round(Ui.INPUT_BG, 10f)
        searchEt.isSingleLine = true
        searchEt.setPadding(Ui.dp(this, 14), Ui.dp(this, 9), Ui.dp(this, 14), Ui.dp(this, 9))
        searchEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                sidebarQuery = s?.toString() ?: ""
                refreshSidebar()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        val searchLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        searchLp.setMargins(Ui.dp(this, 12), 0, Ui.dp(this, 12), Ui.dp(this, 8))
        sidebarPanel.addView(searchEt, searchLp)

        chatsList = ListView(this)
        chatsList.divider = null
        chatsList.adapter = ChatsAdapter(this)
        sidebarPanel.addView(chatsList, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val routeBtn = sideButton("Routing")
        routeBtn.setOnClickListener {
            closeSidebar()
            startActivity(android.content.Intent(this, RoutingActivity::class.java))
        }
        sidebarPanel.addView(routeBtn, bottomButtonLp())
        val anBtn = sideButton("Analytics")
        anBtn.setOnClickListener {
            closeSidebar()
            startActivity(android.content.Intent(this, AnalyticsActivity::class.java))
        }
        sidebarPanel.addView(anBtn, bottomButtonLp())
        val provBtn = sideButton("Providers")
        provBtn.setOnClickListener {
            closeSidebar()
            startActivity(android.content.Intent(this, ProvidersActivity::class.java))
        }
        sidebarPanel.addView(provBtn, bottomButtonLp())
        // v1.2.1: the model catalog moved here from the bottom bar.
        val modelsBtn = sideButton("Models")
        modelsBtn.setOnClickListener {
            closeSidebar()
            startActivity(android.content.Intent(this, ModelsActivity::class.java))
        }
        sidebarPanel.addView(modelsBtn, bottomButtonLp())
        // Wishlist item 10: the persistent-memory screen.
        val memBtn = sideButton("Memory")
        memBtn.setOnClickListener {
            closeSidebar()
            startActivity(android.content.Intent(this, MemoryActivity::class.java))
        }
        sidebarPanel.addView(memBtn, bottomButtonLp())
        val logRow = LinearLayout(this)
        logRow.orientation = LinearLayout.HORIZONTAL
        logRow.gravity = Gravity.CENTER_VERTICAL
        val logBtn = sideButton("Logs")
        logBtn.setOnClickListener {
            closeSidebar()
            startActivity(android.content.Intent(this, LogsActivity::class.java))
        }
        logRow.addView(logBtn, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // v1.2.2: the settings gear sits beside Logs, bottom right of the sidebar.
        val gear = Ui.tv(this, "⚙", 22f, Ui.TEXT)
        gear.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 20), Ui.dp(this, 10))
        gear.setOnClickListener {
            closeSidebar()
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }
        logRow.addView(gear)
        sidebarPanel.addView(logRow, bottomButtonLp())

        sidebarPanel.translationX = -panelWidth.toFloat()
    }

    private fun sideButton(label: String): Button {
        val b = Button(this)
        b.text = label
        b.textSize = 15f
        b.setTextColor(Ui.TEXT)
        b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        b.background = null
        b.isAllCaps = false
        b.setPadding(Ui.dp(this, 20), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12))
        return b
    }

    private fun bottomButtonLp(): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, 0, 0, 0)
        return lp
    }

    // ---- chat rendering ----

    fun renderChat() {
        val c = conv
        if (c == null || c.messages.isEmpty()) {
            emptyState.visibility = View.VISIBLE
            chatList.visibility = View.GONE
        } else {
            emptyState.visibility = View.GONE
            chatList.visibility = View.VISIBLE
            chatAdapter = ChatAdapter(this, c)
            chatList.adapter = chatAdapter
        }
        updateToolbar()
    }

    val pendingAtts = ArrayList<Att>()
    private var camFile: java.io.File? = null
    private var camId: String? = null
    private val REQ_IMAGES = 101
    private val REQ_CAMERA = 102
    private val REQ_FILE = 103
    private lateinit var chipsRow: LinearLayout
    private lateinit var chipsScroll: android.widget.HorizontalScrollView

    private fun updateToolbar() {
        activeModelNote?.let { modelBtn.text = it; return }
        val c = conv
        val p = if (c != null) Store.effectiveProvider(c) else Store.defaultProvider()
        val model = if (c != null && c.modelId.isNotBlank()) c.modelId
        else if (Store.settings.defaultModel.isNotBlank()) Store.settings.defaultModel else ""
        // v1.2.0: Auto shows the routing strategy instead of provider/model.
        modelBtn.text = if (model == Router.AUTO) "Auto (" + Store.settings.routingStrategy + ")"
            else (p?.name ?: "No provider") + (if (model.isNotBlank()) " / " + model else "")
    }

    fun openConversation(c: Conversation) {
        if (isStreaming()) { Ui.toast(this, "Stop the current reply first"); return }
        pendingAtts.clear()
        pendingFolderId = ""
        refreshChips()
        conv = c
        activeModelNote = null
        closeSidebar()
        renderChat()
        chatList.post { scrollPos((chatAdapter?.count ?: 1) - 1) }
        hideKeyboard()
    }

    fun newChat() {
        newChatInFolder("")
    }

    /** Start a new chat; folderId files it into that folder on first send. */
    fun newChatInFolder(folderId: String) {
        if (isStreaming()) { Ui.toast(this, "Stop the current reply first"); return }
        pendingAtts.clear()
        pendingFolderId = folderId
        refreshChips()
        conv = null
        closeSidebar()
        renderChat()
        hideKeyboard()
    }

    /** v1.2.10 item 2: show or hide the in-chat search row. */
    fun toggleChatSearch() {
        val sb = searchBar ?: return
        if (sb.visibility == View.VISIBLE) {
            sb.visibility = View.GONE
            searchHits.clear(); searchIdx = -1
            searchLabel?.text = ""
            searchEt?.setText("")
            hideKeyboard()
        } else {
            sb.visibility = View.VISIBLE
            searchEt?.requestFocus()
        }
    }

    /** v1.2.10 item 2: re-scan the open chat for the typed text. Adapter
     *  positions ARE message indices, so setSelection jumps exactly. */
    fun runChatSearch() {
        val c = conv ?: return
        val q = (searchEt?.text?.toString() ?: "").trim().lowercase()
        searchHits.clear(); searchIdx = -1
        if (q.isNotEmpty()) {
            for (i in c.messages.indices)
                if (c.messages[i].content.lowercase().contains(q)) searchHits.add(i)
        }
        if (searchHits.isEmpty()) {
            searchLabel?.text = if (q.isEmpty()) "" else "0"
            return
        }
        jumpMatch(0)
    }

    /** v1.2.10 item 2: next (step 1) or previous (step -1) match. */
    fun jumpMatch(step: Int) {
        if (searchHits.isEmpty()) return
        val n = searchHits.size
        searchIdx = ((searchIdx + step) % n + n) % n
        scrollPos(searchHits[searchIdx])
        searchLabel?.text = (searchIdx + 1).toString() + "/" + n
    }

    fun chatMenu(c: Conversation) {
        // v1.2.10 item 2: pin/unpin and export join the chat menu.
        val items = arrayOf("Rename", "Move to folder…",
            if (c.pinned) "Unpin" else "Pin", "Export chat…", "Delete")
        Dialogs.beautify(android.app.AlertDialog.Builder(this)
            .setTitle(c.title.ifBlank { "(untitled)" })
            .setItems(items) { _, which ->
            when (which) {
                0 -> Dialogs.input(this, "Rename chat", c.title) { t ->
                    if (t.isNotEmpty()) { c.title = t; Store.save(); refreshSidebar() }
                }
                1 -> moveChatToFolder(c)
                2 -> {
                    c.pinned = !c.pinned
                    Store.save()
                    refreshSidebar()
                    Ui.toast(this, if (c.pinned) "Pinned" else "Unpinned")
                }
                3 -> exportMenu(c)
                else -> Dialogs.confirm(this, "Delete chat", "Delete \"" + c.title.ifBlank { "(untitled)" } + "\"?", "Delete") {
                    for (mm in c.messages) Attachments.deleteAtts(mm.atts)
                    Store.chats.remove(c)
                    if (conv === c) conv = null
                    Store.save()
                    renderChat()
                    refreshSidebar()
                }
            }
            }.setNegativeButton("Cancel", null).show())
    }

    /** v1.2.10 item 2: pick the export format for a whole chat. */
    private fun exportMenu(c: Conversation) {
        Dialogs.beautify(android.app.AlertDialog.Builder(this)
            .setTitle("Export \"" + c.title.ifBlank { "(untitled)" } + "\" as…")
            .setItems(arrayOf("Markdown (.md)", "PDF")) { _, w ->
                if (w == 0) exportChatMarkdown(c) else exportChatPdf(c)
            }
            .setNegativeButton("Cancel", null).show())
    }

    /** v1.2.10 item 2: the whole chat as a .md file in Downloads. */
    private fun exportChatMarkdown(c: Conversation) {
        try {
            val name = System.currentTimeMillis().toString() + "_" +
                ChatExport.slug(c.title) + ".md"
            val f = java.io.File(OutputKit.downloadsDir(this), name)
            f.writeText(ChatExport.markdown(c, java.util.Date()))
            Ui.toast(this, "Saved " + f.name)
            Store.log("chat exported: " + f.name + " " + Attachments.sizeLabel(f.length()))
        } catch (e: Exception) { Ui.toast(this, "Export failed: " + e.message) }
    }

    /** v1.2.10 item 2: the whole chat as a paginated PDF (built-in
     *  PdfDocument, no library — the app stays lightweight). Long messages
     *  continue line-by-line across pages instead of being clipped. */
    private fun exportChatPdf(c: Conversation) {
        try {
            val W = 595; val H = 842; val M = 40f
            val doc = android.graphics.pdf.PdfDocument()
            var pageNo = 0
            var page: android.graphics.pdf.PdfDocument.Page? = null
            var canvas: android.graphics.Canvas? = null
            var y = 0f
            fun newPage() {
                page?.let { doc.finishPage(it) }
                pageNo++
                page = doc.startPage(
                    android.graphics.pdf.PdfDocument.PageInfo.Builder(W, H, pageNo).create())
                canvas = page!!.canvas
                y = M
            }
            val tp = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            fun place(text: String, bold: Boolean, size: Float, color: Int, gap: Float) {
                if (text.isEmpty()) return
                tp.typeface = if (bold) android.graphics.Typeface.DEFAULT_BOLD
                    else android.graphics.Typeface.DEFAULT
                tp.textSize = size
                tp.color = color
                val sl = android.text.StaticLayout.Builder
                    .obtain(text, 0, text.length, tp, (W - 2 * M).toInt())
                    .setAlignment(android.text.Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(2f, 1.0f).build()
                var line = 0
                while (line < sl.lineCount) {
                    if (page == null || y > H - M - 12f) newPage()
                    var fit = 1
                    while (line + fit < sl.lineCount &&
                        y + (sl.getLineBottom(line + fit) - sl.getLineTop(line)) <= H - M) fit++
                    val top = sl.getLineTop(line)
                    val bottom = sl.getLineBottom(line + fit - 1)
                    canvas!!.save()
                    canvas!!.translate(M, y - top)
                    canvas!!.clipRect(0f, top.toFloat(), (W - 2 * M).toFloat(), bottom.toFloat())
                    sl.draw(canvas)
                    canvas!!.restore()
                    y += (bottom - top) + 4f
                    line += fit
                }
                y += gap
            }
            place(c.title.ifBlank { "Chat" }, true, 14f, 0xFF111111.toInt(), 10f)
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
                .format(java.util.Date())
            place("Exported " + stamp +
                (if (c.modelId.isNotBlank()) " · model " + c.modelId else ""),
                false, 9f, 0xFF666666.toInt(), 12f)
            for (m in c.messages) {
                if (m.content.isBlank()) continue
                when (m.role) {
                    "user" -> { place("You", true, 10f, 0xFF111111.toInt(), 2f)
                        place(m.content, false, 10f, 0xFF222222.toInt(), 8f) }
                    "assistant" -> { place("Assistant", true, 10f, 0xFF111111.toInt(), 2f)
                        place(m.content, false, 10f, 0xFF222222.toInt(), 8f) }
                    else -> place(m.content, false, 9f, 0xFF888888.toInt(), 6f)
                }
            }
            doc.finishPage(page!!)
            val name = System.currentTimeMillis().toString() + "_" +
                ChatExport.slug(c.title) + ".pdf"
            val f = java.io.File(OutputKit.downloadsDir(this), name)
            f.outputStream().use { doc.writeTo(it) }
            doc.close()
            Ui.toast(this, "Saved " + f.name)
            Store.log("chat exported: " + f.name + " " + Attachments.sizeLabel(f.length()))
        } catch (e: Exception) { Ui.toast(this, "Export failed: " + e.message) }
    }

    /** Move a chat into a folder (or back to unfiled). No reordering: the
     *  chat keeps its place in the list. */
    private fun moveChatToFolder(c: Conversation) {
        val names = ArrayList<String>()
        val ids = ArrayList<String>()
        if (c.folderId.isNotEmpty()) {
            names.add("Remove from folder")
            ids.add("")
        }
        for (f in Store.folders) {
            if (f.id == c.folderId) continue
            names.add(f.name)
            ids.add(f.id)
        }
        if (names.isEmpty()) {
            Ui.toast(this, "No folders yet — create one first")
            return
        }
        Dialogs.beautify(android.app.AlertDialog.Builder(this)
            .setTitle("Move \"" + c.title.ifBlank { "(untitled)" } + "\" to…")
            .setItems(names.toTypedArray()) { _, w ->
                c.folderId = ids[w]
                Store.save()
                refreshSidebar()
            }
            .setNegativeButton("Cancel", null).show())
    }

    fun toggleFolder(folderId: String) {
        if (!collapsedFolders.add(folderId)) collapsedFolders.remove(folderId)
        refreshSidebar()
    }

    fun newFolder() {
        Dialogs.input(this, "New folder", "") { t ->
            if (t.isEmpty()) return@input
            Store.folders.add(Folder(java.util.UUID.randomUUID().toString(), t))
            Store.save()
            refreshSidebar()
        }
    }

    fun folderMenu(f: Folder) {
        val items = arrayOf("New chat here", "Rename folder", "Delete folder")
        Dialogs.beautify(android.app.AlertDialog.Builder(this)
            .setTitle(f.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> newChatInFolder(f.id)
                    1 -> Dialogs.input(this, "Rename folder", f.name) { t ->
                        if (t.isNotEmpty()) { f.name = t; Store.save(); refreshSidebar() }
                    }
                    2 -> Dialogs.confirm(this, "Delete folder",
                        "Delete \"" + f.name + "\"? Its chats are kept — they move back to the unfiled list.",
                        "Delete") {
                        for (c in Store.chats) if (c.folderId == f.id) c.folderId = ""
                        Store.folders.remove(f)
                        collapsedFolders.remove(f.id)
                        Store.save()
                        refreshSidebar()
                    }
                }
            }
            .setNegativeButton("Cancel", null).show())
    }

    private fun refreshSidebar() {
        val adapter = chatsList.adapter as? ChatsAdapter ?: return
        adapter.rows = computeSidebarRows()
        adapter.notifyDataSetChanged()
    }

    /** Sidebar rows for the current search query: a flat filtered list
     *  while searching; otherwise folder sections on top, then unfiled
     *  chats grouped under date headers. Store.chats is newest-first, so
     *  groups come out in order. */
    private fun computeSidebarRows(): List<SidebarRow> {
        val q = sidebarQuery.trim().lowercase()
        val rows = ArrayList<SidebarRow>()
        if (q.isNotEmpty()) {
            val hits = Store.chats.filter { it.title.lowercase().contains(q) }
            rows.add(SidebarRow.Header("Search results (" + hits.size + ")"))
            for (c in hits) rows.add(SidebarRow.Chat(c))
            return rows
        }
        // v1.2.10 item 2: pinned chats hold a section at the very top and
        // leave their normal folder/unfiled position.
        val pinned = Store.chats.filter { it.pinned }
        if (pinned.isNotEmpty()) {
            rows.add(SidebarRow.Header("Pinned (" + pinned.size + ")"))
            for (c in pinned) rows.add(SidebarRow.Chat(c))
        }
        for (f in Store.folders) {
            val inFolder = Store.chats.filter { it.folderId == f.id && !it.pinned }
            val expanded = !collapsedFolders.contains(f.id)
            rows.add(SidebarRow.FolderHead(f, expanded, inFolder.size))
            if (expanded) for (c in inFolder) rows.add(SidebarRow.Chat(c))
        }
        var lastLabel: String? = null
        for (c in Store.chats) {
            if (c.folderId.isNotEmpty() || c.pinned) continue
            val label = dateGroupLabel(c.updatedAt)
            if (label != lastLabel) {
                rows.add(SidebarRow.Header(label))
                lastLabel = label
            }
            rows.add(SidebarRow.Chat(c))
        }
        return rows
    }

    private fun dateGroupLabel(ts: Long): String {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val dayMs = 24L * 60 * 60 * 1000
        val todayStart = cal.timeInMillis
        return when {
            ts >= todayStart -> "Today"
            ts >= todayStart - dayMs -> "Yesterday"
            ts >= todayStart - 7 * dayMs -> "Previous 7 days"
            ts >= todayStart - 30 * dayMs -> "Previous 30 days"
            else -> "Older"
        }
    }

    // ---- sidebar ----

    private fun openSidebar() {
        // v1.2.2: opening the sidebar hides the keyboard.
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        currentFocus?.let { imm.hideSoftInputFromWindow(it.windowToken, 0) }
        scrim.visibility = View.VISIBLE
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(180).start()
        sidebarPanel.animate().translationX(0f).setDuration(200).start()
    }

    private fun closeSidebar() {
        scrim.animate().alpha(0f).setDuration(180).withEndAction { scrim.visibility = View.GONE }.start()
        sidebarPanel.animate().translationX(-sidebarPanel.width.toFloat()).setDuration(200).start()
    }

    override fun onBackPressed() {
        if (scrim.visibility == View.VISIBLE) closeSidebar() else super.onBackPressed()
    }

    private fun hideKeyboard() {
        try {
            val im = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            im.hideSoftInputFromWindow(input.windowToken, 0)
        } catch (e: Exception) {}
    }

    // ---- attachments ----

    private fun urisFrom(data: android.content.Intent?): List<android.net.Uri> {
        val out = ArrayList<android.net.Uri>()
        val clip = data?.clipData
        if (clip != null) for (i in 0 until clip.itemCount) out.add(clip.getItemAt(i).uri)
        else data?.data?.let { out.add(it) }
        return out
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) {
            if (requestCode == REQ_CAMERA) {
                // v0.6.1: never fail silently — the user pressed OK/back and
                // got nothing, with no toast and no log line, before this.
                TraceLog.log("attach", "camera cancelled/failed result=" + resultCode)
                camFile?.delete(); camFile = null; camId = null
                Ui.toast(this, "Photo was not saved — please try again")
            }
            return
        }
        when (requestCode) {
            REQ_IMAGES -> importMany(urisFrom(data))
            REQ_FILE -> importMany(urisFrom(data))
            REQ_CAMERA -> {
                val f = camFile
                val id = camId
                camFile = null
                camId = null
                TraceLog.log("attach", "camera result file=" + (f?.name ?: "null") +
                    " exists=" + (f?.exists() ?: false) + " size=" + (f?.length() ?: -1L))
                if (f != null && (!f.exists() || f.length() <= 0L)) {
                    // Some camera apps ignore EXTRA_OUTPUT and return a
                    // thumbnail (or a content Uri) instead of writing the
                    // file — recover that instead of attaching nothing.
                    val bmp = data?.extras?.get("data") as? android.graphics.Bitmap
                    if (bmp != null) {
                        try {
                            f.parentFile?.mkdirs()
                            java.io.FileOutputStream(f).use {
                                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
                            }
                            TraceLog.log("attach", "camera thumbnail saved size=" + f.length())
                        } catch (e: Exception) {
                            TraceLog.log("attach", "camera thumbnail save failed: " + (e.message ?: ""))
                        }
                    }
                }
                if (f != null && f.exists() && f.length() > 0L) {
                    Thread {
                        // The file name itself is the id from newCameraFile,
                        // so a lost camId is recovered from it.
                        val attId = id ?: f.name.substringBefore('.')
                        val a = Attachments.registerCamera(this, attId, f)
                        runOnUiThread {
            // v0.9.0: first run walks through key setup once.
            if (!Store.settings.onboarded) startActivity(android.content.Intent(this@MainActivity, OnboardingActivity::class.java))
                            pendingAtts.add(a)
                            refreshChips()
                            TraceLog.log("attach", "camera attached size=" + f.length())
                        }
                    }.start()
                } else {
                    // Last resort: a content Uri returned in data.
                    val u = data?.data
                    if (u != null) {
                        TraceLog.log("attach", "camera fallback importUri")
                        importMany(listOf(u))
                    } else {
                        TraceLog.log("attach", "camera result empty — nothing to attach")
                        Ui.toast(this, "Photo was not saved — please try again")
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        try { netWatch?.let { w -> getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(w) } } catch (e: Exception) {}
        super.onDestroy()
    }

    private fun importMany(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        Thread {
            val got = ArrayList<Att>()
            for (u in uris) Attachments.importUri(this, u)?.let { got.add(it) }
            runOnUiThread {
                Store.log("attach imported: " + got.size + " file(s)")
                pendingAtts.addAll(got)
                refreshChips()
            }
        }.start()
    }

    private fun refreshChips() {
        chipsRow.removeAllViews()
        if (pendingAtts.isEmpty()) { chipsScroll.visibility = View.GONE; return }
        chipsScroll.visibility = View.VISIBLE
        for (a in pendingAtts) chipsRow.addView(chipView(a))
        chipsScroll.post { chipsScroll.fullScroll(android.view.View.FOCUS_RIGHT) }
    }

    private fun chipView(a: Att): View {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = Ui.round(Ui.SURFACE, 12f)
        row.setPadding(Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4))
        if (a.kind == "image") {
            val iv = android.widget.ImageView(this)
            iv.setImageBitmap(Attachments.thumb(a.path, 72))
            iv.setOnClickListener { viewImageDialog(a) }
            row.addView(iv, LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)))
        } else {
            row.addView(Ui.tv(this, "\uD83D\uDCC4", 15f, Ui.TEXT))
        }
        val name = Ui.tv(this, a.name, 12f, Ui.TEXT)
        name.maxWidth = Ui.dp(this, 110)
        name.setSingleLine(true)
        name.ellipsize = android.text.TextUtils.TruncateAt.END
        val nlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        nlp.marginStart = Ui.dp(this, 5)
        row.addView(name, nlp)
        val x = Ui.tv(this, "✕", 14f, Ui.DIM)
        x.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 2), 0)
        x.setOnClickListener { pendingAtts.remove(a); Attachments.deleteAtt(a); refreshChips() }
        row.addView(x)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.marginEnd = Ui.dp(this, 6)
        return row
    }

    fun viewImageDialog(a: Att) {
        val f = java.io.File(Attachments.dir(this), a.path)
        if (!f.exists()) { Ui.toast(this, "File missing"); return }
        viewFileImageDialog(a.name, f.absolutePath)
    }

    private fun decodeSample(path: String, maxPx: Int): android.graphics.Bitmap? {
        val opts = android.graphics.BitmapFactory.Options()
        opts.inJustDecodeBounds = true
        android.graphics.BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0) return null
        var smp = 1
        while (Math.max(opts.outWidth, opts.outHeight) / (smp * 2) >= maxPx) smp *= 2
        opts.inSampleSize = smp
        opts.inJustDecodeBounds = false
        return android.graphics.BitmapFactory.decodeFile(path, opts)
    }

    fun viewFileImageDialog(name: String, absPath: String) {
        // v0.6.0: decode off the UI thread (was a blocking decode in the
        // dialog call). The dialog opens once the bitmap is ready.
        Thread {
            val bmp = decodeSample(absPath, 1600)
            runOnUiThread {
                if (bmp == null) { Ui.toast(this, "Could not decode image"); return@runOnUiThread }
                val iv = android.widget.ImageView(this)
                iv.setImageBitmap(bmp)
                iv.adjustViewBounds = true
                val mime = Attachments.mimeFromName(name).ifEmpty { "image/png" }
                val b = android.app.AlertDialog.Builder(this)
                b.setTitle(name).setView(iv)
                b.setPositiveButton("Close", null)
                b.setNeutralButton("Share") { _, _ -> shareFile(name, mime, absPath) }
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    b.setNegativeButton("Save") { _, _ -> saveImageFileToGallery(name, absPath) }
                }
                Dialogs.beautify(b.show())
            }
        }.start()
    }

    fun viewBitmapDialog(name: String, bmp: android.graphics.Bitmap) {
        try {
            val f = java.io.File(OutputKit.cacheDir(this), "share_" + System.currentTimeMillis() + ".png")
            java.io.FileOutputStream(f).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 95, it) }
            viewFileImageDialog(name, f.absolutePath)
        } catch (e: Exception) { Ui.toast(this, "Could not show image") }
    }

    /** Full-size view of an image the model produced. */
    fun viewOutputImage(alt: String, url: String) {
        val nm = alt.ifBlank { "image" }
        if (url.startsWith("data:")) {
            // P0-6: decode off the UI thread (was a blocking full-res decode).
            OutputKit.loadDataUrl(this, url, 1600) { b ->
                if (b == null) Ui.toast(this, "Could not decode image")
                else viewBitmapDialog(nm, b)
            }
            return
        }
        val cached = OutputKit.cacheFile(this, url)
        if (cached.exists() && cached.length() > 0) {
            viewFileImageDialog(nm, cached.absolutePath)
            return
        }
        Ui.toast(this, "Loading image…")
        OutputKit.download(this, url) { f ->
            if (f == null) Ui.toast(this, "Image load failed")
            else viewFileImageDialog(nm, f.absolutePath)
        }
    }

    private fun saveImageFileToGallery(name: String, absPath: String) {
        if (android.os.Build.VERSION.SDK_INT < 29) { Ui.toast(this, "Needs Android 10+"); return }
        try {
            val values = android.content.ContentValues()
            values.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
            values.put(android.provider.MediaStore.Images.Media.MIME_TYPE,
                Attachments.mimeFromName(name).ifEmpty { "image/png" })
            values.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/LightChat")
            val u = contentResolver.insert(
                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (u == null) { Ui.toast(this, "Save failed"); return }
            contentResolver.openOutputStream(u)?.use { os ->
                java.io.FileInputStream(absPath).use { it.copyTo(os) }
            }
            Ui.toast(this, "Saved to Pictures/LightChat")
        } catch (e: Exception) { Ui.toast(this, "Save failed: " + e.message) }
    }

    private fun saveImageToGallery(a: Att) {
        saveImageFileToGallery(a.name, java.io.File(Attachments.dir(this), a.path).absolutePath)
    }

    fun downloadAndOpen(url: String) {
        Ui.toast(this, "Downloading…")
        OutputKit.download(this, url) { f ->
            if (f == null) { Ui.toast(this, "Download failed (see Logs)"); return@download }
            val rel = f.absolutePath.removePrefix(filesDir.absolutePath + "/")
            val uri = android.net.Uri.parse("content://bd.desertfox.lightchat.files/" + rel)
            val i = android.content.Intent(android.content.Intent.ACTION_VIEW)
            i.setDataAndType(uri, Attachments.mimeFromName(f.name).ifEmpty { "application/octet-stream" })
            i.clipData = android.content.ClipData.newRawUri(f.name, uri)
            i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try { startActivity(i) }
            catch (e: Exception) { Ui.toast(this, "Saved " + f.name + " — no app to open it") }
        }
    }

    fun saveCodeAsFile(code: String, lang: String) {
        // v0.6.0: the extension comes from the model's lang string — sanitise
        // it to [a-z0-9] (max 6) so "../" can never escape the downloads dir.
        val ext = when (lang.trim().lowercase()) {
            "kotlin", "kt" -> "kt"; "java" -> "java"; "python", "py" -> "py"
            "javascript", "js" -> "js"; "typescript", "ts" -> "ts"; "json" -> "json"
            "html" -> "html"; "css" -> "css"; "xml" -> "xml"
            "bash", "sh", "shell" -> "sh"; "c" -> "c"; "cpp", "c++" -> "cpp"
            "sql" -> "sql"; "markdown", "md" -> "md"; "yaml", "yml" -> "yml"
            "" -> "txt"
            else -> lang.trim().lowercase()
                .filter { it in 'a'..'z' || it in '0'..'9' }.take(6).ifEmpty { "txt" }
        }
        try {
            val f = java.io.File(OutputKit.downloadsDir(this),
                System.currentTimeMillis().toString() + "_snippet." + ext)
            f.writeText(code)
            Ui.toast(this, "Saved " + f.name)
            Store.log("code saved: " + f.name + " " + Attachments.sizeLabel(f.length()))
        } catch (e: Exception) { Ui.toast(this, "Save failed: " + e.message) }
    }

    /** Wishlist item 9: write a reply to the downloads dir as .md (the
     *  markdown source, unchanged) or .docx (DocxWriter conversion). The
     *  filename comes from the reply's first line via the chat-export
     *  slugger, capped, so it is readable and filesystem-safe. */
    fun saveReplyFile(m: Msg, format: String) {
        try {
            val first = m.content.split('\n').firstOrNull { it.isNotBlank() } ?: "reply"
            val stem = ChatExport.slug(first.trim().take(40)).ifEmpty { "reply" }
            val name = stem + "." + format
            val f = java.io.File(OutputKit.downloadsDir(this), name)
            if (format == "docx") f.writeBytes(DocxWriter.build(m.content))
            else f.writeText(m.content)
            Ui.toast(this, "Saved " + f.name)
            Store.log("reply saved: " + f.name + " " + Attachments.sizeLabel(f.length()))
        } catch (e: Exception) { Ui.toast(this, "Save failed: " + e.message) }
    }

    fun regenerateFrom(m: Msg) {
        val c = conv ?: return
        if (isStreaming()) { Ui.toast(this, "Stop the current reply first"); return }
        val idx = c.messages.indexOf(m)
        if (idx >= 0) {
            while (c.messages.size > idx) c.messages.removeAt(idx)
            Store.touch(c); Store.saveChats(); renderChat(); startStream()
        }
    }

    fun editFrom(m: Msg) {
        val c = conv ?: return
        if (isStreaming()) { Ui.toast(this, "Stop the current reply first"); return }
        // Item 11: edit → regenerate — the pure truncation lives in EditKit
        // so the JVM suite can pin it; sending the edited text re-runs the
        // stream from that point (existing behaviour, now verified).
        val resend = EditKit.truncateForEdit(c.messages, m) ?: return
        input.setText(resend.first)
        pendingAtts.clear()
        pendingAtts.addAll(resend.second)
        refreshChips()
        Store.touch(c); Store.saveChats(); renderChat()
        input.requestFocus()
    }

    fun messageMenu(m: Msg) {
        val c = conv ?: return
        val items = ArrayList<String>()
        items.add("Copy")
        items.add("Share")
        // v1.3.0 wishlist item 9: save a reply as a file — .md keeps the
        // markdown source, .docx converts it to WordprocessingML.
        if (m.role == "assistant") { items.add("Save as .md"); items.add("Save as .docx") }
        if (m.role == "assistant") items.add("Regenerate")
        if (m.role == "user") items.add("Edit")
        items.add("Delete")
        Dialogs.beautify(android.app.AlertDialog.Builder(this)
            .setTitle(if (m.role == "user") "Your message" else "Reply")
            .setItems(items.toTypedArray()) { _, w ->
                when (items[w]) {
                    "Copy" -> Ui.copy(this, m.content)
                    "Share" -> {
                        val i = android.content.Intent(android.content.Intent.ACTION_SEND)
                        i.type = "text/plain"
                        i.putExtra(android.content.Intent.EXTRA_TEXT, m.content)
                        try { startActivity(android.content.Intent.createChooser(i, "Share")) }
                        catch (e: Exception) {}
                    }
                    "Save as .md" -> saveReplyFile(m, "md")
                    "Save as .docx" -> saveReplyFile(m, "docx")
                    "Regenerate" -> regenerateFrom(m)
                    "Edit" -> editFrom(m)
                    "Delete" -> {
                        if (isStreaming()) { Ui.toast(this, "Stop the current reply first"); return@setItems }
                        Attachments.deleteAtts(m.atts)
                        c.messages.remove(m)
                        Store.touch(c); Store.saveChats(); renderChat()
                    }
                }
            }.setNegativeButton("Cancel", null).show())
    }



    private fun shareAtt(a: Att) {
        shareFile(a.name, a.mime, java.io.File(Attachments.dir(this), a.path).absolutePath)
    }

    private fun shareFile(name: String, mime: String, absPath: String) {
        val rel = absPath.removePrefix(filesDir.absolutePath + "/")
        val uri = android.net.Uri.parse("content://bd.desertfox.lightchat.files/" + rel)
        val i = android.content.Intent(android.content.Intent.ACTION_SEND)
        i.type = mime
        i.putExtra(android.content.Intent.EXTRA_STREAM, uri)
        i.clipData = android.content.ClipData.newRawUri(name, uri)
        i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(android.content.Intent.createChooser(i, "Share " + name)) }
        catch (e: Exception) { Ui.toast(this, "No app to share with") }
    }

    private fun refreshSearchBtn() {
        searchBtn.on = searchEnabled
        searchBtn.background = Ui.round(
            if (searchEnabled) 0xFFFFFFFF.toInt() else Ui.INPUT_BG, 22f)
    }

    // ---- sending / streaming ----

    // Wishlist item 6: offline queue. netUp is refreshed by the system
    // network watcher; a send with no connectivity is stored with queued=true
    // (the bubble shows a hint), and flushOutbox streams the reply the
    // moment the network is back. The watcher is registered in onCreate and
    // unregistered in onDestroy, so it costs nothing while the app is closed.
    private var netUp = true
    private var netWatch: ConnectivityManager.NetworkCallback? = null

    private fun netUp(): Boolean {
        return try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return true
            val n = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(n) ?: return false
            // INTERNET only, not VALIDATED: a captive-portal-less phone on a
            // slow or rate-limited link still gets to try the real send, and
            // a real failure shows its own error with a retry.
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (e: Exception) { true }
    }

    private fun postFlush() {
        runOnUiThread {
            netUp = netUp()
            if (netUp) flushOutbox()
        }
    }

    /** Wishlist item 6: send every queued (offline) user message once the
     *  network is back. The stream carries the whole chat history anyway, so
     *  all queued rows of one chat go out in a single reply request; older
     *  chats wait until their turn (one chat per flush, no parallel streams). */
    private fun flushOutbox() {
        if (isStreaming()) return
        val c = Store.chats.firstOrNull { ch -> ch.messages.any { it.role == "user" && it.queued } } ?: return
        if (conv !== c) {
            openConversation(c)
            if (conv !== c) return   // openConversation refused (streaming race)
        }
        for (m in c.messages) if (m.role == "user") m.queued = false
        Store.save()
        renderChat()
        Ui.toast(this, "Back online \u2014 sending queued messages")
        startStream()
        TraceLog.log("queue", "flushed chat " + c.id)
    }

    private fun onSend() {
        val t = input.text.toString().trim()
        if ((t.isEmpty() && pendingAtts.isEmpty()) || isStreaming()) return
        // v1.2.1: the search toggle is sticky — no per-message reset; only
        // tapping 🌐 again turns it off.
        val doSearch = searchEnabled
        input.setText("")
        hideKeyboard()
        if (conv == null) {
            conv = Store.newConversation(pendingFolderId)
            pendingFolderId = ""
        }
        val c = conv!!
        if (c.title.isBlank()) {
            c.title = t.take(40).ifBlank { pendingAtts.firstOrNull()?.name?.take(40) ?: "Chat" }
            refreshSidebar()
        }
        val m = Msg("user", t, System.currentTimeMillis())
        if (pendingAtts.isNotEmpty()) {
            m.atts.addAll(pendingAtts)
            pendingAtts.clear()
            refreshChips()
            Store.log("send with " + m.atts.size + " attachment(s)")
        }
        c.messages.add(m)
        Store.touch(c)
        renderChat()
        if (!netUp()) {
            // Wishlist item 6: no network — hold the message in the outbox
            // instead of failing; flushOutbox sends it when connectivity is
            // back. The text and any attachments are already saved above.
            m.queued = true
            Store.save()
            renderChat()
            Ui.toast(this, "No network \u2014 message queued, sends when you're back online")
            return
        }
        startStream(doSearch, if (doSearch) t else "")
    }

    private fun startStream(search: Boolean = false, searchQuery: String = "") {
        val c = conv ?: return
        val p = Store.effectiveProvider(c)
        if (p == null) { failStream("Add a provider first (Providers in the sidebar)"); return }
        // v1.2.0: Auto — the routing strategy picks provider + model per message.
        var model = if (c.modelId.isNotBlank()) c.modelId else Store.settings.defaultModel
        if (model == Router.AUTO) {
            model = p.models.firstOrNull {
                it.isNotBlank() && (p.allowed.isEmpty() || p.allowed.contains(it))
            } ?: ""
            if (model.isBlank()) {
                failStream("Auto needs a provider with fetched models — fetch models in Providers or pick one manually")
                return
            }
        }
        // v0.8.2: a provider without a key fails with a confusing 401 from the
        // gateway; say exactly what is missing before any network call.
        val localHost = p.baseUrl.contains("127.0.0.1") || p.baseUrl.contains("localhost")
        if (p.apiKey.isBlank() && !localHost) { failStream("Add your " + p.name + " API key first — Providers, tap the provider, paste the key"); return }
        if (model.isBlank()) { failStream("Select a model first (tap the name at the top)"); return }
        if (p.models.isNotEmpty() && p.models.none { it == model }) {
            // model not in the fetched list — still allow, providers may accept any id
        }
        val placeholder = Msg("assistant", "", System.currentTimeMillis())
        // Batch C: a note above the reply shows the search happened — notes
        // are UI-only (never persisted or sent), so it costs nothing.
        var searchNote: Msg? = null
        if (search && searchQuery.isNotBlank()) {
            searchNote = Msg("note", "🔍 Searching the web…", System.currentTimeMillis())
            c.messages.add(searchNote)
        }
        c.messages.add(placeholder)
        Store.touch(c)
        renderChat()
        scrollToBottom()
        setStreamingUI(true)
        val f = StopFlag()
        flag = f
        val history = c.messages.filter { it !== placeholder && it.role == "user" || it !== placeholder && it.role == "assistant" }
        Thread {
            // Batch C: search FIRST (worker thread), then stream. A failed or
            // empty search never blocks the message — the chat continues
            // without results and the note says so.
            var system = Store.settings.systemPrompt
            // Wishlist item 10: saved memories ride into every chat's prompt.
            val memBlock = MemKit.memoryBlock(Store.memories)
            if (memBlock.isNotEmpty()) system += memBlock
            if (search && searchQuery.isNotBlank()) {
                // P1-1: the failure reason reaches the user — bot-blocked,
                // no network and genuinely-no-results are different problems.
                // Item 13: deep research (explicit Settings opt-in) runs
                // every provider instead of stopping at the first success.
                val out = try {
                    if (Store.settings.searchDeep)
                        WebSearch.deepSearch(searchQuery, WebSearch.cfgFrom(Store.settings))
                    else
                        WebSearch.searchOut(searchQuery, WebSearch.cfgFrom(Store.settings))
                } catch (e: Exception) { WebSearch.Outcome(emptyList(), "network") }
                val note = searchNote
                if (out.results.isNotEmpty()) {
                    system += WebSearch.contextBlock(searchQuery, out.results)
                    // Item 13: deep research asks the model to cite the
                    // sources inline by number.
                    if (Store.settings.searchDeep)
                        system += "\nCite the sources above inline as [1], [2] matching their numbers, and name the source when you rely on it."
                    pendingSources = out.results
                    if (note != null) uiHandler.post {
                        note.content = "🔍 Searched the web — " + out.results.size + " results"
                        chatAdapter?.notifyDataSetChanged()
                    }
                } else if (note != null) {
                    uiHandler.post {
                        note.content = "🔍 " + when (out.fail) {
                            "blocked" -> "Web search is blocked right now — answering without it"
                            "network" -> "No network for web search — answering without it"
                            else -> "Web search found nothing — answering without it"
                        }
                        chatAdapter?.notifyDataSetChanged()
                    }
                }
            }
            // Wishlist item 34: auto context compression. When the chat's
            // history crosses the character budget (Settings), the older turns
            // fold into ONE summary call; the first user message and the last
            // 4 stay verbatim and the summary rides in the system prompt. A
            // failed summary call falls back to the plain history — nothing
            // is lost, the per-request trim below still applies.
            var sendHistory = history
            var compSys = ""
            try {
                val budget = Store.settings.compBudgetChars
                if (CompKit.overBudget(history, budget)) {
                    val st = if (c.compSummary.isBlank()) null
                             else CompKit.State(c.compSummary, c.compThrough)
                    if (CompKit.needsSummary(history, st, budget)) {
                        val t0 = System.currentTimeMillis()
                        val sum = ChatClient.summarize(p, model, history, st)
                        if (sum != null) {
                            c.compSummary = sum
                            c.compThrough = CompKit.coveredThrough(history)
                            Store.touch(c)
                            Store.saveChats()
                            TraceLog.log("app", "compaction: summary " + sum.length +
                                " chars in " + (System.currentTimeMillis() - t0) + " ms")
                        } else {
                            TraceLog.log("app", "compaction: summary call failed — sending plain history")
                        }
                    }
                    val eff = if (c.compSummary.isBlank()) null
                              else CompKit.State(c.compSummary, c.compThrough)
                    if (eff != null && eff.through >= 0) {
                        compSys = CompKit.summaryBlock(eff.summary)
                        sendHistory = CompKit.keptMsgs(history)
                        TraceLog.log("app", "compaction: sending " + sendHistory.size +
                            " msgs of " + history.size + " (budget " + budget + ")")
                    }
                }
            } catch (e: Exception) {
                TraceLog.log("app", "compaction error: " + e.javaClass.simpleName)
            }
            // P0-1: the delta piece used to be ignored (onDelta = { scheduleUi() }),
            // so the placeholder stayed blank until the whole reply arrived.
            // Append each piece on the UI thread, then repaint only the last row.
            // v1.2.4: the tool loop. Native "tools" first; a 4xx that looks like
            // tools being refused falls back to prompt mode once; a 4xx that
            // rejects the scanned-PDF page images retries once without them.
            val defs = if (Store.settings.toolsOn) ToolKit.defs() else null
            // v1.2.6 item 20: identical searches within one send run once;
            // the repeats get the cached result.
            val memo = HashMap<String, String>()
            var promptMode = false
            var allowPages = true
            var tail: JSONArray? = null
            var calls: JSONArray? = null
            var onTC: ((JSONArray) -> Unit)? = null
            if (defs != null) onTC = { cs -> calls = cs }
            var rounds = 0
            // Wishlist item 10: the raw stream accumulates here so [[memory:]]
            // markers can be parsed out of the whole text each delta (they may
            // split across chunks); the visible bubble only ever sees the
            // cleaned text. memSeen dedupes markers within one send and caps
            // them at MemKit.MAX_PER_REPLY.
            val rawSb = StringBuilder()
            val memSeen = HashSet<String>()
            while (true) {
                rounds++
                calls = null
                var done: Pair<String, Int>? = null
                var err: Pair<String, String>? = null
                // v1.2.6 item 20: the LAST round drops the tools and tells
                // the model to answer from the results it already has, so the
                // loop always ends in an answer, not in a round-cap error.
                val lastRound = defs != null && rounds >= ToolKit.MAX_ROUNDS
                val sys = system + compSys + (if (promptMode) ToolKit.promptBlock() else "") +
                    (if (lastRound) ToolKit.finalNudge() else "")
                ChatClient.streamAuto(p, model, Store.settings.autoFailover, sys, sendHistory, f,
                    tools = if (lastRound) null else defs, tail = tail,
                    promptTools = promptMode, allowPages = allowPages,
                    onDelta = { piece ->
                        rawSb.append(piece)
                        val ex = MemKit.extract(rawSb.toString(), memSeen)
                        uiHandler.post {
                            placeholder.content = ex.first
                            for (mem in ex.second) {
                                Store.addMemory(mem)
                                Ui.toast(this@MainActivity, "\uD83E\uDDE0 Saved to memory")
                            }
                            scheduleUi()
                        }
                    },
                    onSwitch = { label ->
                        uiHandler.post { Ui.toast(this@MainActivity, label) }
                    },
                    onToolCalls = onTC,
                    onDone = { full, tokens -> done = full to tokens },
                    onError = { msg, partial -> err = msg to partial })
                val d = done
                val e2 = err
                val cc = calls
                if (d != null) {
                    runOnUiThread {
                        val ex = MemKit.extract(d.first, memSeen, final = true)
                        for (mem in ex.second) {
                            Store.addMemory(mem)
                            Ui.toast(this@MainActivity, "\uD83E\uDDE0 Saved to memory")
                        }
                        doneStream(ex.first, d.second, placeholder)
                    }
                    break
                } else if (cc != null && cc.length() > 0 && rounds <= ToolKit.MAX_ROUNDS) {
                    val r = ToolKit.runCalls(cc, memo)
                    val interim = placeholder.content
                    tail = ToolKit.tailFor(cc, r.first, interim)
                    Store.log("tools: " + r.second)
                    runOnUiThread {
                        placeholder.content = ""
                        rawSb.setLength(0)
                        c.messages.add(Msg("note", "🛠 " + r.second, System.currentTimeMillis()))
                        chatAdapter?.notifyDataSetChanged()
                        scrollToBottom()
                    }
                } else if (cc != null && cc.length() > 0) {
                    runOnUiThread { failStream("The model kept calling tools — stopped after " + ToolKit.MAX_ROUNDS + " rounds", "") }
                    break
                } else if (e2 != null) {
                    val m = e2.first
                    val low = m.lowercase()
                    val toolsBroke = defs != null && !promptMode && e2.second.isBlank() &&
                        (m.startsWith("400") || m.startsWith("404") || m.startsWith("422") ||
                         low.contains("tool") || low.contains("function"))
                    val pagesBroke = allowPages && e2.second.isBlank() && m.startsWith("4") &&
                        !m.startsWith("401") && !m.startsWith("403") && !m.startsWith("429") &&
                        history.any { hm -> hm.atts.any { it.sentPages } }
                    when {
                        toolsBroke -> {
                            promptMode = true
                            Store.log("tools: native refused (" + m.take(80) + ") — prompt-mode retry")
                        }
                        pagesBroke -> {
                            allowPages = false
                            Store.log("pdf: provider rejected page images — retrying without them")
                        }
                        else -> {
                            runOnUiThread { failStream(m, e2.second) }
                            break
                        }
                    }
                } else {
                    runOnUiThread { failStream("Invalid response from provider", "") }
                    break
                }
            }
        }.start()
    }

    private fun setStreamingUI(streaming: Boolean) {
        sendBtn.text = if (streaming) "■" else "➤"
        if (streaming) {
            sendBtn.background = Ui.round(Ui.ERROR, 26f)
            sendBtn.setTextColor(android.graphics.Color.WHITE)
        } else {
            sendBtn.background = Ui.round(0xFFFFFFFF.toInt(), 26f)
            sendBtn.setTextColor(0xFF212121.toInt())
        }
        chatAdapter?.notifyDataSetChanged()
    }

    private fun doneStream(full: String, tokens: Int, placeholder: Msg) {
        val c = conv ?: return
        flag = null
        setStreamingUI(false)
        val served = ChatClient.lastServed
        Store.log("chat ok — " + (if (tokens > 0) tokens.toString() + " tokens" else "no token count") +
            (if (served != null) " · " + served else ""))
        activeModelNote = if (ChatClient.lastSwitched && served != null) served else null
        updateToolbar()
        if (full.isBlank() && tokens < 0) {
            c.messages.remove(placeholder)
        } else {
            // v1.2.2: the inline [n] citations in the answer resolve to the
            // tappable sources on the message — no separate Sources footer.
            var text = full
            val srcs = pendingSources
            pendingSources = emptyList()
            if (srcs.isNotEmpty()) {
                placeholder.srcs.clear()
                for (r in srcs) placeholder.srcs.add(r.title + "\u0001" + r.url)
            }
            placeholder.content = text
            if (tokens > 0) placeholder.tokens = tokens
        }
        Store.touch(c)
        Store.save()
        chatAdapter?.notifyDataSetChanged()
        scrollToBottom()
    }

    /** Plain-words version of common provider errors — the raw JSON
     *  ("unsupported input or output modalities") confuses users. */
    private fun friendlyChatError(msg: String): String {
        if (msg.contains("unsupported input or output modalities", ignoreCase = true))
            return "This model doesn't accept images — try a vision model, or send without the photo."
        return msg
    }

    private fun failStream(msg: String, partial: String = "") {
        Store.log("chat error — " + msg)
        // Wishlist item 35: died while the user was away — remember it so
        // onResume can retry ONCE when they come back.
        if (paused) autoRetryPending = true
        val shown = friendlyChatError(msg)
        val c = conv ?: return
        flag = null
        setStreamingUI(false)
        // P1-5: keep any partial reply text instead of discarding it. The
        // placeholder holds the streamed text already (P0-1 appends deltas);
        // if the error carried partial text, use that. Only a blank
        // placeholder is dropped, and the error row goes below the partial.
        val last = c.messages.lastOrNull()
        if (last != null && last.role == "assistant") {
            if (partial.isNotBlank()) last.content = partial
            if (last.content.isBlank()) c.messages.removeAt(c.messages.size - 1)
        }
        c.messages.add(Msg("error", shown, System.currentTimeMillis()))
        Store.touch(c)
        Store.save()
        chatAdapter?.notifyDataSetChanged()
        scrollToBottom()
    }

    fun stopStream() {
        flag?.stop()
    }

    fun retryLast() {
        if (isStreaming()) return
        val c = conv ?: return
        while (c.messages.isNotEmpty() && c.messages.last().role == "error") {
            c.messages.removeAt(c.messages.size - 1)
        }
        if (c.messages.isNotEmpty() && c.messages.last().role == "assistant" &&
            c.messages.last().content.isBlank()) c.messages.removeAt(c.messages.size - 1)
        if (c.messages.none { it.role == "user" }) { renderChat(); return }
        Store.touch(c)
        Store.save()
        renderChat()
        // v1.2.3: let the cleared chat paint first — the old error bubble
        // must visibly leave before the retry streams its own result.
        chatList.post { startStream() }
    }

    // Item 9 (fork): jump to an absolute row on the RecyclerView chat list.
    private fun scrollPos(pos: Int) {
        (chatList.layoutManager as? LinearLayoutManager)?.scrollToPosition(pos)
    }

    private fun scrollToBottom() {
        scrollDownBtn?.visibility = View.GONE
        chatList.post { scrollPos((chatAdapter?.count ?: 1) - 1) }
    }

    private fun scheduleUi() {
        uiHandler.post {
            val now = System.currentTimeMillis()
            if (now - lastPaint >= 150) {
                lastPaint = now
                paintStream()
            } else if (!pendingPaint) {
                pendingPaint = true
                uiHandler.postDelayed({
                    pendingPaint = false
                    lastPaint = System.currentTimeMillis()
                    paintStream()
                }, 150)
            }
        }
    }

    // P0-1 / P1-2: repaint only the last (streaming) row in place instead of
    // notifyDataSetChanged() on every tick, and auto-scroll only if the list
    // was already at the bottom — otherwise show the floating ↓ button.
    private fun paintStream() {
        val adapter = chatAdapter ?: return
        val lastPos = adapter.count - 1
        if (lastPos < 0) return
        val lm = chatList.layoutManager as? LinearLayoutManager
        val first = lm?.findFirstVisibleItemPosition() ?: -1
        val last = lm?.findLastVisibleItemPosition() ?: -1
        val atBottom = chatAtBottom(last, lastPos + 1)
        if (lastPos in first..last) {
            val row = chatList.getChildAt(lastPos - first)
            adapter.repaint(lastPos, row)
        }
        if (isStreaming()) {
            if (atBottom) scrollToBottom()
            else scrollDownBtn?.visibility = View.VISIBLE
        } else {
            scrollDownBtn?.visibility = View.GONE
        }
    }

    // ---- model picker ----

    private fun openModelPicker() {
        // v0.6.0: switching model mid-stream is blocked, like opening
        // another chat mid-stream.
        if (isStreaming()) { Ui.toast(this, "Stop the current reply first"); return }
        val c = conv
        val current = if (c != null && c.modelId.isNotBlank()) c.modelId
        else Store.settings.defaultModel
        Dialogs.modelPicker(this, current, { p, model -> applyModel(p, model) }) { applyAuto() }
    }

    /** v1.2.0: "Auto" — the default routing strategy picks provider + model
     *  for every message. */
    /** Item 12: pick a prompt template; it is inserted at the cursor and
     *  never auto-sent. */
    private fun templatesDialog() {
        val ts = Store.settings.promptTemplates
        val items = ArrayList(ts)
        items.add("Edit template list")
        Dialogs.beautify(android.app.AlertDialog.Builder(this)
            .setTitle("Prompt templates")
            .setItems(items.toTypedArray()) { d, w ->
                d.dismiss()
                if (w >= ts.size) editTemplatesDialog() else insertTemplate(ts[w])
            }.show())
    }

    private fun insertTemplate(t: String) {
        val ed = input.text
        val at = input.selectionEnd.coerceIn(0, ed.length)
        ed.insert(at, t)
        input.setSelection(Math.min(ed.length, at + t.length))
    }

    /** Editable list: one template per --- separated block. */
    private fun editTemplatesDialog() {
        val box = android.widget.EditText(this)
        box.setText(Store.settings.promptTemplates.joinToString("\n---\n"))
        box.minLines = 6
        Dialogs.beautify(android.app.AlertDialog.Builder(this)
            .setTitle("Edit templates (separate with --- lines)")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val parts = box.text.toString().split(Regex("\\n-{3,}\\n"))
                Store.settings.promptTemplates = ArrayList(
                    parts.map { it.trim('\n') }.filter { it.isNotBlank() })
                Store.save()
                Ui.toast(this, "Templates saved")
            }
            .setNegativeButton("Cancel", null)
            .show())
    }

    private fun applyAuto() {
        activeModelNote = null
        Store.settings.lastUsedModel = Router.AUTO
        val c = conv
        if (c == null) {
            Store.settings.defaultModel = Router.AUTO
            Store.save()
            updateToolbar()
            return
        }
        val changed = c.modelId != Router.AUTO
        c.modelId = Router.AUTO
        if (c.messages.isNotEmpty() && changed) {
            c.messages.add(Msg("note", "Switched to Auto — " + Store.settings.routingStrategy +
                " routing", System.currentTimeMillis()))
        }
        if (c.messages.isEmpty()) {
            Store.settings.defaultModel = Router.AUTO
        }
        Store.touch(c)
        Store.save()
        chatAdapter?.notifyDataSetChanged()
        updateToolbar()
    }

    private fun applyModel(p: Provider, model: String) {
        activeModelNote = null
        // v0.6.0: remember the last-used model — the picker shows it first.
        Store.settings.lastUsedModel = model
        val c = conv
        if (c == null) {
            Store.settings.defaultProviderId = p.id
            Store.settings.defaultModel = model
            Store.save()
            updateToolbar()
            return
        }
        val changed = c.providerId != p.id || c.modelId != model
        c.providerId = p.id
        c.modelId = model
        if (c.messages.isNotEmpty() && changed) {
            c.messages.add(Msg("note", "Switched to " + p.name + " / " + model, System.currentTimeMillis()))
        }
        if (c.messages.isEmpty()) {
            Store.settings.defaultProviderId = p.id
            Store.settings.defaultModel = model
        }
        Store.touch(c)
        Store.save()
        chatAdapter?.notifyDataSetChanged()
        updateToolbar()
    }

    override fun onResume() {
        super.onResume()
        // v1.2.6 item 21: the theme may have changed in Settings while we
        // were away — rebuild this screen in the new palette.
        if (Ui.stale(this)) {
            Ui.applyTheme(Store.settings.theme, this)
            recreate()
            return
        }
        val wasPaused = paused
        paused = false
        TraceLog.log("app", "onResume")
        refreshSidebar()
        chatAdapter?.notifyDataSetChanged()
        updateToolbar()
        // Wishlist item 6: a message queued while offline goes out as soon as
        // the app is back in front with a working network.
        netUp = netUp()
        if (netUp) flushOutbox()
        // Wishlist item 35: the stream died while we were away — one silent
        // retry now that the user is back and the process is foregrounded.
        if (wasPaused && autoRetryPending && !isStreaming() && netUp) {
            autoRetryPending = false
            if (conv?.messages?.lastOrNull()?.role == "error") retryLast()
        }
    }

    override fun onPause() {
        super.onPause()
        paused = true
        Store.saveNow()
    }
}
