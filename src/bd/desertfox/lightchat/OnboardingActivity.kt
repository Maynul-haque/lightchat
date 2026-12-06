package bd.desertfox.lightchat

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** v0.9.0: first-run onboarding, the decoded /onboarding route reimplemented:
 *  one screen that explains BYOK + auto routing and hands the user straight
 *  to the free-provider catalog. */
class OnboardingActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.load(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Ui.BG)
        val pad = Ui.dp(this, 24)
        root.setPadding(pad, pad * 2, pad, pad)
        val title = Ui.tv(this, "LightChat", 26f, Ui.TEXT)
        title.typeface = Typeface.DEFAULT_BOLD
        root.addView(title)
        root.addView(Ui.tv(this,
            "Bring your own keys. One chat, every free tier, auto-routed.",
            14f, Ui.DIM))
        root.addView(spacer(Ui.dp(this, 20)))
        val points = listOf(
            "★  Free catalog — 58 audited free-tier providers, one tap to add",
            "⚡  Auto failover — a provider busy or out of quota? the next one takes over",
            "⇅  Routing — fixed priority order or Thompson sampling, your choice",
            "⌂  LAN server — this phone becomes an OpenAI- and Anthropic-compatible API",
            "🔒  Keys stay on this device and are only sent to their provider")
        for (s in points) {
            val t = Ui.tv(this, s, 14f, Ui.TEXT)
            t.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6))
            root.addView(t)
        }
        root.addView(spacer(Ui.dp(this, 24)))
        val catalog = Button(this)
        catalog.text = "Browse the free catalog"
        catalog.setTextColor(0xFF17181C.toInt())
        catalog.background = Ui.round(Ui.ACCENT, 24f)
        catalog.setOnClickListener { startActivity(Intent(this, ProvidersActivity::class.java)) }
        root.addView(catalog, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(spacer(Ui.dp(this, 10)))
        val go = Button(this)
        go.text = "Get started"
        go.setTextColor(Ui.TEXT)
        go.background = Ui.round(Ui.SURFACE, 24f)
        go.setOnClickListener {
            Store.settings.onboarded = true
            Store.save()
            finish()
        }
        root.addView(go, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
    }

    private fun spacer(h: Int) = View(this).also {
        it.layoutParams = LinearLayout.LayoutParams(1, h)
    }
}
