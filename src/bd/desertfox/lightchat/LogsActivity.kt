package bd.desertfox.lightchat

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class LogsActivity : Activity() {

    private lateinit var body: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Bug-fix round Dec 16 (runtime crash report: "opening Logs/Keys
        // crashes" with no stack trace). Two structural gaps made that crash
        // invisible: the crash handler was only installed at the END of
        // Store.load(), and Store.load ran UNWRAPPED here (MainActivity
        // wraps the same call in try/catch, so main survived a failing load
        // while these screens died before anything was logged). The handler
        // is now installed FIRST, like MainActivity, and the load is
        // guarded: a half-loaded Store still opens the screen, and any
        // failure lands in debug.log + crash.log where the Logs screen can
        // show it.
        TraceLog.init(this)
        Store.installCrashHandler()
        TraceLog.log("activity", "LogsActivity onCreate")
        try {
            Store.load(this)
        } catch (e: Exception) {
            TraceLog.log("activity", "Store.load FAILED: " + e.javaClass.simpleName + ": " + (e.message ?: ""))
        }
        Ui.applyTheme(Store.settings.theme, this)   // v1.2.6 item 21: open in the saved palette
        Ui.markBuilt(this)
        buildUi()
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
        bar.addView(Ui.tv(this, "Logs", 18f, Ui.TEXT),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val copy = Button(this)
        copy.text = "Copy all"
        copy.textSize = 12f
        copy.setTextColor(Ui.TEXT)
        copy.background = Ui.round(0xFF2A2E38.toInt(), 10f)
        copy.isAllCaps = false
        copy.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4))
        copy.setOnClickListener { Ui.copy(this, body.text.toString()) }
        bar.addView(copy)
        // v0.5.1: share the whole log (including the debug trace) so it can
        // be sent to the developer after a crash.
        val share = Button(this)
        share.text = "Share"
        share.textSize = 12f
        share.setTextColor(Ui.TEXT)
        share.background = Ui.round(0xFF2A2E38.toInt(), 10f)
        share.isAllCaps = false
        share.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4))
        val shp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        shp.marginStart = Ui.dp(this, 6)
        share.setOnClickListener {
            val i = android.content.Intent(android.content.Intent.ACTION_SEND)
            i.type = "text/plain"
            i.putExtra(android.content.Intent.EXTRA_TEXT, body.text.toString())
            try { startActivity(android.content.Intent.createChooser(i, "Share logs")) }
            catch (e: Exception) { Ui.toast(this, "No app to share with") }
        }
        bar.addView(share, shp)
        val clear = Button(this)
        clear.text = "Clear"
        clear.textSize = 12f
        clear.setTextColor(Ui.TEXT)
        clear.background = Ui.round(0xFF2A2E38.toInt(), 10f)
        clear.isAllCaps = false
        clear.setPadding(Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4))
        val clp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        clp.marginStart = Ui.dp(this, 6)
        clp.marginEnd = Ui.dp(this, 10)
        clear.setOnClickListener {
            Store.clearCrashLog()
            TraceLog.clear()
            synchronized(Store.logLines) { Store.logLines.clear() }
            Store.save()
            refresh()
        }
        bar.addView(clear, clp)
        root.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56)))

        val scroll = ScrollView(this)
        body = TextView(this)
        body.typeface = Typeface.MONOSPACE
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        body.setTextColor(Ui.TEXT)
        body.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12))
        body.setTextIsSelectable(true)
        scroll.addView(body, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        refresh()
    }

    private fun refresh() {
        val sb = StringBuilder()
        val crash = Store.crashLog()
        if (crash.isNotBlank()) {
            sb.append("=== LAST CRASH ===").append('\n').append(crash).append("\n\n")
        }
        // v0.5.1: the startup/network trace (debug.log) — this is what
        // pinpoints a launch crash, since it is flushed on every write.
        val trace = TraceLog.readTail()
        if (trace.isNotBlank()) {
            sb.append("=== TRACE (debug.log) ===").append('\n').append(trace).append("\n\n")
        }
        // v1.4.6 item 73: the provider error-body ring — the raw 4xx/5xx text
        // a diagnosis needs, kept even after the moment has passed.
        val errs = TraceLog.readErrors()
        if (errs.isNotBlank()) {
            sb.append("=== PROVIDER ERROR BODIES (errors.log) ===").append('\n').append(errs).append("\n\n")
        }
        synchronized(Store.logLines) {
            // v1.3.9 item 46: newest events on top (logLines appends newest
            // at the end, so the display walks it backwards).
            if (Store.logLines.isEmpty()) sb.append("(no log entries)")
            else for (l in Store.logLines.asReversed()) sb.append(l).append('\n')
        }
        body.text = sb.toString()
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
        TraceLog.log("activity", "LogsActivity onResume")
        refresh()
    }
}
