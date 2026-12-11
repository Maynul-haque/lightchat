package bd.desertfox.lightchat

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** v1.0.0: the Routing screen, full FreeLLMAPI clone: six ordering strategies
 *  (priority chain, Thompson sampling, and the four score blends — balanced,
 *  fastest, reliable, smartest), the auto-failover switch, the per-provider
 *  daily quota and the drag-free priority chain with reorder arrows. */
class RoutingActivity : Activity() {
    private lateinit var listHost: LinearLayout
    // v1.4.2: combo-selector test results for this screen session, keyed
    // "providerId|model" — kept in memory only, never persisted. Reopening
    // the selector shows the last run's chips and ranking.
    private val comboTests = LinkedHashMap<String, Router.ComboResult>()
    private val comboDetails = HashMap<String, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.load(this)
        Ui.applyTheme(Store.settings.theme, this)   // v1.2.6 item 21: open in the saved palette
        Ui.markBuilt(this)
        normalizePriorities()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Ui.BG)
        setContentView(root)
        EdgeToEdge.fit(root)
        Ui.statusBar(this)
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 4))
        val back = Button(this)
        back.text = "←"
        back.setBackgroundResource(android.R.color.transparent)
        back.setTextColor(Ui.TEXT)
        back.textSize = 20f
        back.setPadding(0, 0, Ui.dp(this, 12), 0)
        back.setOnClickListener { finish() }
        bar.addView(back)
        val title = Ui.tv(this, "Routing", 18f, Ui.TEXT)
        title.typeface = Typeface.DEFAULT_BOLD
        bar.addView(title)
        root.addView(bar, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val scroll = ScrollView(this)
        listHost = LinearLayout(this)
        listHost.orientation = LinearLayout.VERTICAL
        val pad = Ui.dp(this, 16)
        listHost.setPadding(pad, pad / 2, pad, pad)
        scroll.addView(listHost, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        rebuild()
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
        if (::listHost.isInitialized) rebuild()
    }

    private fun normalizePriorities() {
        val sorted = Store.providers.sortedBy { it.priority }
        sorted.forEachIndexed { i, p -> p.priority = i }
    }

    private fun rebuild() {
        listHost.removeAllViews()

        listHost.addView(label("Ordering strategy", true))
        listHost.addView(label("How the auto chain picks its next provider.", true))
        val w = Store.settings.routingStrategy
        listHost.addView(stratCard("priority", "Priority order",
            "Your drag order below. The chain runs top to bottom."))
        listHost.addView(stratCard("thompson", "Thompson sampling",
            "Success-rate sampling — learns which providers actually answer."))
        listHost.addView(stratCard("balanced", "Balanced",
            "50% reliability · 25% speed · 25% intelligence."))
        listHost.addView(stratCard("fastest", "Fastest",
            "55% speed · 35% reliability · 10% intelligence."))
        listHost.addView(stratCard("reliable", "Reliable",
            "70% reliability · 15% speed · 15% intelligence."))
        listHost.addView(stratCard("smartest", "Smartest",
            "55% intelligence · 35% reliability · 10% speed."))
        listHost.addView(spacer())

        // v1.4.2: the ONE favourite-model combo, edited right here.
        listHost.addView(label("Favourite combo", true))
        listHost.addView(label("One ordered chain of favourite models. The picker's " +
            "\"Favourite combo\" tries them in order and never falls back outside it.", true))
        val combo = Store.settings.favouriteCombo
        if (combo.isEmpty()) {
            listHost.addView(label("No favourite models yet — add a few and pick " +
                "\"Favourite combo\" in the model picker.", true))
        } else {
            combo.forEachIndexed { i, e -> listHost.addView(comboRow(e, i, combo.size)) }
        }
        listHost.addView(addModelsBtn())
        listHost.addView(spacer())

        listHost.addView(toggleRow("Auto failover",
            if (Store.settings.autoFailover)
                "ON — busy or limited providers are skipped automatically"
            else "OFF — only the picked provider is tried") {
            Store.settings.autoFailover = !Store.settings.autoFailover
            Store.save(); rebuild()
        })
        listHost.addView(spacer())

        val running = LanServer.isRunning()
        listHost.addView(toggleRow("LAN server",
            (if (running) "Running — http://" + LanServer.lanIp() + ":" +
                Store.settings.serverPort + "/v1" else "Stopped") +
                " — tap to open the Server tab") {
            startActivity(Intent(this, ServerActivity::class.java))
        })
        listHost.addView(spacer())

        listHost.addView(label("Provider chain", true))
        listHost.addView(label("Tap the name to switch a provider in or out of the " +
            "auto chain. Arrows reorder by priority.", true))
        val sorted = Store.providers.sortedBy { it.priority }
        sorted.forEachIndexed { i, p ->
            listHost.addView(providerRow(p, i, sorted.size, sorted))
        }
        listHost.addView(spacer())
    }

    private fun stratCard(key: String, title: String, sub: String): LinearLayout {
        val active = Store.settings.routingStrategy == key
        val row = LinearLayout(this)
        row.orientation = LinearLayout.VERTICAL
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10))
        row.background = Ui.round(if (active) 0xFF123527.toInt() else Ui.SURFACE, 12f)
        val t = Ui.tv(this, title, 15f, if (active) Ui.ACCENT else Ui.TEXT)
        t.typeface = Typeface.DEFAULT_BOLD
        row.addView(t)
        row.addView(Ui.tv(this, sub, 12f, Ui.DIM))
        row.setOnClickListener {
            Store.settings.routingStrategy = key
            Store.save()
            rebuild()
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(this, 6)
        row.layoutParams = lp
        return row
    }

    private fun providerRow(p: Provider, index: Int, count: Int, sorted: List<Provider>): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = android.view.Gravity.CENTER_VERTICAL
        row.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8))
        row.background = Ui.round(Ui.SURFACE, 10f)
        val name = Ui.tv(this,
            p.name + (if (p.enabled) "" else "   (out of chain)"),
            15f, if (p.enabled) Ui.TEXT else Ui.DIM)
        name.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        name.setOnClickListener {
            p.enabled = !p.enabled
            Store.save()
            rebuild()
        }
        row.addView(name)
        val quota = Ui.tv(this,
            // v1.2.0: per-key limits stack — show the pooled total.
            if (p.dailyLimit > 0) "today " + p.dailyUsed + "/" + (p.dailyLimit * Math.max(1, p.keys.size)) +
                (if (p.keys.size > 1) " · " + p.keys.size + " keys" else "") else "quota off",
            12f, Ui.DIM)
        quota.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0)
        quota.setOnClickListener { editQuota(p) }
        row.addView(quota)
        if (index > 0) row.addView(arrowBtn("↑") {
            val prev = sorted[index - 1]
            val t = p.priority; p.priority = prev.priority; prev.priority = t
            Store.save(); rebuild()
        })
        if (index < count - 1) row.addView(arrowBtn("↓") {
            val next = sorted[index + 1]
            val t = p.priority; p.priority = next.priority; next.priority = t
            Store.save(); rebuild()
        })
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(this, 6)
        row.layoutParams = lp
        return row
    }

    private fun editQuota(p: Provider) {
        val input = EditText(this)
        input.setText(p.dailyLimit.toString())
        input.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        AlertDialog.Builder(this)
            .setTitle(p.name + " daily limit")
            .setMessage("Free requests per day (UTC). 0 = no quota tracking.")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                p.dailyLimit = input.text.toString().toIntOrNull() ?: 0
                if (p.dailyLimit < 0) p.dailyLimit = 0
                Store.save()
                rebuild()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- v1.4.2: the favourite-combo section ----

    /** One combo entry: model id, provider name under it (dim). Unavailable
     *  entries (provider deleted, or the model left its fetched list) show
     *  dimmed with a suffix — never silently dropped; the runtime skips them
     *  and the user decides. Every change saves immediately. */
    private fun comboRow(e: ComboEntry, index: Int, count: Int): LinearLayout {
        val p = Store.providers.firstOrNull { it.id == e.p }
        val unavailable = p == null || !p.models.contains(e.m)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = android.view.Gravity.CENTER_VERTICAL
        row.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8))
        row.background = Ui.round(Ui.SURFACE, 10f)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.addView(Ui.tv(this, e.m + (if (unavailable) "  · unavailable" else ""),
            15f, if (unavailable) Ui.DIM else Ui.TEXT))
        box.addView(Ui.tv(this, p?.name ?: "provider deleted", 12f, Ui.DIM))
        row.addView(box, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (index > 0) row.addView(arrowBtn("↑") {
            val list = Store.settings.favouriteCombo
            val tmp = list[index]; list[index] = list[index - 1]; list[index - 1] = tmp
            Store.save(); rebuild()
        })
        if (index < count - 1) row.addView(arrowBtn("↓") {
            val list = Store.settings.favouriteCombo
            val tmp = list[index]; list[index] = list[index + 1]; list[index + 1] = tmp
            Store.save(); rebuild()
        })
        row.addView(arrowBtn("✕") {
            Store.settings.favouriteCombo.removeAt(index)
            Store.save(); rebuild()
        })
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(this, 6)
        row.layoutParams = lp
        return row
    }

    private fun addModelsBtn(): Button {
        val b = Button(this)
        b.text = "Add models"
        b.textSize = 14f
        b.setTextColor(Ui.TEXT)
        b.background = Ui.round(Ui.SURFACE, 10f)
        b.isAllCaps = false
        b.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10))
        b.setOnClickListener { openComboSelector() }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(this, 6)
        b.layoutParams = lp
        return b
    }

    /** The combo model selector: ALL enabled providers' models (Allowed is
     *  deliberately ignored here — that is the point), the Allow-models
     *  popup's cross-provider sibling: search box + Test all pinned at the
     *  top, near-full-height dialog. Tapping a row toggles the entry in the
     *  combo immediately (12-entry cap, duplicate pairs refused). */
    private fun openComboSelector() {
        class Item(val p: Provider, val m: String)
        val all = ArrayList<Item>()
        for (p in Store.providers) {
            if (!p.enabled) continue
            for (m in p.models) all.add(Item(p, m))
        }
        val keyOf = { it: Item -> it.p.id + "|" + it.m }
        var ranked: List<Item> = emptyList()
        val ranks = HashMap<String, Int>()
        fun reRank() {
            val triples = all.mapIndexed { i, it -> Triple(keyOf(it), comboTests[keyOf(it)], i) }
            val keys = Router.comboRank(triples)
            ranked = keys.mapNotNull { k -> all.firstOrNull { keyOf(it) == k } }
            ranks.clear()
            ranked.forEachIndexed { i, it -> ranks[keyOf(it)] = i + 1 }
        }
        reRank()
        var shown: List<Item> = ranked
        var query = ""
        var running = false
        var stopReq = false

        val lv = android.widget.ListView(this)
        lv.divider = null
        lv.adapter = object : android.widget.BaseAdapter() {
            override fun getCount(): Int = shown.size
            override fun getItem(pos: Int): Item = shown[pos]
            override fun getItemId(pos: Int): Long = pos.toLong()
            override fun getViewTypeCount(): Int = 1
            override fun getItemViewType(position: Int): Int = 0
            override fun getView(pos: Int, cv: android.view.View?, parent: ViewGroup): android.view.View {
                val item = shown[pos]
                val k = keyOf(item)
                val row = cv as? LinearLayout ?: LinearLayout(this@RoutingActivity)
                row.removeAllViews()
                row.orientation = LinearLayout.HORIZONTAL
                row.gravity = android.view.Gravity.CENTER_VERTICAL
                row.setPadding(Ui.dp(this@RoutingActivity, 4), Ui.dp(this@RoutingActivity, 6),
                    Ui.dp(this@RoutingActivity, 4), Ui.dp(this@RoutingActivity, 6))
                val cb = android.widget.CheckBox(this@RoutingActivity)
                fun inCombo() = Store.settings.favouriteCombo.any { x -> x.p == item.p.id && x.m == item.m }
                cb.isChecked = inCombo()
                row.addView(cb, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val box = LinearLayout(this@RoutingActivity)
                box.orientation = LinearLayout.VERTICAL
                box.addView(Ui.tv(this@RoutingActivity, item.m, 14f, Ui.TEXT))
                box.addView(Ui.tv(this@RoutingActivity, item.p.name, 12f, Ui.DIM))
                row.addView(box, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val r = comboTests[k]
                if (r != null) {
                    val label = when {
                        r.ok && !r.rateLimited ->
                            "Ready · " + String.format(java.util.Locale.US, "%.1fs", r.ms / 1000.0)
                        r.ok -> "Ready · rate limited"
                        else -> "Failed"
                    }
                    val chip = Ui.tv(this@RoutingActivity, label,
                        11f, if (r.ok) 0xFF7ED4A6.toInt() else Ui.ERROR)
                    chip.background = Ui.round(Ui.SURFACE, 6f)
                    chip.setPadding(Ui.dp(this@RoutingActivity, 8), Ui.dp(this@RoutingActivity, 2),
                        Ui.dp(this@RoutingActivity, 8), Ui.dp(this@RoutingActivity, 2))
                    if (!r.ok) chip.maxLines = 1
                    row.addView(chip, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = Ui.dp(this@RoutingActivity, 8)
                    })
                    if (r.ok) {
                        val rank = Ui.tv(this@RoutingActivity, "#" + (ranks[k] ?: 0), 11f, Ui.DIM)
                        rank.setPadding(Ui.dp(this@RoutingActivity, 6), 0, 0, 0)
                        row.addView(rank, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                    }
                }
                row.setOnClickListener {
                    if (inCombo()) {
                        Store.settings.favouriteCombo.removeAll { x -> x.p == item.p.id && x.m == item.m }
                        Store.save()
                        cb.isChecked = false
                    } else {
                        if (!Router.comboAdd(Store.settings.favouriteCombo, item.p.id, item.m)) {
                            Ui.toast(this@RoutingActivity,
                                if (Store.settings.favouriteCombo.size >= 12) "The combo is full — 12 entries max"
                                else "Already in the combo")
                        } else {
                            Store.save()
                            cb.isChecked = true
                        }
                    }
                }
                return row
            }
        }

        fun refilter() {
            val t = query.trim().lowercase()
            // Filtering preserves the current ranking order.
            shown = ranked.filter {
                t.isEmpty() || it.m.lowercase().contains(t) || it.p.name.lowercase().contains(t)
            }
            (lv.adapter as android.widget.BaseAdapter).notifyDataSetChanged()
        }
        refilter()

        val testAllBtn = Button(this)
        testAllBtn.text = "Test all (" + shown.size + ")"
        testAllBtn.textSize = 12f
        testAllBtn.setTextColor(Ui.TEXT)
        testAllBtn.background = Ui.round(Ui.SURFACE, 10f)
        testAllBtn.isAllCaps = false
        testAllBtn.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8))
        val prog = Ui.tv(this, "", 12f, Ui.DIM)
        val testRow = LinearLayout(this)
        testRow.orientation = LinearLayout.HORIZONTAL
        testRow.gravity = android.view.Gravity.CENTER_VERTICAL
        testRow.addView(testAllBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = Ui.dp(this@RoutingActivity, 10)
        })
        testRow.addView(prog, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        testAllBtn.setOnClickListener {
            // While a run is active the button stops it after the current
            // model; results already gathered stay.
            if (running) { stopReq = true; return@setOnClickListener }
            val queue = ArrayList(shown)
            if (queue.isEmpty()) { prog.text = "Nothing shown to test"; return@setOnClickListener }
            fun go() {
                running = true; stopReq = false
                testAllBtn.text = "Stop"
                var done = 0; var ready = 0; var failed = 0
                Thread {
                    for (item in queue) {
                        if (stopReq) break
                        val k = keyOf(item)
                        val t0 = System.currentTimeMillis()
                        val r = ChatClient.testProvider(item.p, item.m)
                        val ms = System.currentTimeMillis() - t0
                        comboTests[k] = Router.ComboResult(r.ok, r.ok && r.detail.contains("rate limited"), ms)
                        if (!r.ok) comboDetails[k] = r.detail
                        done++
                        if (r.ok) ready++ else failed++
                        runOnUiThread {
                            reRank(); refilter()
                            prog.text = done.toString() + "/" + queue.size + " — " + ready + " ready" +
                                (if (failed > 0) ", " + failed + " failed" else "")
                        }
                    }
                    runOnUiThread {
                        running = false; stopReq = false
                        testAllBtn.text = "Test all (" + shown.size + ")"
                        prog.text = "Test done: " + ready + " ready, " + failed + " failed"
                        reRank(); refilter()
                        Store.log("combo test all: " + ready + " ready, " + failed + " failed")
                    }
                }.start()
            }
            // Each test is a real request that can spend quota — confirm a
            // big run once, naming the count.
            if (queue.size > 30)
                Dialogs.confirm(this, "Test all (" + queue.size + ")",
                    "Testing " + queue.size + " models sends one real request each and can spend quota. Run it?",
                    "Test all") { go() }
            else go()
        }

        val search = EditText(this)
        search.hint = "Search model or provider…"
        search.setHintTextColor(Ui.DIM)
        search.setTextColor(Ui.TEXT)
        search.textSize = 14f
        search.background = Ui.round(Ui.INPUT_BG, 10f)
        search.isSingleLine = true
        search.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10))
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                query = s?.toString() ?: ""
                refilter()
                if (shown.isNotEmpty()) lv.setSelection(0)
                if (!running) testAllBtn.text = "Test all (" + shown.size + ")"
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL
        val slp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        slp.setMargins(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8))
        wrap.addView(search, slp)
        val tlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        tlp.setMargins(Ui.dp(this, 12), 0, Ui.dp(this, 12), Ui.dp(this, 6))
        wrap.addView(testRow, tlp)
        wrap.addView(lv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val dlg = AlertDialog.Builder(this)
            .setTitle("Favourite combo models")
            .setView(wrap)
            .setPositiveButton("Done", null)
            .create()
        dlg.show()
        Dialogs.beautify(dlg)
        dlg.window?.setLayout((resources.displayMetrics.widthPixels * 0.88f).toInt(),
            (resources.displayMetrics.heightPixels * 0.90f).toInt())
    }

    private fun arrowBtn(glyph: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = glyph
        b.textSize = 14f
        b.setPadding(0, 0, 0, 0)
        b.minimumWidth = Ui.dp(this, 40)
        b.background = Ui.round(Ui.BG, 8f)
        b.setTextColor(Ui.TEXT)
        b.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 34))
        lp.setMargins(Ui.dp(this, 4), 0, 0, 0)
        b.layoutParams = lp
        return b
    }

    private fun toggleRow(title: String, sub: String, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.VERTICAL
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10))
        row.background = Ui.round(Ui.SURFACE, 10f)
        row.setOnClickListener { onClick() }
        val t = Ui.tv(this, title, 15f, Ui.TEXT)
        t.typeface = Typeface.DEFAULT_BOLD
        row.addView(t)
        row.addView(Ui.tv(this, sub, 12f, Ui.DIM))
        return row
    }

    private fun label(text: String, dim: Boolean = false): TextView =
        Ui.tv(this, text, if (dim) 12f else 15f, if (dim) Ui.DIM else Ui.TEXT)

    private fun spacer(): View = View(this).also {
        it.layoutParams = LinearLayout.LayoutParams(1, Ui.dp(this, 10))
    }
}
