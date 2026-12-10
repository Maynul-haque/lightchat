package bd.desertfox.lightchat

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.util.UUID

class ProvidersActivity : Activity() {

    private lateinit var list: ListView
    private var hintView: TextView? = null

    /** A base URL is valid only if it parses as http(s) with a host. */
    private fun isValidBaseUrl(u: String): Boolean {
        return try {
            val url = java.net.URL(u)
            (url.protocol == "http" || url.protocol == "https") && url.host.isNotEmpty()
        } catch (e: Exception) { false }
    }

    /** P0-3: plain http is only allowed for the local loopback (LLM Router on
     *  127.0.0.1, the app's own LAN server). Remote providers must be https —
     *  the manifest's network security config blocks cleartext otherwise. */
    private fun isCleartextBlocked(u: String): Boolean {
        return try {
            val url = java.net.URL(u)
            url.protocol == "http" &&
                url.host !in setOf("127.0.0.1", "localhost", "::1", "[::1]")
        } catch (e: Exception) { false }
    }

    private fun normUrl(u: String): String =
        u.trim().lowercase().trimEnd('/')

    /** v1.2.3: an extra-key line may carry an account label after the key —
     *  "key | label" (a spaced hyphen or em dash also separates). A line
     *  with no separator is just a key. */
    private fun parseKeyLine(line: String): Pair<String, String?> {
        val t = line.trim()
        if (t.isEmpty()) return "" to null
        // separators are searched on the RAW line so "key | " (label typed
        // then deleted) still strips the pipe off the key
        for (sep in listOf(" | ", " — ", " - ")) {
            val i = line.indexOf(sep)
            if (i > 0) {
                val k = line.substring(0, i).trim()
                if (k.isNotEmpty()) return k to line.substring(i + sep.length).trim().ifEmpty { null }
            }
        }
        return t to null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TraceLog.init(this)
        TraceLog.log("activity", "ProvidersActivity onCreate")
        Store.load(this)
        Ui.applyTheme(Store.settings.theme, this)   // v1.2.6 item 21: open in the saved palette
        Ui.markBuilt(this)
        buildUi()
        // v1.3.12 screenshot §10.5: Analytics' Open action jumps straight to
        // one provider's editor.
        intent.getStringExtra("edit")?.let { id ->
            Store.providers.firstOrNull { it.id == id }?.let { editProvider(it) }
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Ui.BG)
        setContentView(root)
        EdgeToEdge.fit(root)

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(Ui.SURFACE)
        val back = Ui.tv(this, "←", 20f, Ui.TEXT)
        back.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0)
        back.setOnClickListener { finish() }
        bar.addView(back)
        bar.addView(Ui.tv(this, "Providers", 18f, Ui.TEXT),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // v1.2.5: the three header actions restyled — import and add are two
        // equal 34dp circular icon buttons with a real gap between them, and
        // ★ Free is its own outlined pill sitting apart at the right edge, so
        // the row no longer reads as three mismatched boxes stuck together.
        val imp = ImportIcon(this)
        imp.contentDescription = "Import keys"
        imp.background = Ui.round(0xFF2A2E38.toInt(), 17f)
        imp.setOnClickListener { importKeysDialog() }
        bar.addView(imp, LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34)))

        val add = TextView(this)
        add.text = "+"
        add.textSize = 20f
        add.setTextColor(Ui.TEXT)
        add.gravity = Gravity.CENTER
        add.background = Ui.round(0xFF2A2E38.toInt(), 17f)
        add.contentDescription = "Add provider"
        add.setOnClickListener { editProvider(null) }
        val addLp = LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34))
        addLp.marginStart = Ui.dp(this, 10)
        bar.addView(add, addLp)

        // v0.8.0: one-tap add from the free-provider catalog — now an
        // outlined chip, visually separate from the icon pair.
        val cat = TextView(this)
        cat.text = "★ Free"
        cat.textSize = 13f
        cat.setTextColor(Ui.TEXT)
        cat.gravity = Gravity.CENTER
        val chip = android.graphics.drawable.GradientDrawable()
        chip.setColor(Color.TRANSPARENT)
        chip.setStroke(Ui.dp(this, 1), Ui.BORDER)
        chip.cornerRadius = Ui.dp(this, 17).toFloat()
        cat.background = chip
        cat.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0)
        cat.setOnClickListener { showCatalog() }
        val catLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 34))
        catLp.marginStart = Ui.dp(this, 10)
        bar.addView(cat, catLp)
        root.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56)))

        list = ListView(this)
        list.divider = null
        list.adapter = ProvidersAdapter(this)
        root.addView(list, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // v1.3.12 screenshot §10.6: Keys is a real tab — the bar must stay
        // visible here exactly like on Chat and Server.
        root.addView(Ui.tabBar(this, "keys"))

        // v0.6.0: the hint is a real view now, hidden once the first
        // provider exists (it used to stay forever after being added once).
        val hint = Ui.tv(this, "No providers yet. Tap + to add a provider.\n\nAn OpenAI-compatible base URL works, e.g. https://api.openai.com/v1", 13f, Ui.DIM)
        hint.gravity = Gravity.CENTER
        hint.setPadding(Ui.dp(this, 24), Ui.dp(this, 40), Ui.dp(this, 24), 0)
        hintView = hint
        root.addView(hint, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        refresh()
    }

    /** v0.8.0: free-provider catalog picker. Adding pre-fills name and base
     *  URL with a blank key, then opens the edit form; the signup page is
     *  named in the toast so the user knows where to get the key. */
    private fun showCatalog() {
        val names = FreeCatalog.ENTRIES.map { it.name + " (" + it.note + ")" }
        AlertDialog.Builder(this)
            .setTitle("Free provider catalog")
            .setItems(names.toTypedArray()) { _, which ->
                val e = FreeCatalog.ENTRIES[which]
                val dup = Store.providers.any { it.name == e.name && normUrl(it.baseUrl) == normUrl(e.baseUrl) }
                if (dup) {
                    Ui.toast(this, e.name + " is already added")
                    return@setItems
                }
                val p = Provider(UUID.randomUUID().toString(), e.name, e.baseUrl, "")
                Store.providers.add(p)
                Store.save()
                refresh()
                editProvider(p)
                Ui.toast(this, "Get a free key at " + e.signup)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun refresh() {
        (list.adapter as? ProvidersAdapter)?.notifyDataSetChanged()
        hintView?.visibility = if (Store.providers.isEmpty()) View.VISIBLE else View.GONE
    }

    fun deleteProvider(p: Provider) {
        Dialogs.confirm(this, "Delete provider",
            "Delete \"" + p.name + "\"? Chats using it fall back to the default provider.", "Delete") {
            Store.providers.remove(p)
            Store.save()
            refresh()
        }
    }

    fun editProvider(existing: Provider?) {
        val localModels = ArrayList<String>()
        if (existing != null) localModels.addAll(existing.models)
        val allowedSel = HashSet<String>()
        if (existing != null) allowedSel.addAll(existing.allowed)
        // v0.6.0: editing an existing provider no longer skips the
        // not-tested warning — fetchedOrTested starts false for everyone.
        var fetchedOrTested = false
        var lastTestFailed = false

        val scroll = ScrollView(this)
        val form = LinearLayout(this)
        form.orientation = LinearLayout.VERTICAL
        form.setPadding(Ui.dp(this, 20), Ui.dp(this, 12), Ui.dp(this, 20), Ui.dp(this, 4))
        scroll.addView(form)

        fun field(hint: String, prefill: String, password: Boolean, into: LinearLayout = form): EditText {
            val et = EditText(this)
            et.hint = hint
            et.setHintTextColor(Ui.DIM)
            et.setText(prefill)
            et.setTextColor(Ui.TEXT)
            et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            et.background = Ui.round(Ui.INPUT_BG, 10f)
            et.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11))
            if (password) et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            if (password) et.transformationMethod = PasswordTransformationMethod.getInstance()
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = Ui.dp(this, 8)
            into.addView(et, lp)
            return et
        }

        val nameEt = field("Name", existing?.name ?: "", false)
        val urlEt = field("Base URL (…/v1)", existing?.baseUrl ?: "", false)
        val keyRow = LinearLayout(this)
        keyRow.orientation = LinearLayout.HORIZONTAL
        keyRow.gravity = Gravity.CENTER_VERTICAL
        val keyEt = field("API key (optional)", existing?.apiKey ?: "", true, keyRow)
        // v1.2.2: an eye icon toggles show/hide; long press copies the key.
        val eye = TextView(this)
        eye.text = "\uD83D\uDC41"
        eye.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        eye.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 4), 0)
        eye.setOnClickListener {
            if (keyEt.transformationMethod == null) {
                keyEt.transformationMethod = PasswordTransformationMethod.getInstance()
            } else {
                keyEt.transformationMethod = null
            }
        }
        keyEt.setOnLongClickListener {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("key", keyEt.text.toString()))
            Ui.toast(this, "API key copied")
            true
        }
        keyRow.addView(eye, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        form.addView(keyRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // v1.2.0: extra keys on the same base URL — quota stacks across them
        // and the router rotates to the next key when one is refused.
        val extraEt = EditText(this)
        extraEt.hint = "Extra keys (optional), one per line — same base URL.\nOptional label after a key: key | label\nRequests rotate across all keys."
        extraEt.setHintTextColor(Ui.DIM)
        // v1.2.3: prefill extra keys with their labels ("key | label").
        extraEt.setText(existing?.let { e ->
            e.keys.drop(1).mapIndexed { i, k ->
                val l = e.keyLabels.getOrNull(i + 1)
                if (l.isNullOrBlank()) k else k + " | " + l
            }.joinToString("\n")
        } ?: "")
        extraEt.setTextColor(Ui.TEXT)
        extraEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        extraEt.background = Ui.round(Ui.INPUT_BG, 10f)
        extraEt.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11))
        extraEt.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        extraEt.minLines = 2
        val xlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        xlp.topMargin = Ui.dp(this, 8)
        form.addView(extraEt, xlp)

        // P1-14: Provider.enabled existed in the model but had no UI — the
        // only way to stop using a provider was to delete it.
        val enabledCb = android.widget.CheckBox(this)
        enabledCb.text = "Enabled (disabled providers are hidden from the model picker)"
        enabledCb.textSize = 13f
        enabledCb.setTextColor(Ui.TEXT)
        enabledCb.isChecked = existing?.enabled ?: true
        val ecbLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        ecbLp.topMargin = Ui.dp(this, 8)
        form.addView(enabledCb, ecbLp)

        // Per-provider custom headers, one "Name: value" per line (blank = none).
        // Used for gateways that need extra headers, e.g. OpenRouter's
        // HTTP-Referer / X-Title. Authorization / User-Agent can never be set here.
        val headersEt = EditText(this)
        headersEt.hint = "Custom headers (optional)\nHTTP-Referer: https://example.com\nX-Title: LightChat"
        headersEt.setHintTextColor(Ui.DIM)
        headersEt.setText(existing?.customHeaders?.entries?.joinToString("\n") { it.key + ": " + it.value } ?: "")
        headersEt.setTextColor(Ui.TEXT)
        headersEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        headersEt.background = Ui.round(Ui.INPUT_BG, 10f)
        headersEt.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11))
        headersEt.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        headersEt.minLines = 3
        headersEt.gravity = Gravity.TOP
        val hlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        hlp.topMargin = Ui.dp(this, 8)
        form.addView(headersEt, hlp)

        /** Parse "Name: value" lines; blank lines and lines without a colon are ignored. */
        fun parseHeaders(text: String): LinkedHashMap<String, String> {
            val out = LinkedHashMap<String, String>()
            for (line in text.split("\n")) {
                val t = line.trim()
                if (t.isEmpty()) continue
                val i = t.indexOf(':')
                if (i <= 0) continue
                val n = t.substring(0, i).trim()
                val v = t.substring(i + 1).trim()
                if (n.isEmpty() || v.isEmpty()) continue
                out[n] = v
            }
            return out
        }


        // v1.2.6 item 23: which coding-agent client this provider should look
        // like — relays such as AgentRouter / xingchiapi refuse generic API
        // clients ("unauthorized client detected"). Tap a chip to pick it;
        // tap the active chip again for none.
        var agentSel = existing?.agentMode ?: ""
        val agentBtns = LinkedHashMap<String, Button>()
        val agentRow = LinearLayout(this)
        agentRow.orientation = LinearLayout.HORIZONTAL
        fun paintAgentRow() {
            for ((id, b) in agentBtns) {
                val on = agentSel == id
                b.setTextColor(if (on) Ui.ACCENT_TEXT else Ui.TEXT)
                b.background = Ui.round(if (on) Ui.ACCENT else Ui.SURFACE, 20f)
            }
        }
        for (preset in AgentKit.PRESETS) {
            val b = Button(this)
            b.text = preset.label
            b.textSize = 12f
            b.isAllCaps = false
            b.setOnClickListener {
                agentSel = if (agentSel == preset.id) "" else preset.id
                paintAgentRow()
            }
            agentBtns[preset.id] = b
            agentRow.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also {
                it.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0)
            })
        }
        paintAgentRow()
        // P1-7: the label says plainly that this is a spoofed identity, and the
        // warning names the real risk (a relay can ban the key for it).
        val agentTitle = Ui.tv(this, "Relay compatibility (spoofed client identity)", 12f, Ui.DIM)
        agentTitle.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 4))
        form.addView(agentTitle)
        form.addView(agentRow)
        val agentWarn = Ui.tv(this,
            "Pretending to be a coding-agent client can satisfy relays that " +
            "reject generic API clients, but it may violate a relay's terms of " +
            "use and get the key banned. Leave it off unless you accept that " +
            "risk for this provider.", 11f, Ui.DIM)
        agentWarn.setPadding(0, Ui.dp(this, 6), 0, 0)
        form.addView(agentWarn)

        val status = Ui.tv(this, "", 13f, Ui.DIM)
        status.setPadding(0, Ui.dp(this, 10), 0, 0)

        val modelsTv = Ui.tv(this, "", 12f, Ui.DIM)
        // v1.3.12 screenshot §10.4: a per-model status list under the count
        // line — each row shows the model id and, after a test, a Ready /
        // Failed chip. Rows render lazily (first 12) so a 200-model provider
        // doesn't balloon the form.
        val modelsCol = LinearLayout(this)
        modelsCol.orientation = LinearLayout.VERTICAL
        val modelStatus = HashMap<String, String>()  // model id → "ready" | "fail: <msg>"
        // "+ N more" toggle: a big provider's full list on demand, 12 rows by default.
        var modelsExpanded = false
        fun refreshModelsCol() {
            modelsCol.removeAllViews()
            fun row(id: String) {
                val r = LinearLayout(this)
                r.orientation = LinearLayout.HORIZONTAL
                r.gravity = Gravity.CENTER_VERTICAL
                val name = Ui.tv(this, id, 12f, Ui.TEXT)
                name.maxLines = 1
                name.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                r.addView(name, LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val st = modelStatus[id]
                if (st != null) {
                    val ok = st == "ready"
                    val chip = Ui.tv(this, if (ok) "Ready" else "Failed",
                        11f, if (ok) 0xFF7ED4A6.toInt() else Ui.ERROR)
                    chip.background = Ui.round(Ui.SURFACE, 6f)
                    chip.setPadding(Ui.dp(this, 8), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 2))
                    if (!ok) {
                        chip.maxLines = 1
                        chip.ellipsize = android.text.TextUtils.TruncateAt.END
                        chip.contentDescription = "Failed: " + st.removePrefix("fail: ")
                    }
                    r.addView(chip, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = Ui.dp(this@ProvidersActivity, 8)
                    })
                }
                // show which of the listed models are allowed, right here
                if (allowedSel.contains(id)) {
                    val mark = Ui.tv(this, "Allowed", 10f, 0xFF7ED4A6.toInt())
                    mark.background = Ui.round(Ui.SURFACE, 6f)
                    mark.setPadding(Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6), Ui.dp(this, 2))
                    r.addView(mark, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = Ui.dp(this@ProvidersActivity, 6)
                    })
                }
                modelsCol.addView(r, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(0, Ui.dp(this@ProvidersActivity, 2), 0, 0)
                })
            }
            val shown = if (modelsExpanded) localModels else localModels.take(12)
            for (m in shown) row(m)
            if (localModels.size > 12) {
                val more = Ui.tv(this,
                    if (modelsExpanded) "Show less" else "+ " + (localModels.size - 12) + " more",
                    11f, Ui.ACCENT)
                more.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 2))
                more.setOnClickListener { modelsExpanded = !modelsExpanded; refreshModelsCol() }
                modelsCol.addView(more)
            }
        }
        fun refreshModelsTv() {
            modelsTv.text = if (localModels.isEmpty()) "No models yet"
            else localModels.size.toString() + " models: " +
                localModels.take(8).joinToString(", ") + (if (localModels.size > 8) " …" else "")
            refreshModelsCol()
        }
        refreshModelsTv()

        val manualRow = LinearLayout(this)
        manualRow.orientation = LinearLayout.HORIZONTAL
        manualRow.gravity = Gravity.CENTER_VERTICAL
        val manualEt = EditText(this)
        manualEt.hint = "Add model id manually"
        manualEt.setHintTextColor(Ui.DIM)
        manualEt.setTextColor(Ui.TEXT)
        manualEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        manualEt.background = Ui.round(Ui.INPUT_BG, 10f)
        manualEt.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11))
        manualEt.inputType = InputType.TYPE_CLASS_TEXT
        manualRow.addView(manualEt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val addModel = Button(this)
        addModel.text = "+"
        addModel.textSize = 14f
        addModel.minimumWidth = 0
        addModel.setTextColor(Ui.TEXT)
        addModel.background = Ui.round(Ui.SURFACE, 8f)
        addModel.isAllCaps = false
        addModel.setOnClickListener {
            val id = manualEt.text.toString().trim()
            if (id.isNotEmpty() && localModels.none { it == id }) {
                localModels.add(id)
                manualEt.setText("")
                refreshModelsTv()
            }
        }
        manualRow.addView(addModel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        form.addView(manualRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val btnRow = LinearLayout(this)
        btnRow.orientation = LinearLayout.HORIZONTAL
        btnRow.gravity = Gravity.CENTER_VERTICAL

        fun pill(label: String): Button {
            val b = Button(this)
            // v1.3.15: the default ~88 dp button minimum width squeezed the
            // four-pill row on narrow screens; "Allowed", the widest last
            // pill, clipped off the right edge and looked missing.
            b.minimumWidth = 0
            b.text = label
            b.textSize = 12f
            b.setTextColor(Ui.TEXT)
            b.background = Ui.round(Ui.SURFACE, 10f)
            b.isAllCaps = false
            b.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6))
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginEnd = Ui.dp(this, 8)
            btnRow.addView(b, lp)
            return b
        }

        val fetchBtn = pill("Fetch models")
        val testBtn = pill("Test")
        val testAllBtn = pill("Test all")
        val allowBtn = pill("Allowed")
        btnRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        // v1.3.15: even trimmed, four pills can overflow a narrow screen -
        // a scrollable row keeps every pill reachable on any width.
        val btnScroll = android.widget.HorizontalScrollView(this)
        btnScroll.isHorizontalScrollBarEnabled = false
        btnScroll.addView(btnRow)
        form.addView(btnScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        form.addView(modelsTv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        form.addView(modelsCol, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        form.addView(status, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        fun tempProvider(): Provider = Provider(
            existing?.id ?: "tmp", nameEt.text.toString().trim(),
            urlEt.text.toString().trim(), keyEt.text.toString(), ArrayList(localModels),
            enabledCb.isChecked,
            customHeaders = parseHeaders(headersEt.text.toString()),
            agentMode = agentSel)

        fetchBtn.setOnClickListener {
            val url = urlEt.text.toString().trim()
            if (!isValidBaseUrl(url)) { status.text = "Enter a valid base URL (http:// or https://…)"; status.setTextColor(Ui.ERROR); return@setOnClickListener }
            if (isCleartextBlocked(url)) { status.text = "HTTP is only allowed for 127.0.0.1 / localhost — remote providers need https://"; status.setTextColor(Ui.ERROR); return@setOnClickListener }
            status.text = "Fetching…"; status.setTextColor(Ui.DIM)
            val probe = tempProvider()
            Thread {
                try {
                    val models = ChatClient.fetchModels(probe)
                    runOnUiThread {
                        localModels.clear()
                        localModels.addAll(models)
                        refreshModelsTv()
                        fetchedOrTested = true
                        // v0.6.0: a later successful fetch clears the stale
                        // failure — no more spurious "Save anyway?" prompt.
                        lastTestFailed = false
                        // v1.3.7 item 39: a fresh model list re-enables every
                        // model this provider had marked "does not exist".
                        Router.clearDead(probe.name)
                        Store.log("fetch models ok: " + models.size + " (" + probe.name + ")")
                        status.text = models.size.toString() + " models found"
                        status.setTextColor(0xFF7ED4A6.toInt())
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Store.log("fetch models failed (" + probe.name + "): " + (e.message ?: "error"))
                        status.text = "Fetch failed: " + (e.message ?: "error")
                        status.setTextColor(Ui.ERROR)
                        Ui.toast(this, "Fetch failed")
                    }
                }
            }.start()
        }

        testAllBtn.setOnClickListener {
            // v1.3.12 screenshot §10.4: test every model this provider lists,
            // sequentially (battery-friendly), painting each row's Ready /
            // Failed chip as its answer lands.
            if (localModels.isEmpty()) {
                status.text = "Fetch models first — Test all needs models"
                status.setTextColor(Ui.ERROR)
                return@setOnClickListener
            }
            val probe = tempProvider()
            val list = ArrayList(localModels)
            modelStatus.clear()
            testAllBtn.isEnabled = false
            Thread {
                var ready = 0; var failed = 0
                for ((idx, m) in list.withIndex()) {
                    val r = ChatClient.testProvider(probe, m)
                    runOnUiThread {
                        modelStatus[m] = if (r.ok) "ready" else "fail: " + r.detail
                        if (r.ok) ready++ else failed++
                        refreshModelsCol()
                        status.text = "Testing " + (idx + 1) + "/" + list.size + " — " + m
                        status.setTextColor(Ui.DIM)
                    }
                }
                runOnUiThread {
                    testAllBtn.isEnabled = true
                    status.text = "Test done: " + ready + " Ready, " + failed + " Failed"
                    status.setTextColor(if (failed == 0) 0xFF7ED4A6.toInt() else Ui.ERROR)
                }
            }.start()
        }

        testBtn.setOnClickListener {
            val model = localModels.firstOrNull() ?: existing?.models?.firstOrNull()
            if (model == null) {
                status.text = "Fetch models first — Test needs a model"
                status.setTextColor(Ui.ERROR)
                return@setOnClickListener
            }
            status.text = "Testing…"; status.setTextColor(Ui.DIM)
            val probe = tempProvider()
            Thread {
                val r = ChatClient.testProvider(probe, model)
                runOnUiThread {
                    fetchedOrTested = true
                    lastTestFailed = !r.ok
                    Store.log("test " + (if (r.ok) "pass" else "fail") + " (" + probe.name + " / " + model + "): " + r.detail)
                    status.text = (if (r.ok) "Pass — " else "Fail — ") + r.detail
                    status.setTextColor(if (r.ok) 0xFF7ED4A6.toInt() else Ui.ERROR)
                }
            }.start()
        }

        allowBtn.setOnClickListener {
            if (localModels.isEmpty()) {
                status.text = "Fetch models first — the list is built from them"
                status.setTextColor(Ui.ERROR)
                return@setOnClickListener
            }
            val sel = HashSet(allowedSel)
            val shown = ArrayList<String>()
            val lv = ListView(this)
            lv.divider = null
            lv.adapter = object : android.widget.BaseAdapter() {
                override fun getCount(): Int = shown.size
                override fun getItem(pos: Int): String = shown[pos]
                override fun getItemId(pos: Int): Long = pos.toLong()
                override fun getView(pos: Int, cv: View?, parent: ViewGroup): View {
                    // row = checkbox + model id + test chip, so the models that
                    // answered Ready are visible right in the picker.
                    val m = shown[pos]
                    val row = cv as? LinearLayout ?: LinearLayout(this@ProvidersActivity)
                    row.removeAllViews()
                    row.orientation = LinearLayout.HORIZONTAL
                    row.gravity = Gravity.CENTER_VERTICAL
                    row.setPadding(Ui.dp(this@ProvidersActivity, 4), Ui.dp(this@ProvidersActivity, 6),
                        Ui.dp(this@ProvidersActivity, 4), Ui.dp(this@ProvidersActivity, 6))
                    val cb = android.widget.CheckBox(this@ProvidersActivity)
                    cb.isChecked = sel.contains(m)
                    cb.setOnCheckedChangeListener { _, c ->
                        if (c) sel.add(m) else sel.remove(m)
                    }
                    row.addView(cb, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    val name = Ui.tv(this@ProvidersActivity, m, 14f, Ui.TEXT)
                    name.maxLines = 1
                    name.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    row.addView(name, LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    val st = modelStatus[m]
                    if (st != null) {
                        val ok = st == "ready"
                        val chip = Ui.tv(this@ProvidersActivity, if (ok) "Ready" else "Failed",
                            11f, if (ok) 0xFF7ED4A6.toInt() else Ui.ERROR)
                        chip.background = Ui.round(Ui.SURFACE, 6f)
                        chip.setPadding(Ui.dp(this@ProvidersActivity, 8), Ui.dp(this@ProvidersActivity, 2),
                            Ui.dp(this@ProvidersActivity, 8), Ui.dp(this@ProvidersActivity, 2))
                        if (!ok) chip.maxLines = 1
                        row.addView(chip, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginStart = Ui.dp(this@ProvidersActivity, 8)
                        })
                    }
                    row.setOnClickListener { cb.isChecked = !cb.isChecked }
                    return row
                }
            }
            val search = EditText(this)
            search.hint = "Search models…"
            search.setHintTextColor(Ui.DIM)
            search.setTextColor(Ui.TEXT)
            search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            search.background = Ui.round(Ui.INPUT_BG, 10f)
            search.isSingleLine = true
            search.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10))
            search.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                    shown.clear()
                    val t = (s?.toString() ?: "").trim().lowercase()
                    for (m in localModels) if (t.isEmpty() || m.lowercase().contains(t)) shown.add(m)
                    (lv.adapter as android.widget.BaseAdapter).notifyDataSetChanged()
                    if (shown.isNotEmpty()) lv.setSelection(0)
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
            for (m in localModels) shown.add(m)
            val wrap = LinearLayout(this)
            wrap.orientation = LinearLayout.VERTICAL
            val slp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            slp.setMargins(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8))
            wrap.addView(search, slp)
            wrap.addView(lv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            val ad = AlertDialog.Builder(this)
                .setTitle("Allowed models (" + localModels.size + ")")
                .setView(wrap)
                .setPositiveButton("Save") { _, _ ->
                    allowedSel.clear(); allowedSel.addAll(sel)
                    status.text = if (allowedSel.isEmpty()) "All models allowed"
                    else allowedSel.size.toString() + " models allowed"
                    status.setTextColor(Ui.DIM)
                }
                .setNeutralButton("Allow all") { _, _ ->
                    allowedSel.clear()
                    status.text = "All models allowed"
                    status.setTextColor(Ui.DIM)
                }
                .setNegativeButton("Cancel", null)
                .create()
            ad.show()
            Dialogs.beautify(ad)
            ad.window?.setLayout((resources.displayMetrics.widthPixels * 0.85f).toInt(),
                (resources.displayMetrics.heightPixels * 0.72f).toInt())
        }

        val dlg = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add provider" else "Edit provider")
            .setView(scroll)
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.show()
        Dialogs.beautify(dlg)
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = nameEt.text.toString().trim()
            val url = urlEt.text.toString().trim()
            if (name.isEmpty() || url.isEmpty()) {
                status.text = "Name and base URL are required"
                status.setTextColor(Ui.ERROR)
                return@setOnClickListener
            }
            if (!isValidBaseUrl(url)) {
                status.text = "Enter a valid base URL (http:// or https://…)"
                status.setTextColor(Ui.ERROR)
                return@setOnClickListener
            }
            if (isCleartextBlocked(url)) { status.text = "HTTP is only allowed for 127.0.0.1 / localhost — remote providers need https://"; status.setTextColor(Ui.ERROR); return@setOnClickListener }
            // v0.6.0: duplicate base URLs are rejected (same provider added
            // twice used to be silently allowed).
            val dupe = Store.providers.any { it !== existing && normUrl(it.baseUrl) == normUrl(url) }
            if (dupe) {
                status.text = "A provider with this base URL already exists"
                status.setTextColor(Ui.ERROR)
                return@setOnClickListener
            }
            fun doSave() {
                val headers = parseHeaders(headersEt.text.toString())
                if (existing == null) {
                    val np = Provider(UUID.randomUUID().toString(), name, url,
                        keyEt.text.toString(), ArrayList(localModels), enabledCb.isChecked, HashSet(allowedSel),
                        LinkedHashMap(headers), agentSel)
                    val labels = HashMap<String, String?>()
                    for (line in extraEt.text.toString().split("\n")) {
                        val (k, l) = parseKeyLine(line)
                        if (k.isNotEmpty() && !np.keys.contains(k)) np.keys.add(k)
                        if (k.isNotEmpty()) labels[k] = l
                    }
                    np.syncKeyUsage()
                    for (i in np.keys.indices) np.keyLabels[i] = labels[np.keys[i]]
                    Store.providers.add(np)
                } else {
                    existing.name = name
                    existing.baseUrl = url
                    // v1.2.0: rebuild the key list — field 1 + the extra
                    // lines. Per-key usage counters follow their key when a
                    // key is added or removed, so quotas survive an edit.
                    val oldUsage = HashMap<String, Pair<Int, String>>()
                    val oldLabels = HashMap<String, String?>()
                    for (i in existing.keys.indices) {
                        oldUsage[existing.keys[i]] = Pair(existing.keyUsed.getOrNull(i) ?: 0,
                            existing.keyDay.getOrNull(i) ?: "")
                        oldLabels[existing.keys[i]] = existing.keyLabels.getOrNull(i)
                    }
                    val newKeys = ArrayList<String>()
                    val newLabels = ArrayList<String?>()
                    val k1 = keyEt.text.toString()
                    if (k1.isNotEmpty()) { newKeys.add(k1); newLabels.add(oldLabels[k1]) }
                    for (line in extraEt.text.toString().split("\n")) {
                        val (k, l) = parseKeyLine(line)
                        if (k.isNotEmpty() && !newKeys.contains(k)) {
                            newKeys.add(k); newLabels.add(l ?: oldLabels[k])
                        }
                    }
                    if (newKeys.isEmpty()) { newKeys.add(""); newLabels.add(null) }
                    existing.keys.clear()
                    existing.keys.addAll(newKeys)
                    existing.keyLabels.clear()
                    existing.keyLabels.addAll(newLabels)
                    existing.syncKeyUsage()
                    for (i in existing.keys.indices) {
                        val u = oldUsage[existing.keys[i]]
                        if (u != null) { existing.keyUsed[i] = u.first; existing.keyDay[i] = u.second }
                    }
                    existing.enabled = enabledCb.isChecked
                    existing.models.clear()
                    existing.models.addAll(localModels)
                    existing.allowed.clear()
                    existing.allowed.addAll(allowedSel)
                    existing.customHeaders.clear()
                    existing.customHeaders.putAll(headers)
                    existing.agentMode = agentSel
                }
                Store.save()
                refresh()
                if (headers.isNotEmpty()) {
                    status.text = headers.size.toString() + " custom header(s) saved"
                    status.setTextColor(Ui.DIM)
                }
                dlg.dismiss()
                Ui.toast(this, if (headers.isNotEmpty()) "Saved (" + headers.size + " custom header(s))" else "Saved")
            }
            if (lastTestFailed) {
                Dialogs.confirm(this, "Test failed",
                    "The last test failed. Save the provider anyway?", "Save anyway") { doSave() }
            } else if (!fetchedOrTested) {
                Dialogs.confirm(this, "Not tested",
                    "No Fetch models or Test was run for this provider. Save it anyway?", "Save anyway") { doSave() }
            } else {
                doSave()
            }
        }
    }

    /** v1.0.0: import provider keys from a FreeLLMAPI export — paste the JSON
     *  or pick the exported file. Rows are matched against our built-in
     *  catalog when only a platform id is present. */
    private fun importKeysDialog() {
        val items = arrayOf("Choose an exported file", "Paste JSON")
        AlertDialog.Builder(this)
            .setTitle("Import keys from FreeLLMAPI")
            .setItems(items) { _, which ->
                if (which == 0) {
                    val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
                    i.addCategory(Intent.CATEGORY_OPENABLE)
                    i.type = "*/*"
                    startActivityForResult(i, 51)
                } else Dialogs.input(this, "Paste the FreeLLMAPI export JSON", "") { t ->
                    importKeys(t)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun importKeys(text: String) {
        val found = KeyImport.parse(text)
        if (found.isEmpty()) {
            Ui.toast(this, "No keys found in that export")
            return
        }
        var added = 0
        var skipped = 0
        for (p in found) {
            val dup = Store.providers.any {
                it.name == p.name && normUrl(it.baseUrl) == normUrl(p.baseUrl)
            }
            if (dup) { skipped++; continue }
            Store.providers.add(p)
            added++
        }
        Store.save()
        refresh()
        Ui.toast(this, "Imported " + added + " keys" +
            (if (skipped > 0) ", " + skipped + " already added" else ""))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 51 && resultCode == RESULT_OK && data?.data != null) {
            try {
                val t = contentResolver.openInputStream(data.data!!)!!
                    .readBytes().toString(Charsets.UTF_8)
                importKeys(t)
            } catch (e: Exception) {
                Ui.toast(this, "Could not read the file: " + (e.message ?: ""))
            }
        }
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
        TraceLog.log("activity", "ProvidersActivity onResume")
        refresh()
    }
}
