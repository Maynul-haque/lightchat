package bd.desertfox.lightchat

import android.app.Activity
import android.app.AlertDialog
import android.widget.EditText
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/** v1.0.0: the usage analytics screen, FreeLLMAPI-style: a summary card
 *  (requests, success rate, tokens, average latency) plus one card per
 *  provider with its attempts, success rate, tokens and today's quota. */
class AnalyticsActivity : Activity() {
    private lateinit var listHost: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.load(this)
        Ui.applyTheme(Store.settings.theme, this)   // v1.2.6 item 21: open in the saved palette
        Ui.markBuilt(this)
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
        val title = Ui.tv(this, "Analytics", 18f, Ui.TEXT)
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

    private fun rebuild() {
        listHost.removeAllViews()
        var attempts = 0
        var successes = 0
        var tokens = 0
        var latSum = 0L
        var latN = 0
        for ((_, st) in Store.stats) {
            attempts += st.attempts
            successes += st.successes
            tokens += st.tokens
            if (st.latMs > 0) { latSum += st.latMs; latN++ }
        }
        val summary = Ui.card(this)
        val st = Ui.tv(this, "All providers", 14f, Ui.TEXT)
        st.typeface = Typeface.DEFAULT_BOLD
        summary.addView(st)
        summary.addView(Ui.tv(this,
            attempts.toString() + " requests · " + pct(successes, attempts) + " success · " +
                tokens + " tokens" +
                (if (latN > 0) " · avg " + (latSum / latN / 1000.0).let {
                    String.format(Locale.US, "%.1f", it) } + "s" else ""),
            13f, Ui.DIM))
        summary.setPadding(summary.paddingLeft, summary.paddingTop, summary.paddingRight,
            summary.paddingBottom)
        listHost.addView(summary)

        val rows = Store.providers
            .filter { (Store.stats[it.id]?.attempts ?: 0) > 0 }
            .sortedByDescending { Store.stats[it.id]?.attempts ?: 0 }
        if (rows.isEmpty()) {
            listHost.addView(card("Nothing yet", "Send a message — usage shows up here."))
            return
        }
        for (p in rows) {
            val s = Store.stats[p.id]!!
            val lat = if (s.latMs > 0) " · " +
                String.format(Locale.US, "%.1fs", s.latMs / 1000.0) else ""
            listHost.addView(card(p.name,
                pct(s.successes, s.attempts) + " success · " + s.attempts + " attempts · " +
                    s.tokens + " tokens" + lat + quotaLine(p)))
        }

        // Wishlist item 4: per-chat token count and estimated cost. The price
        // is one flat number the user sets here; 0 hides the estimate.
        addChatUsage()
    }

    /** Wishlist item 4: the per-chat usage card. */
    private fun addChatUsage() {
        val price = Store.settings.estPricePerM
        data class Row(val title: String, val msgs: Int, val tokens: Int)
        val rows = Store.chats.map { c ->
            Row(c.title.ifBlank { "Untitled" }, c.messages.size,
                c.messages.sumOf { if (it.role == "assistant") it.tokens else 0 })
        }
        val total = rows.sumOf { it.tokens }
        val body = StringBuilder()
        body.append(if (total > 0) total.toString() + " tokens across " +
            rows.count { it.tokens > 0 } + " chats" else "No replies yet")
        if (total > 0 && price > 0)
            body.append(" · est. $" + cost(total, price))
        body.append("\n")
        for (r in rows.filter { it.tokens > 0 }.sortedByDescending { it.tokens }.take(12))
            body.append("\n").append(r.title).append(" — ").append(r.msgs)
                .append(" msgs · ").append(r.tokens).append(" tokens")
        if (price > 0) body.append("\n\nEstimates use a flat $").append(price)
            .append(" per 1M tokens — not a bill.")
        val c = card("Per-chat usage", body.toString())
        // Tap the card to set or clear the estimate price.
        c.setOnClickListener { askPrice() }
        c.isClickable = true
        listHost.addView(c)
        val hint = Ui.tv(this, "Tap this card to set a $ per 1M tokens estimate", 11f, Ui.DIM)
        hint.setPadding(0, Ui.dp(this, 2), 0, 0)
        listHost.addView(hint)
    }

    /** Wishlist item 4: the flat price the estimates use. */
    private fun askPrice() {
        val box = EditText(this)
        box.hint = "e.g. 2.00 — blank = no estimate"
        box.setText(if (Store.settings.estPricePerM > 0.0)
            Store.settings.estPricePerM.toString() else "")
        box.setTextColor(Ui.TEXT)
        box.setHintTextColor(Ui.DIM)
        box.isSingleLine = true
        val pad = Ui.dp(this, 20)
        val host = LinearLayout(this)
        host.orientation = LinearLayout.VERTICAL
        host.setPadding(pad, pad / 2, pad, 0)
        host.addView(box)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Est. price per 1M tokens ($)")
            .setView(host)
            .setPositiveButton("Save") { _, _ ->
                val v = box.text.toString().trim().toDoubleOrNull()
                Store.settings.estPricePerM = if (v != null && v >= 0.0) v else 0.0
                Store.save()
                Ui.toast(this, if (Store.settings.estPricePerM > 0.0)
                    "Estimate price set" else "Estimate off")
                rebuild()
            }
            .setNegativeButton("Cancel", null)
            .create()
        Dialogs.beautify(dlg).show()
    }

    /** Wishlist item 4: cost of n tokens at price per 1M, as a short string. */
    private fun cost(n: Int, price: Double): String {
        val d = n / 1_000_000.0 * price
        return if (d > 0.0 && d < 1.0) String.format(Locale.US, "%.4f", d)
        else String.format(Locale.US, "%.2f", d)
    }

    private fun pct(n: Int, d: Int): String =
        if (d <= 0) "—" else (n * 100 / d).toString() + "%"

    private fun quotaLine(p: Provider): String =
        if (p.dailyLimit > 0) " · today " + p.dailyUsed + "/" + p.dailyLimit else ""

    private fun card(title: String, body: String): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = Ui.round(Ui.SURFACE, 12f)
        c.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12))
        val t = Ui.tv(this, title, 14f, Ui.TEXT)
        t.typeface = Typeface.DEFAULT_BOLD
        c.addView(t)
        c.addView(Ui.tv(this, body, 13f, Ui.DIM))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(this, 8)
        c.layoutParams = lp
        return c
    }
}
