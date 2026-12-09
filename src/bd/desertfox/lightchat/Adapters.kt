package bd.desertfox.lightchat

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import androidx.recyclerview.widget.RecyclerView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap

object Ui {
    // v0.6.0 (Batch B / UI-1): ChatGPT-like neutral dark greys — the purple
    // bubble/accent is gone. ACCENT is now a light neutral grey; it is only
    // used where a light surface needs dark text (picker chip, save button).
    // FreeLLMAPI-style theme: near-black surfaces, emerald accent, switchable dark/light/system.
    var BG = 0xFF0A0A0A.toInt()
    var SURFACE = 0xFF151718.toInt()
    var SIDEBAR = 0xFF121415.toInt()
    var ACCENT = 0xFF10B981.toInt()
    var ACCENT_TEXT = 0xFF04241A.toInt()
    var TEXT = 0xFFF3F4F6.toInt()
    var DIM = 0xFF8A8A8A.toInt()
    var BUBBLE = 0xFF1F2428.toInt()
    // Wishlist item 6: Messenger-style distinct bubbles — sender gets a
    // faint emerald tint so user and reply read apart at a glance.
    var BUBBLE_MINE = 0xFF1C3B33.toInt()
    var ERROR = 0xFFDC2626.toInt()
    var CODE_BG = 0xFF0D0D0D.toInt()
    var INLINE_CODE_BG = 0xFF202425.toInt()
    var INPUT_BG = 0xFF151718.toInt()
    var BORDER = 0xFF202425.toInt()
    var themeMode = "dark"
    /** v1.3.7 item 42: bubble corner radius — the Material style rounds more. */
    var bubbleRadiusDp = 20
    /** v1.2.6 item 21, reworked in v1.2.8 item 28: the theme each Activity
     *  was BUILT with, tracked per instance. The old single global flag broke:
     *  Settings applying the new palette updated the global for every screen,
     *  so screens still open saw "no change" and stayed on the old palette. */
    private val builtWith = java.util.IdentityHashMap<Activity, String>()

    /** Call at the end of onCreate, after the palette was applied. */
    fun markBuilt(a: Activity) { builtWith[a] = Store.settings.theme }

    /** onResume: true when the theme changed in Settings while this screen was away. */
    fun stale(a: Activity): Boolean = builtWith[a] != Store.settings.theme

