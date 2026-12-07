package bd.desertfox.lightchat

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** v1.2.3: drawn (non-emoji) icons. The 🌐 emoji rendered violet on some
 *  devices, the ▦ text glyph sat misaligned in the toolbar, and the
 *  Providers header needed an unmistakable import mark. */

/** Globe: circle, one vertical meridian ellipse, equator and two latitude
 *  lines. Recolors with the on/off state of the web-search toggle. */
class GlobeIcon(context: Context) : View(context) {
    var on: Boolean = false
        set(v) { field = v; invalidate() }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2f; val cy = h / 2f
        val r = minOf(w, h) * 0.28f
        p.style = Paint.Style.STROKE
        p.strokeWidth = r * 0.16f
        p.color = if (on) 0xFF212121.toInt() else Ui.DIM
        canvas.drawCircle(cx, cy, r, p)
        canvas.save()
        canvas.scale(0.45f, 1f, cx, cy)
        canvas.drawCircle(cx, cy, r, p)
        canvas.restore()
        val half = r * 0.835f
        val dy = r * 0.55f
        canvas.drawLine(cx - r, cy, cx + r, cy, p)
        canvas.drawLine(cx - half, cy - dy, cx + half, cy - dy, p)
        canvas.drawLine(cx - half, cy + dy, cx + half, cy + dy, p)
    }
}

/** 3×3 dot grid — the "more" menu button, drawn centered in the view. */
class GridIcon(context: Context) : View(context) {
    var tint: Int = Ui.TEXT
        set(v) { field = v; invalidate() }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        p.style = Paint.Style.FILL
        p.color = tint
        val r = s * 0.085f
        val gap = s * 0.24f
        for (i in -1..1) for (j in -1..1)
            canvas.drawCircle(cx + i * gap, cy + j * gap, r, p)
    }
}

/** Downward arrow into an open tray — the standard "import" mark. */
class ImportIcon(context: Context) : View(context) {
    var tint: Int = Ui.TEXT
        set(v) { field = v; invalidate() }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        p.style = Paint.Style.STROKE
        p.strokeWidth = s * 0.07f
        p.strokeCap = Paint.Cap.ROUND
        p.color = tint
        val r = s * 0.26f
        val trayY = cy + r
        canvas.drawLine(cx - r, trayY, cx + r, trayY, p)
        canvas.drawLine(cx - r, trayY, cx - r, trayY - r * 0.45f, p)
        canvas.drawLine(cx + r, trayY, cx + r, trayY - r * 0.45f, p)
        val top = cy - r
        val tip = trayY - r * 0.35f
        canvas.drawLine(cx, top, cx, tip, p)
        canvas.drawLine(cx - r * 0.4f, tip - r * 0.4f, cx, tip, p)
        canvas.drawLine(cx + r * 0.4f, tip - r * 0.4f, cx, tip, p)
    }
}

/** v1.2.8 item 26: drawn hamburger — the "☰" font glyph rendered with
 *  uneven line lengths in the toolbar. Three equal rounded bars, centered. */
class BurgerIcon(context: Context) : View(context) {
    var tint: Int = Ui.TEXT
        set(v) { field = v; invalidate() }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        p.style = Paint.Style.STROKE
        p.strokeWidth = s * 0.075f
        p.strokeCap = Paint.Cap.ROUND
        p.color = tint
        val half = s * 0.21f
        val gap = s * 0.15f
        for (i in -1..1) canvas.drawLine(cx - half, cy + i * gap, cx + half, cy + i * gap, p)
    }
}
