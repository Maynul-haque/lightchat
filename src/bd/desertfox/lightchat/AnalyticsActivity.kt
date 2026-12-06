package bd.desertfox.lightchat

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** v0.9.0: usage analytics per provider — attempts, success rate, tokens and
 *  today's quota use — the decoded /analytics route, reimplemented. */
class AnalyticsActivity : Activity() {
    private lateinit var listHost: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.load(this)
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
        bar.addView(Ui.tv(this, "Analytics", 18f, Ui.TEXT))
        root.addView(bar, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val scroll = ScrollView(this)
        listHost = LinearLayout(this)
        listHost.orientation = LinearLayout.VERTICAL
        val pad = Ui.dp(this, 12)
        listHost.setPadding(pad, pad, pad, pad)
        scroll.addView(listHost)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        rebuild()
    }

    private fun rebuild() {
        listHost.removeAllViews()
        var totalAttempts = 0
        var totalSuccess = 0
        var totalTokens = 0
        for (p in Store.providers) {
            val st = Store.stat(p.id)
            totalAttempts += st.attempts
            totalSuccess += st.successes
            totalTokens += st.tokens
        }
        listHost.addView(card("All providers",
            "$totalAttempts attempts · " +
                (if (totalAttempts > 0) (totalSuccess * 100 / totalAttempts).toString() + "% ok" else "no traffic yet") +
                " · " + totalTokens + " tokens"))
        for (p in Store.providers.sortedBy { it.priority }) {
            val st = Store.stat(p.id)
            if (st.attempts == 0 && p.dailyUsed == 0) continue
            val rate = if (st.attempts > 0) (st.successes * 100 / st.attempts).toString() + "% ok" else "—"
            val quota = if (p.dailyLimit > 0) "today " + p.dailyUsed + "/" + p.dailyLimit else ""
            listHost.addView(card(p.name, "$rate · ${st.attempts} attempts · ${st.tokens} tokens $quota"))
        }
        val reset = Button(this)
        reset.text = "Reset stats"
        reset.setTextColor(Ui.TEXT)
        reset.background = Ui.round(Ui.SURFACE, 10f)
        reset.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Reset stats?")
                .setMessage("Clears per-provider attempt/success/token counters and today's quota use.")
                .setPositiveButton("Reset") { _, _ ->
                    Store.stats.clear()
                    for (p in Store.providers) p.dailyUsed = 0
                    Store.save()
                    rebuild()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        listHost.addView(reset, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun card(title: String, sub: String): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.VERTICAL
        row.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8))
        row.background = Ui.round(Ui.SURFACE, 10f)
        val t = Ui.tv(this, title, 15f, Ui.TEXT)
        row.addView(t)
        row.addView(Ui.tv(this, sub, 12f, Ui.DIM))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(0, 0, 0, Ui.dp(this, 8))
        row.layoutParams = lp
        return row
    }
}