    fun applyTheme(mode: String, ctx: Context) {
        themeMode = mode
        val dark = when (mode) {
            "light" -> false
            "system" -> (ctx.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) !=
                android.content.res.Configuration.UI_MODE_NIGHT_NO
            else -> true
        }
        // Modernisation: Material 3 surface colours on the same dark theme.
        if (dark) {
            BG = 0xFF131218.toInt(); SURFACE = 0xFF1D1B20.toInt(); SIDEBAR = 0xFF17161B.toInt()
            TEXT = 0xFFF3F4F6.toInt(); DIM = 0xFF9A929E.toInt(); BUBBLE = 0xFF26232B.toInt()
            BUBBLE_MINE = 0xFF1E3A34.toInt()
            CODE_BG = 0xFF17161C.toInt(); INLINE_CODE_BG = 0xFF2B2930.toInt()
            INPUT_BG = 0xFF1D1B20.toInt(); BORDER = 0xFF2B2930.toInt()
        } else {
            BG = 0xFFFDFBFF.toInt(); SURFACE = 0xFFFFFFFF.toInt(); SIDEBAR = 0xFFFFFFFF.toInt()
            TEXT = 0xFF1C1B1F.toInt(); DIM = 0xFF49454F.toInt(); BUBBLE = 0xFFECE6F0.toInt()
            BUBBLE_MINE = 0xFFCDE8DE.toInt()
            CODE_BG = 0xFF211F26.toInt(); INLINE_CODE_BG = 0xFFECE6F0.toInt()
            INPUT_BG = 0xFFFFFFFF.toInt(); BORDER = 0xFFE5E1E9.toInt()
        }
        ACCENT = 0xFF10B981.toInt(); ACCENT_TEXT = 0xFF04241A.toInt(); ERROR = 0xFFDC2626.toInt()
        // Modernisation: Material 3 dynamic colour on Android 12+ - the accent
        // takes its hue from the system wallpaper. One WallpaperManager read
        // per theme build, no new dependency; anything older or unavailable
        // keeps the built-in emerald.
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                val wm = ctx.getSystemService(android.app.WallpaperManager::class.java)
                val p = wm?.getWallpaperColors(android.app.WallpaperManager.FLAG_SYSTEM)
                    ?.primaryColor
                if (p != null) {
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(p.toArgb(), hsv)
                    hsv[1] = if (dark) Math.min(hsv[1] + 0.15f, 0.6f)
                             else Math.max(hsv[1] - 0.1f, 0.25f)
                    hsv[2] = if (dark) Math.max(hsv[2], 0.72f) else Math.min(hsv[2], 0.55f)
                    ACCENT = android.graphics.Color.HSVToColor(hsv)
                    ACCENT_TEXT = if (dark) 0xFF101418.toInt() else 0xFFFFFFFF.toInt()
                }
            } catch (e: Exception) { /* keep the built-in accent */ }
        }
        // v1.3.7 item 42: the Material look — Material You tonal surfaces on
        // top of the palette, bigger bubble radii, and a sender bubble tinted
        // from the accent.
        if (Store.settings.themeStyle == "material") {
            if (dark) {
                BG = 0xFF0F0E13.toInt(); SURFACE = 0xFF1D1B22.toInt(); SIDEBAR = 0xFF16151B.toInt()
                TEXT = 0xFFE6E1E9.toInt(); DIM = 0xFF948F99.toInt(); BUBBLE = 0xFF26232E.toInt()
                CODE_BG = 0xFF16151B.toInt(); INLINE_CODE_BG = 0xFF2A2733.toInt()
                INPUT_BG = 0xFF1D1B22.toInt(); BORDER = 0xFF2A2733.toInt()
            } else {
                BG = 0xFFFEF7FF.toInt(); SURFACE = 0xFFFFFFFF.toInt(); SIDEBAR = 0xFFFFFFFF.toInt()
                TEXT = 0xFF1D1B20.toInt(); DIM = 0xFF49454F.toInt(); BUBBLE = 0xFFF3EDF7.toInt()
                CODE_BG = 0xFF1D1B20.toInt(); INLINE_CODE_BG = 0xFFECE6F0.toInt()
                INPUT_BG = 0xFFFFFFFF.toInt(); BORDER = 0xFFE5E1E9.toInt()
            }
            BUBBLE_MINE = blend(ACCENT, if (dark) BG else SURFACE, if (dark) 0.80f else 0.84f)
            bubbleRadiusDp = 26
        } else {
            bubbleRadiusDp = 20
        }
    }

    /** v1.3.7: blend colour a toward b by t (0..1), per channel. */
    fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(c: Int, s: Int) = (c shr s) and 0xFF
        fun mix(x: Int, y: Int) = Math.round(x + (y - x) * t).coerceIn(0, 255)
        return (0xFF shl 24) or (mix(ch(a, 16), ch(b, 16)) shl 16) or
            (mix(ch(a, 8), ch(b, 8)) shl 8) or mix(ch(a, 0), ch(b, 0))
    }

    fun dp(ctx: Context, n: Int): Int = Math.round(n * ctx.resources.displayMetrics.density)

    fun round(color: Int, radiusDp: Float): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(color)
        g.cornerRadius = radiusDp
        return g
    }

    fun toast(ctx: Context, s: String) {
        Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
    }

    fun copy(ctx: Context, s: String) {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("text", s))
        toast(ctx, "Copied")
    }

    fun tv(ctx: Context, text: String, sizeSp: Float, color: Int): TextView {
        val t = TextView(ctx)
        t.text = text
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        t.setTextColor(color)
        return t
    }
    fun statusBar(act: android.app.Activity) {
        act.window.statusBarColor = BG
        act.window.navigationBarColor = BG
    }

    /** v1.2.1 FreeLLMAPI-style bottom tab bar: Chat / Server / Keys. Models
     *  moved to the sidebar, Settings lives in the sidebar header as an icon,
     *  and New chat / New folder are sidebar icons now. A hairline separates
     *  the bar from the content above it. */
    fun tabBar(act: android.app.Activity, current: String): LinearLayout {
        val wrap = LinearLayout(act)
        wrap.orientation = LinearLayout.VERTICAL
        val hair = View(act)
        hair.setBackgroundColor(BORDER)
        wrap.addView(hair, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(act, 1)))
        val bar = LinearLayout(act)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.setBackgroundColor(if (themeMode == "light") 0xFFFFFFFF.toInt() else 0xFF0D0D0D.toInt())
        val labels = linkedMapOf("chat" to "Chat", "server" to "Server", "keys" to "Keys")
        val glyphs = mapOf("chat" to "✳", "server" to "⇄", "keys" to "⚿")
        for ((key, label) in labels) {
            val col = LinearLayout(act)
            col.orientation = LinearLayout.VERTICAL
            col.gravity = android.view.Gravity.CENTER
            // v1.3.11 item 50: slimmer bottom bar.
            col.setPadding(0, dp(act, 4), 0, dp(act, 4))
            val active = key == current
            val g = tv(act, glyphs[key] ?: "", 15f, if (active) ACCENT else DIM)
            g.gravity = android.view.Gravity.CENTER
            col.addView(g)
            val l = tv(act, label, 9f, if (active) ACCENT else DIM)
            l.gravity = android.view.Gravity.CENTER
            col.addView(l)
            col.setOnClickListener {
                if (!active) {
                    val target = when (key) {
                        "chat" -> MainActivity::class.java
                        "server" -> ServerActivity::class.java
                        else -> ProvidersActivity::class.java
                    }
                    val i = Intent(act, target)
                    i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    act.startActivity(i)
                }
            }
            bar.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        wrap.addView(bar)
        return wrap
    }

    fun card(ctx: Context): LinearLayout {
        val c = LinearLayout(ctx)
        c.orientation = LinearLayout.VERTICAL
        c.background = round(SURFACE, 12f)
        c.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
        return c
    }

    fun dot(ctx: Context, color: Int): View {
        val v = View(ctx)
        val g = GradientDrawable()
        g.shape = GradientDrawable.OVAL
        g.setColor(color)
        v.background = g
        v.layoutParams = LinearLayout.LayoutParams(dp(ctx, 9), dp(ctx, 9))
        return v
    }

}

