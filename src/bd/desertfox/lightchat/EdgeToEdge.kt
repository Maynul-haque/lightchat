package bd.desertfox.lightchat

import android.os.Build
import android.view.View
import android.view.WindowInsets

// v1.2.9 test build / targetSdk 35: Android 15+ enforces edge-to-edge, so the
// decor no longer pads for the status and navigation bars and adjustResize
// no longer resizes the window for the keyboard. Pad the activity root with
// the system-bar insets on top and the larger of nav-bar/keyboard insets at
// the bottom. On Android < 15 the decor still fits system windows, so the
// insets reaching the root arrive consumed and this is a no-op.
object EdgeToEdge {
    fun fit(root: View) {
        if (Build.VERSION.SDK_INT < 30) return
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            val top = bars.top
            val bottom = maxOf(bars.bottom, ime.bottom)
            if (v.paddingTop != top || v.paddingBottom != bottom) {
                v.setPadding(v.paddingLeft, top, v.paddingRight, bottom)
            }
            // P2-36: the applied insets are CONSUMED before they are
            // returned — on some OEM builds every view in the chain receives
            // the listener, and an unconsumed inset let a nested fit() pad a
            // second time.
            val out = WindowInsets.Builder(insets)
            out.setInsets(WindowInsets.Type.systemBars(),
                android.graphics.Insets.of(0, 0, 0, 0))
            out.setInsets(WindowInsets.Type.ime(),
                android.graphics.Insets.of(0, 0, 0, 0))
            out.build()
        }
        root.requestApplyInsets()
    }
}
