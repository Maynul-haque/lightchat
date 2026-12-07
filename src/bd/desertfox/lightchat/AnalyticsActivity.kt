package bd.desertfox.lightchat

import android.app.Activity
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
        Ui.builtTheme = Store.settings.theme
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
        if (Store.settings.theme != Ui.builtTheme) {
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