/** Chat message list. View types: 0 user bubble, 1 assistant, 2 note / error. */
/** Item 9 (fork): pure helpers for the RecyclerView chat list, kept top-level
 *  so the JVM suite can test them without Android UI classes. */
fun viewTypeOf(role: String): Int = when (role) {
    "user" -> 0
    "assistant" -> 1
    else -> 2
}

fun chatAtBottom(lastVisible: Int, itemCount: Int): Boolean =
    itemCount > 0 && lastVisible >= 0 && lastVisible >= itemCount - 1

class ChatAdapter(private val act: MainActivity, private val conv: Conversation) : RecyclerView.Adapter<ChatAdapter.VH>() {

    // P1-1: cache the parsed markdown blocks per message, invalidated when
    // the content changes — a streaming reply was re-parsed every 150 ms.
    private val blockCache = WeakHashMap<Msg, Pair<String, List<Markdown.Block>>>()
    // Item 9 (fork): RecyclerView.Adapter. All per-role view builders below
    // are unchanged — they still build into one reused LinearLayout per row.
    val count: Int get() = itemCount
    override fun getItemCount(): Int = conv.messages.size
    inner class VH(val root: LinearLayout) : RecyclerView.ViewHolder(root)
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LinearLayout(act).also {
            it.orientation = LinearLayout.VERTICAL
            it.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4))
            // ListView handed rows MATCH_PARENT width; RecyclerView's own
            // generated params are not, which made the sender bubble's
            // gravity END a no-op (it sat left). Explicit full width.
            it.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
    override fun onBindViewHolder(h: VH, position: Int) {
        bindView(conv.messages[position], h.root, position)
    }
    /** Item 9: repaint one row in place (the streaming path) without a full
     *  notifyDataSetChanged pass. Same dispatch the old getView used. */
    fun repaint(position: Int, row: View?) {
        val m = conv.messages.getOrNull(position) ?: return
        if (row != null) bindView(m, row, position)
    }
    private fun bindView(m: Msg, view: View?, position: Int): View = when (m.role) {
        "user" -> userView(m, view)
        "assistant" -> assistantView(m, position, view)
        "note" -> noteView(m, view)
        else -> errorView(m, view)
    }
    override fun getItemViewType(position: Int): Int = viewTypeOf(conv.messages[position].role)

    /** v1.2.1: make [1]-style citations tappable — each number opens its
     *  web-search source URL. Sources ride on the message as
     *  "title<US>url" pairs so they survive a restart. */
    private fun linkifyCitations(tv: TextView, m: Msg) {
        if (m.srcs.isEmpty()) return
        val srcs = m.srcs.mapNotNull { s ->
            val i = s.indexOf('\u0001')
            if (i > 0) s.substring(0, i) to s.substring(i + 1) else null
        }
        if (srcs.isEmpty()) return
        val base = tv.text ?: return
        val sp = android.text.SpannableStringBuilder(base)
        var changed = false
        for (mm in Regex("\\[(\\d{1,2})\\]").findAll(base)) {
            val n = mm.groupValues[1].toIntOrNull() ?: continue
            if (n < 1 || n > srcs.size) continue
            val url = srcs[n - 1].second
            sp.setSpan(object : android.text.style.ClickableSpan() {
                override fun onClick(widget: View) {
                    try { act.startActivity(Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) } catch (e: Exception) {}
                }
                override fun updateDrawState(ds: android.text.TextPaint) {
                    ds.color = Ui.ACCENT
                    ds.isUnderlineText = true
                }
            }, mm.range.first, mm.range.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            changed = true
        }
        if (changed) {
            tv.text = sp
            tv.movementMethod = LinkMovementMethod.getInstance()
            tv.highlightColor = Color.TRANSPARENT
        }
    }

    private fun userView(m: Msg, convertView: View?): View {
        val root = convertView as? LinearLayout ?: LinearLayout(act).also {
            it.orientation = LinearLayout.VERTICAL
            it.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4))
        }
        root.orientation = LinearLayout.VERTICAL
        root.removeAllViews()
        val bubble = LinearLayout(act)
        bubble.orientation = LinearLayout.VERTICAL
        bubble.background = Ui.round(Ui.BUBBLE_MINE, Ui.bubbleRadiusDp.toFloat())
        if (m.atts.isEmpty()) bubble.setPadding(Ui.dp(act, 14), Ui.dp(act, 9), Ui.dp(act, 14), Ui.dp(act, 9))
        else bubble.setPadding(Ui.dp(act, 6), Ui.dp(act, 6), Ui.dp(act, 6), Ui.dp(act, 6))
        for ((idx, a) in m.atts.withIndex()) {
            val v = attView(a)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (idx > 0) lp.setMargins(0, Ui.dp(act, 10), 0, 0)
            bubble.addView(v, lp)
        }
        if (m.content.isNotBlank()) {
            val tv = TextView(act)
            tv.text = m.content
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            tv.setTextColor(Color.WHITE)
            tv.setTextIsSelectable(true)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (m.atts.isNotEmpty()) lp.setMargins(0, Ui.dp(act, 8), 0, Ui.dp(act, 2))
            bubble.addView(tv, lp)
        }
        // Wishlist item 6: an offline-send shows a small queued hint inside
        // the bubble until the network flushes it.
        if (m.queued) {
            val q = TextView(act)
            q.text = "\u23F3 Queued \u2014 no network yet"
            q.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            q.setTextColor(0xB3FFFFFF.toInt())
            val qlp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            qlp.setMargins(Ui.dp(act, 2), Ui.dp(act, 4), 0, 0)
            bubble.addView(q, qlp)
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.END
        lp.marginStart = Ui.dp(act, 56)
        root.addView(bubble, lp)
        // No action row under user messages: the copy/edit buttons used to
        // overlay the bubble (FrameLayout root). Copy/Edit stay in the
        // long-press menu (MainActivity.messageMenu).
        bubble.setOnLongClickListener { act.messageMenu(m); true }
        bubble.isLongClickable = true
        return root
    }

    private fun attView(a: Att): View {
        if (a.kind == "image") {
            val iv = android.widget.ImageView(act)
            iv.setImageBitmap(Attachments.thumb(a.path, 480))
            iv.adjustViewBounds = true
            iv.maxWidth = Ui.dp(act, 240)
            iv.contentDescription = a.name
            iv.setOnClickListener { act.viewImageDialog(a) }
            return iv
        }
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = Ui.round(0x33000000.toInt(), 8f)
        row.setPadding(Ui.dp(act, 10), Ui.dp(act, 6), Ui.dp(act, 10), Ui.dp(act, 6))
        row.addView(Ui.tv(act, "\uD83D\uDCC4", 13f, Color.WHITE))
        row.addView(Ui.tv(act, a.name + " (" + Attachments.sizeLabel(a.size) + ")", 13f, Color.WHITE))
        return row
    }

    private fun noteView(m: Msg, convertView: View?): View {
        val root = convertView as? FrameLayout ?: FrameLayout(act).also {
            it.setPadding(0, Ui.dp(act, 2), 0, Ui.dp(act, 2))
        }
        root.removeAllViews()
        val tv = Ui.tv(act, m.content, 12f, Ui.DIM)
        tv.gravity = Gravity.CENTER
        root.addView(tv, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return root
    }

    private fun errorView(m: Msg, convertView: View?): View {
        val root = convertView as? LinearLayout ?: LinearLayout(act).also {
            it.orientation = LinearLayout.VERTICAL
            it.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4))
        }
        root.removeAllViews()
        root.addView(Ui.tv(act, m.content, 14f, Ui.ERROR))
        // v0.6.0: flat Retry text link, not a pill button.
        val retry = TextView(act)
        retry.text = "↻ Retry"
        retry.textSize = 14f
        retry.setTextColor(Ui.TEXT)
        retry.isClickable = true
        retry.setPadding(Ui.dp(act, 4), Ui.dp(act, 8), Ui.dp(act, 4), Ui.dp(act, 8))
        retry.setOnClickListener { act.retryLast() }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(act, 4)
        root.addView(retry, lp)
        return root
    }

    private fun assistantView(m: Msg, position: Int, convertView: View?): View {
        val root = convertView as? LinearLayout ?: LinearLayout(act).also {
            it.orientation = LinearLayout.VERTICAL
            it.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4))
        }
        root.removeAllViews()

        // Wishlist item 6: Messenger-style bubbles — the reply sits in its
        // own rounded bubble, left-aligned. Wishlist item 32: the reply side
        // is wider — a 24 dp right margin (the sender keeps 56 dp) gives long
        // replies more room; the sender side took the faint emerald
        // tint (Ui.BUBBLE_MINE) so the two read apart at a glance.
        val bubble = LinearLayout(act)
        bubble.orientation = LinearLayout.VERTICAL
        bubble.background = Ui.round(Ui.BUBBLE, Ui.bubbleRadiusDp.toFloat())
        bubble.setPadding(Ui.dp(act, 14), Ui.dp(act, 9), Ui.dp(act, 14), Ui.dp(act, 9))

        val blocks = blockCache[m]?.takeIf { it.first == m.content }?.second
            ?: Markdown.split(m.content).also {
                if (blockCache.size > 200) blockCache.clear()
                blockCache[m] = m.content to it
            }
        for (block in blocks) {
            if (block.code != null) {
                // MATCH_PARENT keeps the box bounded to the row width inside
                // the wrap-content bubble; the bubble then fills when a wide
                // block needs the room.
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                bubble.addView(codeView(block.code), lp)
            } else if (block.table != null) {
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                bubble.addView(tableView(block.table), lp)
            } else if (block.img != null) {
                bubble.addView(imgView(block.img))
            } else if (block.fileUrl != null) {
                bubble.addView(fileChipView(block.fileUrl.first, block.fileUrl.second))
            } else if (!block.text.isNullOrBlank()) {
                val tv = TextView(act)
                tv.text = Markdown.render(block.text, act, Ui.ACCENT, Ui.INLINE_CODE_BG)
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                tv.setTextColor(Ui.TEXT)
                tv.setTextIsSelectable(true)
                tv.movementMethod = LinkMovementMethod.getInstance()
                tv.setLineSpacing(0f, 1.15f)
                // v1.2.1: [1] citations open their web-search source.
                linkifyCitations(tv, m)
                // WRAP_CONTENT so a short reply hugs its text, like a real
                // chat bubble; long text still wraps at the row width.
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.topMargin = Ui.dp(act, 2)
                bubble.addView(tv, lp)
            }
        }

        // P0-1: thinking indicator while the placeholder is still blank, and
        // a streaming cursor while text is arriving (last message only) —
        // both live inside the bubble now, so it visibly grows while streaming.
        if (act.isStreaming() && position == itemCount - 1) {
            if (m.content.isBlank()) {
                // Wishlist item 8: pulsing dots while the model thinks.
                bubble.addView(thinkingDots())
            } else {
                val c = Ui.tv(act, "\u258D", 15f, Ui.ACCENT)
                // Wishlist item 8: the cursor blinks — alpha follows the wall
                // clock, so every streaming repaint animates it with no extra
                // timer running.
                c.alpha = 0.35f + 0.65f * ((System.currentTimeMillis() % 600) / 600f)
                bubble.addView(c)
            }
        }

        if (bubble.childCount > 0) {
            val blp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            // Wishlist item 32: 56 dp mirrored the sender's margin and
            // wasted a third of the row on long replies — 24 dp keeps a
            // gutter but gives the reply the room back.
            blp.marginEnd = Ui.dp(act, 24)
            root.addView(bubble, blp)
            bubble.setOnLongClickListener { act.messageMenu(m); true }
        }

        if (m.tokens > 0) {
            val tk = Ui.tv(act, "tokens: " + m.tokens, 11f, Ui.DIM)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = Ui.dp(act, 2)
            root.addView(tk, lp)
        }

        if (!act.isStreaming() && m.content.isNotBlank()) {
            // v0.6.0: flat icon action row (ChatGPT-like) — plain TextView
            // glyphs, no Button pills. Copy is \u29C9 (two joined
            // squares); the old \u2B09 is an arrow, not a copy icon.
            val row = LinearLayout(act)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            val copy = actionIcon("\u29C9")
            copy.setOnClickListener { Ui.copy(act, m.content) }
            row.addView(copy)
            val regen = actionIcon("\u21BB")
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginStart = Ui.dp(act, 4)
            lp.topMargin = Ui.dp(act, 6)
            regen.setOnClickListener { act.regenerateFrom(m) }
            row.addView(regen, lp)
            root.addView(row)
        }

        root.setOnLongClickListener { act.messageMenu(m); true }
        root.isLongClickable = true
        return root
    }

    /** Wishlist item 8: ChatGPT-style pulsing dots for the thinking state —
     *  one ValueAnimator drives all three dots' alpha with a phase offset.
     *  The animator cancels itself when the row leaves the screen: views are
     *  rebuilt on every repaint, so an uncanceled one would pile up. */
    private fun thinkingDots(): View {
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        val dots = Array(3) { Ui.tv(act, "\u25CF", 13f, Ui.DIM) }
        for (i in dots.indices) {
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.rightMargin = Ui.dp(act, if (i == dots.size - 1) 0 else 4)
            row.addView(dots[i], lp)
        }
        val anim = android.animation.ValueAnimator.ofFloat(0f, 1f)
        anim.repeatCount = android.animation.ValueAnimator.INFINITE
        anim.duration = 1350
        anim.interpolator = android.view.animation.LinearInterpolator()
        anim.addUpdateListener { a ->
            val t = (a.animatedValue as Float) * Math.PI * 2.0
            for (i in dots.indices) {
                val s2 = 0.5 + 0.5 * Math.sin(t - i * (2.0 * Math.PI / 3.0))
                dots[i].alpha = (0.25f + 0.75f * s2).toFloat()
            }
        }
        row.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { anim.cancel() }
        })
        anim.start()
        return row
    }

    private fun tableView(rows: List<List<String>>): View {
        val scroll = android.widget.HorizontalScrollView(act)
        scroll.isHorizontalScrollBarEnabled = false
        val tbl = android.widget.TableLayout(act)
        // v0.6.0: visible 1 dp borders on every cell, and a 200-row cap —
        // a 1000-row table used to build one TextView per cell and freeze.
        val shown = rows.take(200)
        for ((ri, r) in shown.withIndex()) {
            val tr = android.widget.TableRow(act)
            for (cell in r) {
                val tv = TextView(act)
                tv.text = cell
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                tv.setTextColor(Ui.TEXT)
                tv.setTypeface(null, if (ri == 0) Typeface.BOLD else Typeface.NORMAL)
                tv.setPadding(Ui.dp(act, 10), Ui.dp(act, 5), Ui.dp(act, 10), Ui.dp(act, 5))
                val cellBg = GradientDrawable()
                cellBg.setColor(if (ri == 0) Ui.CODE_BG else 0x00000000)
                cellBg.setStroke(Ui.dp(act, 1), Ui.BORDER)
                tv.background = cellBg
                tr.addView(tv)
            }
            tbl.addView(tr)
        }
        scroll.addView(tbl)
        val wrap = LinearLayout(act)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4))
        wrap.addView(scroll)
        if (rows.size > shown.size) {
            val note = Ui.tv(act, "Showing first 200 of " + rows.size + " rows", 12f, Ui.DIM)
            note.setPadding(0, Ui.dp(act, 4), 0, 0)
            wrap.addView(note)
        }
        return wrap
    }

    private fun imgView(im: Markdown.Img): View {
        val iv = android.widget.ImageView(act)
        iv.adjustViewBounds = true
        iv.maxWidth = Ui.dp(act, 260)
        iv.tag = im.url
        iv.minimumHeight = Ui.dp(act, 60)
        iv.setOnClickListener { act.viewOutputImage(im.alt, im.url) }
        if (im.url.startsWith("data:")) {
            // P0-6: decode off the UI thread, sampled, cached per URL — the
            // old code decoded full-res on every repaint.
            OutputKit.loadDataUrl(act, im.url, 1200) { bmp ->
                if (iv.tag == im.url && bmp != null) {
                    iv.setImageBitmap(bmp)
                    iv.minimumHeight = 0
                }
            }
        } else {
            OutputKit.load(act, im.url, 1200) { bmp ->
                if (iv.tag == im.url) {
                    if (bmp != null) {
                        iv.setImageBitmap(bmp)
                        iv.minimumHeight = 0
                    } else {
                        iv.setImageDrawable(null)
                    }
                }
            }
        }
        val wrap = LinearLayout(act)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4))
        wrap.addView(iv)
        return wrap
    }

    private fun fileChipView(name: String, url: String): View {
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = Ui.round(Ui.SURFACE, 10f)
        row.setPadding(Ui.dp(act, 12), Ui.dp(act, 8), Ui.dp(act, 12), Ui.dp(act, 8))
        row.addView(Ui.tv(act, "\u2B07", 13f, Ui.TEXT))
        row.addView(Ui.tv(act, " " + name, 13f, Ui.TEXT))
        row.setOnClickListener { act.downloadAndOpen(url) }
        val wrap = LinearLayout(act)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4))
        wrap.addView(row)
        return wrap
    }

    /** Flat icon action: a plain TextView glyph with a 32 dp touch target
     *  (8 dp padding around a 16 sp glyph), no background, no pill. */
    private fun actionIcon(label: String): TextView {
        val t = TextView(act)
        t.text = label
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        t.setTextColor(Ui.DIM)
        t.setPadding(Ui.dp(act, 8), Ui.dp(act, 8), Ui.dp(act, 8), Ui.dp(act, 8))
        t.isClickable = true
        t.minWidth = Ui.dp(act, 32)
        t.minimumWidth = Ui.dp(act, 32)
        t.minHeight = Ui.dp(act, 32)
        t.minimumHeight = Ui.dp(act, 32)
        t.gravity = Gravity.CENTER
        return t
    }

    private fun codeView(code: Markdown.Code): View {
        // v0.6.0: flatter code box — thin 1 dp border instead of a heavy
        // rounded fill; Copy/Save are flat text links, not pill buttons.
        val box = LinearLayout(act)
        box.orientation = LinearLayout.VERTICAL
        val boxBg = GradientDrawable()
        boxBg.setColor(Ui.CODE_BG)
        boxBg.setStroke(Ui.dp(act, 1), Ui.BORDER)
        boxBg.cornerRadius = 8f
        box.background = boxBg
        box.setPadding(Ui.dp(act, 10), Ui.dp(act, 6), Ui.dp(act, 10), Ui.dp(act, 8))

        val head = LinearLayout(act)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(Ui.tv(act, if (code.lang.isBlank()) "code" else code.lang, 11f, Ui.DIM))
        head.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        val cp = TextView(act)
        cp.text = "Copy"
        cp.textSize = 11f
        cp.setTextColor(Ui.DIM)
        cp.isClickable = true
        cp.setPadding(Ui.dp(act, 8), Ui.dp(act, 4), Ui.dp(act, 8), Ui.dp(act, 4))
        cp.setOnClickListener { Ui.copy(act, code.code) }
        head.addView(cp)
        val sv = TextView(act)
        sv.text = "Save"
        sv.textSize = 11f
        sv.setTextColor(Ui.DIM)
        sv.isClickable = true
        sv.setPadding(Ui.dp(act, 8), Ui.dp(act, 4), Ui.dp(act, 8), Ui.dp(act, 4))
        val svlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        svlp.marginStart = Ui.dp(act, 6)
        sv.setOnClickListener { act.saveCodeAsFile(code.code, code.lang) }
        head.addView(sv, svlp)
        box.addView(head)

        val body = TextView(act)
        body.text = code.code
        body.typeface = Typeface.MONOSPACE
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        body.setTextColor(Ui.TEXT)
        // v0.6.0: code text is selectable (was copy/save only).
        body.setTextIsSelectable(true)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(act, 4)
        box.addView(body, lp)

        val wrap = LinearLayout(act)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.setPadding(0, Ui.dp(act, 4), 0, Ui.dp(act, 4))
        wrap.addView(box)
        return wrap
    }
}

