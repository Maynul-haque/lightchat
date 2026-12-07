package bd.desertfox.lightchat

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** v1.1.0: FreeLLMAPI's full-screen navigation menu, cloned item-for-item.
 *  Their menu array (decoded from the app bundle) is exactly:
 *  New Chat -> /(tabs), Models, Server, Keys, Analytics -> /analytics,
 *  Image -> /image, More -> /(tabs)/settings, with icons MessageCircle,
 *  Layers, Wifi, KeyRound, ChartColumn, ImagePlus, Ellipsis. */
class MenuActivity : Activity() {
    private fun row(host: LinearLayout, glyph: String, label: String, target: Intent) {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.background = Ui.round(Ui.SURFACE, 14f)
        r.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16))
        val g = Ui.tv(this, glyph, 20f, Ui.ACCENT)
        g.setPadding(0, 0, Ui.dp(this, 16), 0)
        r.addView(g)
        val t = Ui.tv(this, label, 16f, Ui.TEXT)
        t.typeface = Typeface.DEFAULT_BOLD
        r.addView(t)
        r.setOnClickListener {
            target.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            startActivity(target)
            finish()
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(this, 10)
        host.addView(r, lp)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.load(this)
        Ui.applyTheme(Store.settings.theme, this)   // v1.2.6 item 21: open in the saved palette
        Ui.builtTheme = Store.settings.theme
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Ui.BG)
        root.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16))
        setContentView(root)
        Ui.statusBar(this)

        // Header: brand + close (FreeLLMAPI's BrandIcon + X IconButton row).
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8))
        val brand = Ui.tv(this, "LightChat", 20f, Ui.TEXT)
        brand.typeface = Typeface.DEFAULT_BOLD
        head.addView(brand, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = Button(this)
        close.text = "✕"
        close.setBackgroundResource(android.R.color.transparent)
        close.setTextColor(Ui.TEXT)
        close.textSize = 20f
        close.setOnClickListener { finish() }
        head.addView(close)
        root.addView(head)

        val hint = Ui.tv(this, "Where to next?", 13f, Ui.DIM)
        hint.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 10))
        root.addView(hint)

        val host = LinearLayout(this)
        host.orientation = LinearLayout.VERTICAL
        root.addView(host, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val newChat = Intent(this, MainActivity::class.java)
        newChat.putExtra("new_chat", true)
        newChat.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        row(host, "✳", "New Chat", newChat)
        row(host, "⊞", "Models", Intent(this, ModelsActivity::class.java))
        row(host, "⇄", "Server", Intent(this, ServerActivity::class.java))
        row(host, "⚿", "Keys", Intent(this, ProvidersActivity::class.java))
        row(host, "◔", "Analytics", Intent(this, AnalyticsActivity::class.java))
        row(host, "🖼", "Image", Intent(this, ImageActivity::class.java))
        row(host, "⚙", "More", Intent(this, SettingsActivity::class.java))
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
    }

}
