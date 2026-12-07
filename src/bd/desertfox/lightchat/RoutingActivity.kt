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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.load(this)
        Ui.applyTheme(Store.settings.theme, this)   // v1.2.6 item 21: open in the saved palette
        Ui.builtTheme = Store.settings.theme
        normalizePriorities()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Ui.BG)
        setContentView(root)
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
        if (Store.settings.theme != Ui.builtTheme) {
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