/** Sidebar rows: a date-group header, a folder header, or one chat. */
sealed class SidebarRow {
    class Header(val label: String) : SidebarRow()
    class FolderHead(val folder: Folder, val expanded: Boolean, val count: Int) : SidebarRow()
    class Chat(val conv: Conversation) : SidebarRow()
}

/** Sidebar conversation list rows, grouped by date (Today / Yesterday /
 *  Previous 7 days / Previous 30 days / Older) or filtered by search,
 *  with collapsible folder sections on top. */
class ChatsAdapter(private val act: MainActivity) : BaseAdapter() {
    var rows: List<SidebarRow> = emptyList()
    private val fmt = SimpleDateFormat("MMM d", Locale.US)

    override fun getCount(): Int = rows.size
    override fun getItem(position: Int): Any = rows[position]
    override fun getItemId(position: Int): Long = position.toLong()
    override fun getViewTypeCount(): Int = 3
    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is SidebarRow.Header -> 0
        is SidebarRow.FolderHead -> 1
        is SidebarRow.Chat -> 2
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        return when (val r = rows[position]) {
            is SidebarRow.Header -> headerView(r.label, convertView)
            is SidebarRow.FolderHead -> folderHeadView(r, convertView)
            is SidebarRow.Chat -> chatView(r.conv, convertView)
        }
    }

    private fun headerView(label: String, convertView: View?): View {
        val tv = convertView as? TextView ?: TextView(act).also {
            it.setPadding(Ui.dp(act, 16), Ui.dp(act, 12), Ui.dp(act, 12), Ui.dp(act, 4))
        }
        tv.text = label
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        tv.setTextColor(Ui.DIM)
        tv.typeface = Typeface.DEFAULT_BOLD
        tv.isAllCaps = true
        return tv
    }

    private fun folderHeadView(r: SidebarRow.FolderHead, convertView: View?): View {
        val root = convertView as? LinearLayout ?: LinearLayout(act).also {
            it.orientation = LinearLayout.HORIZONTAL
            it.gravity = Gravity.CENTER_VERTICAL
            it.setPadding(Ui.dp(act, 16), Ui.dp(act, 10), Ui.dp(act, 12), Ui.dp(act, 10))
        }
        root.removeAllViews()
        root.addView(Ui.tv(act, if (r.expanded) "▾ " else "▸ ", 13f, Ui.DIM))
        val name = Ui.tv(act, r.folder.name, 14f, Ui.TEXT)
        name.typeface = Typeface.DEFAULT_BOLD
        name.maxLines = 1
        name.ellipsize = TextUtils.TruncateAt.END
        root.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(Ui.tv(act, r.count.toString(), 12f, Ui.DIM))
        root.setOnClickListener { act.toggleFolder(r.folder.id) }
        root.setOnLongClickListener { act.folderMenu(r.folder); true }
        return root
    }

    private fun chatView(c: Conversation, convertView: View?): View {
        val root = convertView as? LinearLayout ?: LinearLayout(act).also {
            it.orientation = LinearLayout.VERTICAL
            it.setPadding(Ui.dp(act, 16), Ui.dp(act, 8), Ui.dp(act, 12), Ui.dp(act, 8))
        }
        root.removeAllViews()
        // v1.2.10 item 2: pinned chats carry a pin marker.
        val title = Ui.tv(act,
            (if (c.pinned) "📌 " else "") + c.title.ifBlank { "(untitled)" }, 15f, Ui.TEXT)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        root.addView(title)
        val date = Ui.tv(act, fmt.format(Date(c.updatedAt)), 12f, Ui.DIM)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(act, 1)
        root.addView(date, lp)
        root.setOnClickListener { act.openConversation(c) }
        root.setOnLongClickListener { act.chatMenu(c); true }
        return root
    }
}

