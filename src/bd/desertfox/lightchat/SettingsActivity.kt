package bd.desertfox.lightchat

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** v1.0.0: the Settings tab, full FreeLLMAPI clone: appearance (dark / light /
 *  system), chat defaults, the catalog sync row (manual + monthly auto from
 *  freellmapi.co), one-tap backup export / import, about, and the danger zone. */
class SettingsActivity : Activity() {

    private lateinit var sysEt: EditText
    private lateinit var defaultBtn: Button
    private lateinit var catalogLine: TextView

    private val reqExport = 41
    private val reqImport = 42

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TraceLog.init(this)
        TraceLog.log("activity", "SettingsActivity onCreate")
        Store.load(this)
        Ui.applyTheme(Store.settings.theme, this)   // v1.2.6 item 21: open in the saved palette
        Ui.markBuilt(this)
        buildUi()
    }

    private var host: LinearLayout? = null

    // v1.3.7 item 40: collapsible sections — tap a header to fold/unfold its
    // rows. Collapse state lives for this screen's lifetime; every section
    // starts open.
    private val collapsed = LinkedHashSet<String>()
    private var cur: LinearLayout? = null

    /** Add to the open section's container (or the root before the first). */
    private fun add(v: android.view.View, lp: ViewGroup.LayoutParams? = null) {
        val c = cur ?: host ?: return
        if (lp != null) c.addView(v, lp) else c.addView(v)
    }

    private fun section(text: String) {
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.background = Ui.round(Ui.SURFACE, 10f)
        head.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10))
        val chevron = Ui.tv(this, if (text in collapsed) "\u25B8" else "\u25BE", 14f, Ui.DIM)
        head.addView(chevron)
        head.addView(Ui.tv(this, " ", 13f, Ui.DIM))
        val t = Ui.tv(this, text, 13f, Ui.TEXT)
        t.typeface = Typeface.DEFAULT_BOLD
        t.isAllCaps = true
        head.addView(t)
        val hlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        hlp.topMargin = Ui.dp(this, 14)
        host!!.addView(head, hlp)
        val cont = LinearLayout(this)
        cont.orientation = LinearLayout.VERTICAL
        cont.setPadding(0, Ui.dp(this, 6), 0, 0)
        cont.visibility = if (text in collapsed) android.view.View.GONE else android.view.View.VISIBLE
        host!!.addView(cont, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        head.setOnClickListener {
            if (cont.visibility == android.view.View.GONE) {
                cont.visibility = android.view.View.VISIBLE; chevron.text = "\u25BE"; collapsed.remove(text)
            } else {
                cont.visibility = android.view.View.GONE; chevron.text = "\u25B8"; collapsed.add(text)
            }
        }
        cur = cont
    }

    private fun buildUi() {
        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Ui.BG)
        setContentView(scroll)
        EdgeToEdge.fit(scroll)
        Ui.statusBar(this)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 24))
        scroll.addView(root, android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        host = root

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        val back = Ui.tv(this, "←", 20f, Ui.TEXT)
        back.setPadding(0, 0, Ui.dp(this, 14), 0)
        back.setOnClickListener { finish() }
        bar.addView(back)
        val title = Ui.tv(this, "Settings", 18f, Ui.TEXT)
        title.typeface = Typeface.DEFAULT_BOLD
        bar.addView(title)
        add(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        section("Appearance")
        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        themeChip(chips, "Dark", "dark")
        themeChip(chips, "Light", "light")
        themeChip(chips, "System", "system")
        add(chips)

        // v1.3.7 item 42: the Material look as a second visual style.
        val styleRow = LinearLayout(this)
        styleRow.orientation = LinearLayout.HORIZONTAL
        styleChip(styleRow, "Classic", "classic")
        styleChip(styleRow, "Material", "material")
        add(styleRow)

        section("Chat")
        section("System prompt")
        sysEt = EditText(this)
        sysEt.setText(Store.settings.systemPrompt)
        sysEt.setTextColor(Ui.TEXT)
        sysEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        sysEt.background = Ui.round(Ui.INPUT_BG, 10f)
        sysEt.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11))
        sysEt.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        sysEt.minLines = 3
        sysEt.gravity = Gravity.TOP
        add(sysEt, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val save = Button(this)
        save.text = "Save system prompt"
        save.textSize = 13f
        save.setTextColor(Ui.ACCENT_TEXT)
        save.background = Ui.round(Ui.ACCENT, 10f)
        save.isAllCaps = false
        save.setOnClickListener {
            Store.settings.systemPrompt = sysEt.text.toString()
            Store.save()
            Ui.toast(this, "Saved")
        }
        val slp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        slp.topMargin = Ui.dp(this, 8)
        add(save, slp)

        section("Default provider / model")
        defaultBtn = Button(this)
        defaultBtn.textSize = 14f
        defaultBtn.setTextColor(Ui.TEXT)
        defaultBtn.background = Ui.round(Ui.SURFACE, 10f)
        defaultBtn.isAllCaps = false
        defaultBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        defaultBtn.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12))
        defaultBtn.setOnClickListener {
            Dialogs.modelPicker(this, Store.settings.defaultModel, { p, m ->
                Store.settings.defaultProviderId = p.id
                Store.settings.defaultModel = m
                Store.settings.lastUsedModel = m
                Store.save()
                refreshDefault()
            }) {
                Store.settings.defaultModel = Router.AUTO
                Store.settings.lastUsedModel = Router.AUTO
                Store.save()
                refreshDefault()
            }
        }
        add(defaultBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        section("Catalog")
        catalogLine = Ui.tv(this, "", 13f, Ui.TEXT)
        add(catalogLine)
        add(rowBtn("Sync catalog from FreeLLMAPI") {
            Ui.toast(this, "Syncing…")
            Thread {
                val msg = CatalogSync.sync(this@SettingsActivity)
                runOnUiThread {
                    Ui.toast(this, msg)
                    if (!msg.startsWith("Sync failed")) {
                        Store.settings.catalogSyncedAt = System.currentTimeMillis()
                        Store.save()
                        refreshCatalog()
                    }
                }
            }.start()
        })
        val qualities = arrayOf("original", "high", "balanced", "small")
        fun qualityLabel(v: String) = when (v) {
            "original" -> "Image quality: Original (no re-encode)"
            "high" -> "Image quality: High (2048px, 90%)"
            "balanced" -> "Image quality: Balanced (1568px, 85%)"
            else -> "Image quality: Small (1024px, 70%)"
        }
        val qBtn = rowBtnLike()
        qBtn.text = qualityLabel(Store.settings.imageQuality)
        qBtn.setOnClickListener {
            val i = (qualities.indexOf(Store.settings.imageQuality) + 1) % qualities.size
            Store.settings.imageQuality = qualities[i]
            Store.save()
            qBtn.text = qualityLabel(qualities[i])
        }
        add(qBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Wishlist item 34: the auto-compression budget, in characters. The
        // 80%-of-context-window rule the big agents use, emulated: the free
        // providers never expose the real window, so a character budget is
        // the honest approximation. 0 turns compression off entirely.
        var compBtn: Button? = null
        fun compLabel() = "Compression budget: " +
            (if (Store.settings.compBudgetChars == 0) "off"
             else Store.settings.compBudgetChars.toString() + " chars")
        compBtn = rowBtn(compLabel()) {
            keyDialog("Compression budget in characters (0 = off)",
                Store.settings.compBudgetChars.toString()) { v ->
                val n = v.toIntOrNull() ?: 0
                Store.settings.compBudgetChars = n.coerceIn(0, 200_000)
                Store.save()
                compBtn?.text = compLabel()
            }
        }
        add(compBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Tidy-up: power-user toggles grouped under Advanced.
        // v1.2.4 item 18: tool calling on/off.
        section("Advanced")
        val toolsBtn = Button(this)
        toolsBtn.textSize = 14f
        toolsBtn.setTextColor(Ui.TEXT)
        toolsBtn.background = Ui.round(Ui.SURFACE, 10f)
        toolsBtn.isAllCaps = false
        toolsBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        toolsBtn.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12))
        fun toolsLabel(): String = "Tool calling: " + (if (Store.settings.toolsOn) "ON" else "OFF")
        toolsBtn.text = toolsLabel()
        toolsBtn.setOnClickListener {
            Store.settings.toolsOn = !Store.settings.toolsOn
            Store.save()
            toolsBtn.text = toolsLabel()
            Ui.toast(this, if (Store.settings.toolsOn) "Tools on" else "Tools off")
        }
        val tlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        tlp.topMargin = Ui.dp(this, 6)
        add(toolsBtn, tlp)

        // v1.3.0 wishlist item 1: search providers, date filter, credentials.
        section("Search")
        val providers = arrayOf("auto", "ddg", "brave", "tavily", "serper", "exa")
        fun provLabel(v: String) = when (v) {
            "auto" -> "Search provider: Auto (keys first, then DuckDuckGo)"
            "ddg" -> "Search provider: DuckDuckGo"
            "brave" -> "Search provider: Brave (fallback DuckDuckGo)"
            "serper" -> "Search provider: Serper.dev (fallback DuckDuckGo)"
            "exa" -> "Search provider: Exa (fallback DuckDuckGo)"
            else -> "Search provider: Tavily (fallback DuckDuckGo)"
        }
        val provBtn = rowBtnLike()
        provBtn.text = provLabel(Store.settings.searchProvider)
        provBtn.setOnClickListener {
            val i = (providers.indexOf(Store.settings.searchProvider) + 1) % providers.size
            Store.settings.searchProvider = providers[i]
            Store.save()
            provBtn.text = provLabel(providers[i])
        }
        add(provBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val dateFilters = arrayOf("", "day", "week", "month", "year")
        fun dateLabel(v: String) = when (v) {
            "" -> "Results from: any time"
            "day" -> "Results from: last 24 hours"
            "week" -> "Results from: last week"
            "month" -> "Results from: last month"
            else -> "Results from: last year"
        }
        val dateBtn = rowBtnLike()
        dateBtn.text = dateLabel(Store.settings.searchDateFilter)
        dateBtn.setOnClickListener {
            val i = (dateFilters.indexOf(Store.settings.searchDateFilter) + 1) % dateFilters.size
            Store.settings.searchDateFilter = dateFilters[i]
            Store.save()
            dateBtn.text = dateLabel(dateFilters[i])
        }
        add(dateBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // v1.3.4: search speed. Credit saver (default) runs the enabled API
        // providers one at a time so a search spends only ONE provider's
        // quota; the parallel race is opt-in for speed at the cost of N
        // quotas per search.
        fun raceLabel(v: Boolean) = if (v)
            "Search speed: Fast (parallel race, uses every API's quota)"
        else
            "Search speed: Credit saver (one API at a time)"
        val raceBtn = rowBtnLike()
        raceBtn.text = raceLabel(Store.settings.searchParallelRace)
        raceBtn.setOnClickListener {
            Store.settings.searchParallelRace = !Store.settings.searchParallelRace
            Store.save()
            raceBtn.text = raceLabel(Store.settings.searchParallelRace)
        }
        add(raceBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Item 13: deep research — explicit opt-in, it uses more quota.
        fun deepLabel(on: Boolean) = if (on)
            "Deep research: on — every provider + source citations"
        else
            "Deep research: off (uses more quota)"
        val deepBtn = rowBtnLike()
        deepBtn.text = deepLabel(Store.settings.searchDeep)
        deepBtn.setOnClickListener {
            Store.settings.searchDeep = !Store.settings.searchDeep
            Store.save()
            deepBtn.text = deepLabel(Store.settings.searchDeep)
            if (Store.settings.searchDeep)
                Ui.toast(this, "Deep research runs every enabled API on each search — more quota used")
        }
        add(deepBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        fun keyLabel(set: Boolean, what: String) =
            what + if (set) ": saved" + (if (set) " \u2713" else "") else ": not set"
        fun offSuffix(on: Boolean) = if (on) "" else " (off)"
        // Wishlist item 36: a tickbox next to each API switches it off
        // without deleting the key; disabled providers are skipped entirely.
        fun tickRow(btn: Button, checked: Boolean, labelText: () -> String,
                    onToggle: (Boolean) -> Unit): android.view.View {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            val cb = android.widget.CheckBox(this)
            cb.isChecked = checked
            cb.setOnCheckedChangeListener { _, c -> onToggle(c); Store.save(); btn.text = labelText() }
            row.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(cb)
            return row
        }
        fun braveLabel() = keyLabel(Store.settings.searchBraveKey.isNotBlank(), "Brave API key") + offSuffix(Store.settings.searchBraveOn)
        val braveBtn = rowBtnLike()
        braveBtn.text = braveLabel()
        braveBtn.setOnClickListener {
            keyDialog("Brave Search API key", Store.settings.searchBraveKey) {
                Store.settings.searchBraveKey = it
                Store.save()
                braveBtn.text = braveLabel()
            }
        }
        add(tickRow(braveBtn, Store.settings.searchBraveOn, { braveLabel() }) { c -> Store.settings.searchBraveOn = c },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fun tavilyLabel() = keyLabel(Store.settings.searchTavilyKey.isNotBlank(), "Tavily API key") + offSuffix(Store.settings.searchTavilyOn)
        val tavilyBtn = rowBtnLike()
        tavilyBtn.text = tavilyLabel()
        tavilyBtn.setOnClickListener {
            keyDialog("Tavily API key", Store.settings.searchTavilyKey) {
                Store.settings.searchTavilyKey = it
                Store.save()
                tavilyBtn.text = tavilyLabel()
            }
        }
        add(tickRow(tavilyBtn, Store.settings.searchTavilyOn, { tavilyLabel() }) { c -> Store.settings.searchTavilyOn = c },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fun serperLabel() = keyLabel(Store.settings.searchSerperKey.isNotBlank(), "Serper.dev API key") + offSuffix(Store.settings.searchSerperOn)
        val serperBtn = rowBtnLike()
        serperBtn.text = serperLabel()
        serperBtn.setOnClickListener {
            keyDialog("Serper.dev API key", Store.settings.searchSerperKey) {
                Store.settings.searchSerperKey = it
                Store.save()
                serperBtn.text = serperLabel()
            }
        }
        add(tickRow(serperBtn, Store.settings.searchSerperOn, { serperLabel() }) { c -> Store.settings.searchSerperOn = c },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fun exaLabel() = keyLabel(Store.settings.searchExaKey.isNotBlank(), "Exa API key") + offSuffix(Store.settings.searchExaOn)
        val exaBtn = rowBtnLike()
        exaBtn.text = exaLabel()
        exaBtn.setOnClickListener {
            keyDialog("Exa API key", Store.settings.searchExaKey) {
                Store.settings.searchExaKey = it
                Store.save()
                exaBtn.text = exaLabel()
            }
        }
        add(tickRow(exaBtn, Store.settings.searchExaOn, { exaLabel() }) { c -> Store.settings.searchExaOn = c },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // v1.3.0 wishlist item 7: image compression choice.
        section("Images")
        section("Backup")
        add(rowBtn("Export everything to a file") {
            val name = "lightchat-backup-" +
                SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()) + ".json"
            val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "application/json"
            i.putExtra(Intent.EXTRA_TITLE, name)
            startActivityForResult(i, reqExport)
        })
        add(rowBtn("Import a backup file") {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "*/*"
            startActivityForResult(i, reqImport)
        })

        // Tidy-up: the sidebar keeps chats, folders, search and new-chat
        // only - these screens open from Settings now.
        section("Screens")
        for (pair in arrayOf(
            // v1.3.11 items 51+53: Logs lives in the sidebar (item 38), and
            // Providers + Analytics moved to the sidebar's bottom corner —
            // Screens keeps the rest.
            "Routing" to RoutingActivity::class.java,
            "Memory (MemKit)" to MemoryActivity::class.java)) {
            val cls = pair.second
            add(rowBtn("Open " + pair.first) {
                startActivity(Intent(this, cls))
            })
        }

        section("About")
        add(Ui.tv(this, "LightChat " + BuildInfo.VERSION_NAME, 14f, Ui.TEXT))
        add(Ui.tv(this, "bd.desertfox.lightchat", 12f, Ui.DIM))

        section("Danger zone")
        val dz = Button(this)
        dz.text = "Delete everything"
        dz.textSize = 14f
        dz.setTextColor(Ui.ERROR)
        dz.background = Ui.round(Ui.SURFACE, 10f)
        dz.isAllCaps = false
        dz.setOnClickListener {
            Dialogs.confirm(this, "Delete everything",
                "Deletes every provider key, chat and setting on this device. " +
                    "Export a backup first if you might want them back.", "Delete") {
                for (f in listOf("config.json", "chats.json", "catalog.json"))
                    try { File(filesDir, f).delete() } catch (e: Exception) {}
                Store.settings = Settings("You are a helpful assistant.", "", "")
                Store.reload(this)
                sysEt.setText(Store.settings.systemPrompt)
                refreshDefault()
                refreshCatalog()
                Ui.toast(this, "Deleted. Fresh start.")
            }
        }
        add(dz, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        refreshDefault()
        refreshCatalog()
    }

    private fun themeChip(row: LinearLayout, label: String, value: String) {
        val b = Button(this)
        b.text = label
        b.textSize = 13f
        b.isAllCaps = false
        val active = Store.settings.theme == value
        b.setTextColor(if (active) Ui.ACCENT_TEXT else Ui.TEXT)
        b.background = Ui.round(if (active) Ui.ACCENT else Ui.SURFACE, 20f)
        b.setOnClickListener {
            if (Store.settings.theme != value) {
                Store.settings.theme = value
                Store.save()
                Ui.applyTheme(value, this)
                recreate()
            }
        }
        row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also {
            it.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0)
        })
    }

    /** v1.3.7 item 42: the same chip picker, for the visual style. */
    private fun styleChip(row: LinearLayout, label: String, value: String) {
        val b = Button(this)
        b.text = label
        b.textSize = 13f
        b.isAllCaps = false
        val active = Store.settings.themeStyle == value
        b.setTextColor(if (active) Ui.ACCENT_TEXT else Ui.TEXT)
        b.background = Ui.round(if (active) Ui.ACCENT else Ui.SURFACE, 20f)
        b.setOnClickListener {
            if (Store.settings.themeStyle != value) {
                Store.settings.themeStyle = value
                Store.save()
                Ui.applyTheme(Store.settings.theme, this)
                recreate()
            }
        }
        row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also {
            it.setMargins(Ui.dp(this, 3), 0, Ui.dp(this, 3), 0)
        })
    }

    private fun rowBtnLike(): Button {
        val b = Button(this)
        b.textSize = 14f
        b.setTextColor(Ui.TEXT)
        b.background = Ui.round(Ui.SURFACE, 10f)
        b.isAllCaps = false
        b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        b.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12))
        return b
    }

    /** One free-text entry dialog for a key or URL; empty input clears it. */
    private fun keyDialog(title: String, current: String, onSave: (String) -> Unit) {
        val et = EditText(this)
        et.hint = "paste here — leave empty to clear"
        et.setText(current)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(et)
            .setPositiveButton("Save") { _, _ -> onSave(et.text.toString().trim()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun rowBtn(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.textSize = 14f
        b.setTextColor(Ui.TEXT)
        b.background = Ui.round(Ui.SURFACE, 10f)
        b.isAllCaps = false
        b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        b.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12))
        b.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(this, 6)
        b.layoutParams = lp
        return b
    }

    private fun refreshCatalog() {
        val c = CatalogSync.load(this)
        catalogLine.text = if (c == null) "No catalog synced yet"
        else "Catalog v" + c.version + " · " + c.modelCount + " models · " +
            c.platformCount + " providers"
    }

    private fun refreshDefault() {
        val p = Store.defaultProvider()
        val model = Store.settings.defaultModel
        if (model == Router.AUTO) {
            defaultBtn.text = "Auto (" + Store.settings.routingStrategy + " routing)"
            return
        }
        defaultBtn.text = (p?.name ?: "No default") +
            (if (model.isNotBlank()) " / " + model else " / (no model)")
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        if (requestCode == reqExport) {
            // P0-2: the backup file carries every provider API key in plain form.
            // Never write it without an explicit confirmation tap.
            android.app.AlertDialog.Builder(this)
                .setTitle("Export backup")
                .setMessage("The backup file contains your provider API keys in plain text. " +
                    "Anyone who gets the file can use your keys. Export anyway?")
                .setPositiveButton("Export") { _, _ ->
                    try {
                        contentResolver.openOutputStream(uri)!!.use {
                            it.write(Backup.build(this).toByteArray(Charsets.UTF_8))
                        }
                        Ui.toast(this, "Backup saved")
                    } catch (e: Exception) {
                        Ui.toast(this, "Export failed: " + (e.message ?: e.javaClass.simpleName))
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else if (requestCode == reqImport) {
            try {
                val text = contentResolver.openInputStream(uri)!!
                    .readBytes().toString(Charsets.UTF_8)
                val msg = Backup.restore(this, text)
                if (msg == null) Ui.toast(this, "Not a LightChat backup file")
                else {
                    Ui.toast(this, msg)
                    sysEt.setText(Store.settings.systemPrompt)
                    refreshDefault()
                    refreshCatalog()
                }
            } catch (e: Exception) {
                Ui.toast(this, "Import failed: " + (e.message ?: e.javaClass.simpleName))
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
    }

    override fun onPause() {
        super.onPause()
        // v0.6.0: system-prompt edits are saved on pause — leaving the
        // screen without tapping Save no longer loses them.
        if (::sysEt.isInitialized) {
            val t = sysEt.text.toString()
            if (t != Store.settings.systemPrompt) Store.settings.systemPrompt = t
        }
        Store.saveNow()
    }
}
