package bd.desertfox.lightchat

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileOutputStream

/** v1.2.4 wishlist item 17: scanned PDFs. When a PDF carries no extractable
 *  text (a scan), its pages are rendered to JPEGs with the platform PdfRenderer
 *  and sent to a vision model as images, the way ChatGPT reads a PDF. */
object PdfPages {
    const val MAX_PAGES = 16
    const val MAX_DIM = 1568

    /** Renders up to MAX_PAGES pages into [outDir] as <attId>_p<n>.jpg.
     *  Returns (total page count, rendered file names); an empty list on any
     *  failure (encrypted or corrupt PDF). */
    fun render(pdfFile: File, attId: String, outDir: File): Pair<Int, List<String>> {
        val out = ArrayList<String>()
        var total = 0
        try {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { r ->
                    total = r.pageCount
                    val n = Math.min(r.pageCount, MAX_PAGES)
                    // v1.2.8 item 27: big PDFs render at 1216px to keep the
                    // multi-page payload inside normal request limits.
                    val dim = if (r.pageCount > 8) 1216f else MAX_DIM.toFloat()
                    for (i in 0 until n) {
                        r.openPage(i).use { pg ->
                            val w = pg.width
                            val h = pg.height
                            val m = Math.max(w, h)
                            val scale = if (m <= dim / 2) 2f else dim / m
                            val bw = Math.max(1, (w * scale).toInt())
                            val bh = Math.max(1, (h * scale).toInt())
                            // P2-6: the bitmap is recycled in a finally so a
                            // render/compress failure mid-list cannot leak one
                            // ARGB_8888 page per failed attempt.
                            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                            try {
                                Canvas(bmp).drawColor(Color.WHITE)
                                pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val f = File(outDir, attId + "_p" + (i + 1) + ".jpg")
                                FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                                out.add(f.name)
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Store.log("pdf pages render failed: " + (e.message ?: e.javaClass.simpleName))
            for (name in out) try { File(outDir, name).delete() } catch (e2: Exception) {}
            return Pair(0, emptyList())
        }
        // v1.2.6 item 20: the log now shows whether page images were made —
        // "attach extract failed" alone said nothing about the page fallback.
        Store.log("pdf pages: rendered " + out.size + "/" + total + " pages for " + pdfFile.name)
        return Pair(total, out)
    }
}