/** Provider list rows for the Providers screen. */
class ProvidersAdapter(private val act: ProvidersActivity) : BaseAdapter() {
    override fun getCount(): Int = Store.providers.size
    override fun getItem(position: Int): Provider = Store.providers[position]
    override fun getItemId(position: Int): Long = position.toLong()
    override fun getViewTypeCount(): Int = 1
    override fun getItemViewType(position: Int): Int = 0

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val p = Store.providers[position]
        val root = convertView as? LinearLayout ?: LinearLayout(act).also {
            it.orientation = LinearLayout.VERTICAL
            it.setPadding(Ui.dp(act, 16), Ui.dp(act, 10), Ui.dp(act, 16), Ui.dp(act, 10))
        }
        root.removeAllViews()
        // v1.0.0: the FreeLLMAPI keyless section header sits above the first
        // no-key provider — "Always available (no key needed)".
        val firstKeyless = Store.providers.indexOfFirst { it.apiKey.isBlank() }
        if (position == firstKeyless && firstKeyless >= 0) {
            val h = Ui.tv(act, "Always available (no key needed)", 12f, Ui.DIM)
            h.typeface = Typeface.DEFAULT_BOLD
            h.setPadding(0, Ui.dp(act, 8), 0, Ui.dp(act, 2))
            root.addView(h)
        }
        // v1.2.6 item 23: the provider's agent identity shows on its row.
        val tag = if (p.agentMode.isNotBlank()) "  ·  " + AgentKit.label(p.agentMode) else ""
        val name = Ui.tv(act, p.name.ifBlank { "(unnamed)" } + tag, 15f, if (p.enabled) Ui.TEXT else Ui.DIM)
        name.typeface = Typeface.DEFAULT_BOLD
        root.addView(name)
        val url = Ui.tv(act, p.baseUrl, 12f, Ui.DIM)
        url.maxLines = 1
        url.ellipsize = TextUtils.TruncateAt.MIDDLE
        root.addView(url)
        // v1.2.3: key labels so each key's account shows at a glance.
        val lbls = p.keyLabels.filterNotNull().filter { it.isNotBlank() }
        if (lbls.isNotEmpty()) {
            val kl = Ui.tv(act, p.keys.size.toString() + " keys: " + lbls.joinToString(", "), 12f, Ui.DIM)
            kl.maxLines = 1
            kl.ellipsize = TextUtils.TruncateAt.END
            root.addView(kl)
        }
        val cnt = Ui.tv(act, p.models.size.toString() + " models", 12f, Ui.DIM)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = Ui.dp(act, 1)
        root.addView(cnt, lp)
        root.setOnClickListener { act.editProvider(p) }
        root.setOnLongClickListener { act.deleteProvider(p); true }
        return root
    }
}
