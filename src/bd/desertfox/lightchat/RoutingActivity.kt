package bd.desertfox.lightchat

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** v0.9.0: the FreeLLMAPI routing screen, reimplemented for our own app:
 *  chain order by priority, the ordering strategy (fixed priority or Thompson
 *  sampling), the auto-failover switch, per-provider daily quota, and the LAN
 *  server toggle — the feature the original locks behind its paywall. */
class RoutingActivity : Activity() {
    private lateinit var listHost: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.load(this)
        normalizePriorities()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Ui.BG)
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.setBackgroundColor(Ui.SIDEBAR)
        bar.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10))
        val back = Button(this)
        back.text = "←"
        back.setBackgroundResource(android.R.color.transparent)
        back.setTextColor(Ui.TEXT)
        back.textSize = 18f
        back.setPadding(0, 0, Ui.dp(this, 12), 0)
        back.setOnClickListener { finish() }
        bar.addView(back)
        bar.addView(Ui.tv(this, "Routing", 18f, Ui.TEXT))
        root.addView(bar, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val scroll = ScrollView(this)
        listHost = LinearLayout(this)
        listHost.orientation = LinearLayout.VERTICAL
        val pad = Ui.dp(this, 12)
        listHost.setPadding(pad, pad, pad, pad)
        scroll.addView(listHost, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        rebuild()
    }

    override fun onResume() {
        super.onResume()
        rebuild()
    }

    private fun normalizePriorities() {
        val sorted = Store.providers.sortedBy { it.priority }
        sorted.forEachIndexed { i, p -> p.priority = i }
    }

    private fun rebuild() {
        listHost.removeAllViews()

        // strategy
        listHost.addView(label("Routing strategy", true))
        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        chips.addView(chip("Priority order", Store.settings.routingStrategy != "thompson") {
            Store.settings.routingStrategy = "priority"; Store.save(); rebuild()
        })
        chips.addView(chip("Thompson sampling", Store.settings.routingStrategy == "thompson") {
            Store.settings.routingStrategy = "thompson"; Store.save(); rebuild()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        listHost.addView(chips)
        listHost.addView(spacer())

        // auto failover
        listHost.addView(toggleRow("Auto failover",
            if (Store.settings.autoFailover)
                "ON — busy or limited providers are skipped automatically"
            else "OFF — only the picked provider is tried") {
            Store.settings.autoFailover = !Store.settings.autoFailover
            Store.save(); rebuild()
        })
        listHost.addView(spacer())

        // LAN server
        listHost.addView(label("LAN server", true))
        listHost.addView(label(if (LanServer.isRunning())
            "Running — http://" + LanServer.lanIp() + ":" + LanServer.port + "/v1"
        else "Stopped"))
        listHost.addView(toggleRow(if (LanServer.isRunning()) "Stop LAN server" else "Start LAN server",
            "This phone becomes an OpenAI- and Anthropic-compatible API on your Wi-Fi; " +
                "every call is auto-routed across your providers. Runs while the app is open.") {
            if (LanServer.isRunning()) LanServer.stop() else LanServer.start()
            rebuild()
        })
        listHost.addView(spacer())

        // provider chain
        listHost.addView(label("Provider chain", true))
        listHost.addView(label("Tap the name to switch a provider in or out of the " +
            "auto chain. Arrows reorder by priority.", true))
        val sorted = Store.providers.sortedBy { it.priority }
        sorted.forEachIndexed { i, p ->
            listHost.addView(providerRow(p, i, sorted.size, sorted))
        }
        listHost.addView(spacer())
    }

    private fun providerRow(p: Provider, index: Int, count: Int, sorted: List<Provider>): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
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
            if (p.dailyLimit > 0) "today " + p.dailyUsed + "/" + p.dailyLimit else "quota off",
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

    private fun chip(title: String, active: Boolean, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = title
        b.textSize = 13f
        b.setTextColor(if (active) 0xFF17181C.toInt() else Ui.TEXT)
        b.background = Ui.round(if (active) Ui.ACCENT else Ui.SURFACE, 20f)
        b.setOnClickListener { onClick() }
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        lp.setMargins(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0)
        b.layoutParams = lp
        return b
    }

    private fun toggleRow(title: String, sub: String, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.VERTICAL
        row.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10))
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
