package bd.desertfox.lightchat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID

object Attachments {
    const val MAX_DIM = 1568
    const val JPEG_Q = 85
    const val TEXT_CAP = 100_000
    /** P0-5: refuse imports over 50 MB instead of reading them into RAM. */
    const val MAX_IMPORT_BYTES = 50L * 1024 * 1024

    // P1-3: cache extracted text and base64 per Att.id so a PDF/image is
    // not re-read, re-extracted or re-encoded on every send.
    // P1-4: bounded LRU instead of two maps that grow for the whole process.
    private val textCache = object : LinkedHashMap<String, String?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>): Boolean = size > 16
    }
    private val b64Cache = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>): Boolean = size > 16
    }

    private fun readCapped(ins: java.io.InputStream, cap: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = ins.read(buf)
            if (n < 0) break
            total += n
            if (total > cap) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private var appCtx: Context? = null

    fun init(c: Context) {
        appCtx = c.applicationContext
        dir(appCtx!!)
    }

    fun dir(ctx: Context): File {
        val d = File(ctx.filesDir, "attachments")
        if (!d.exists()) d.mkdirs()
        return d
    }

    fun homeDir(): File = dir(appCtx ?: throw IllegalStateException("no ctx"))

    fun extOf(name: String): String {
        val e = name.substringAfterLast('.', "")
        return if (e.isEmpty()) "" else "." + e
    }

    fun stripExt(name: String): String {
        val e = name.substringAfterLast('.', "")
        return if (e.isEmpty()) name else name.substring(0, name.length - e.length - 1)
    }

    fun mimeFromName(name: String): String {
        val e = name.substringAfterLast('.', "").lowercase()
        return when (e) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "txt", "log" -> "text/plain"
            "md" -> "text/markdown"
            "json" -> "application/json"
            "csv", "tsv" -> "text/csv"
            "html", "htm" -> "text/html"
            "xml" -> "text/xml"
            "pdf" -> "application/pdf"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "zip" -> "application/zip"
            else -> ""
        }
    }

    fun isTextLike(mime: String, name: String): Boolean {
        if (mime.startsWith("text/") || mime == "application/json") return true
        val e = name.substringAfterLast('.', "").lowercase()
        return e in setOf("txt", "md", "log", "json", "csv", "tsv", "xml", "html", "htm",
            "kt", "java", "py", "js", "ts", "c", "h", "cpp", "hpp", "cs", "go", "rs", "rb",
            "php", "sh", "bat", "ps1", "yml", "yaml", "toml", "ini", "conf", "properties",
            "gradle", "sql", "r", "swift", "dart", "lua", "srt", "vtt")
    }

    fun sizeLabel(bytes: Long): String {
        if (bytes < 1024) return bytes.toString() + " B"
        if (bytes < 1024 * 1024) return String.format("%.0f KB", bytes / 1024.0)
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }

    /** Import a picked content Uri into the attachments folder. */
    fun importUri(ctx: Context, uri: Uri): Att? {
        try {
            val cr = ctx.contentResolver
            var name = "file"
            var size = -1L
            var mime = cr.getType(uri) ?: ""
            try {
                cr.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0) c.getString(ni)?.let { if (it.isNotBlank()) name = it }
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
            } catch (e: Exception) {}
            if (mime.isBlank()) mime = mimeFromName(name)
            // P0-5: refuse oversized files before reading them into RAM.
            if (size > MAX_IMPORT_BYTES) {
                Store.log("attach too large: " + name + " " + sizeLabel(size) + " (limit 50 MB)")
                return null
            }
            val bytes = cr.openInputStream(uri)?.use { readCapped(it, MAX_IMPORT_BYTES) } ?: return null
            if (size < 0) size = bytes.size.toLong()
            val id = UUID.randomUUID().toString()
            if (mime.startsWith("image/")) {
                val q = Settings.imageQualityParams(Store.settings.imageQuality)
                if (q == null) {
                    // Original: bytes stay exactly as picked (still inside the
                    // 50 MB import cap), name and mime untouched.
                    val f = File(dir(ctx), id + extOf(name))
                    f.writeBytes(bytes)
                    val m = if (mime.isNotBlank()) mime else "image/*"
                    Store.log("attach ok: " + name + " " + sizeLabel(f.length()) + " [image/original]")
                    return Att(id, name, m, f.name, f.length(), "image")
                }
                val isJpeg = mime == "image/jpeg" || mime == "image/jpg"
                if (isJpeg || bytes.size > 3_000_000) {
                    val f = File(dir(ctx), id + ".jpg")
                    if (!downscaleBytesToJpeg(bytes, f, q.first, q.second)) {
                        Store.log("attach decode failed: " + name)
                        return null
                    }
                    return Att(id, stripExt(name) + ".jpg", "image/jpeg", f.name, f.length(), "image")
                }
                val f = File(dir(ctx), id + extOf(name))
                f.writeBytes(bytes)
                val m = if (mime.isNotBlank()) mime else "image/*"
                return Att(id, name, m, f.name, f.length(), "image")
            }
            val f = File(dir(ctx), id + extOf(name))
            f.writeBytes(bytes)
            // PDF/DOCX carry extractable text (see DocText); other non-text
            // files stay "binary" and are never sent as raw bytes.
            val ext = name.substringAfterLast('.', "").lowercase()
            val kind = when {
                isTextLike(mime, name) -> "text"
                ext == "pdf" -> "pdf"
                ext == "docx" -> "docx"
                else -> "binary"
            }
            val m = if (mime.isNotBlank()) mime else "application/octet-stream"
            Store.log("attach ok: " + name + " " + sizeLabel(f.length()) + " [" + kind + "]")
            return Att(id, name, m, f.name, f.length(), kind)
        } catch (e: Exception) {
            Store.log("attach import failed: " + e.message)
            return null
        }
    }

    fun newCameraFile(ctx: Context): Pair<String, File> {
        val id = UUID.randomUUID().toString()
        return Pair(id, File(dir(ctx), id + ".jpg"))
    }

    fun registerCamera(ctx: Context, id: String, f: File): Att {
        try {
            val q = Settings.imageQualityParams(Store.settings.imageQuality)
            if (q != null) {
                val bytes = f.readBytes()
                downscaleBytesToJpeg(bytes, f, q.first, q.second)
            }
        } catch (e: Exception) {
            Store.log("camera normalize failed: " + e.message)
        }
        return Att(id, "photo_" + System.currentTimeMillis() + ".jpg", "image/jpeg",
            f.name, f.length(), "image")
    }

    private fun sampleFor(w: Int, h: Int, maxDim: Int): Int {
        var s = 1
        val m = Math.max(w, h)
        while (m / (s * 2) >= maxDim) s *= 2
        return s
    }

    private fun fit(bmp: Bitmap, maxDim: Int): Bitmap {
        val m = Math.max(bmp.width, bmp.height)
        if (m <= maxDim) return bmp
        val scale = maxDim.toFloat() / m
        return Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
            (bmp.height * scale).toInt().coerceAtLeast(1), true)
    }

    private fun exifRotate(bytes: ByteArray, bmp: Bitmap): Bitmap {
        return try {
            val ex = ExifInterface(ByteArrayInputStream(bytes))
            val o = ex.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            val deg = when (o) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (deg == 0f) bmp
            else {
                val m = Matrix()
                m.postRotate(deg)
                Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }
        } catch (e: Exception) { bmp }
    }

    fun downscaleBytesToJpeg(bytes: ByteArray, out: File, maxDim: Int = MAX_DIM,
                             q: Int = JPEG_Q): Boolean {
        return try {
            val opts = BitmapFactory.Options()
            opts.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth <= 0) return false
            opts.inSampleSize = sampleFor(opts.outWidth, opts.outHeight, maxDim)
            opts.inJustDecodeBounds = false
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return false
            val rotated = exifRotate(bytes, bmp)
            val target = fit(rotated, maxDim)
            FileOutputStream(out).use { target.compress(Bitmap.CompressFormat.JPEG, q, it) }
            if (target != bmp) bmp.recycle()
            true
        } catch (e: Exception) {
            Store.log("jpeg encode failed: " + e.message)
            false
        }
    }

    fun readTextCap(f: File, cap: Int = TEXT_CAP): String {
        return try {
            if (!f.exists()) return ""
            val n = minOf(f.length(), cap.toLong()).toInt()
            if (n <= 0) return ""
            FileInputStream(f).use { readStreamCap(it, n) }
        } catch (e: Exception) { "" }
    }

    /** Bug-fix round Dec 16 (static review): a single InputStream.read() may
     *  legitimately return fewer bytes than asked even when more are coming,
     *  which silently truncated an attachment's text mid-way. Loop until EOF
     *  or the cap is filled. Internal so the JVM suite can feed a stream
     *  that returns 1 byte per read. */
    internal fun readStreamCap(ins: java.io.InputStream, n: Int): String {
        if (n <= 0) return ""
        val bytes = ByteArray(n)
        var off = 0
        while (off < n) {
            val rd = ins.read(bytes, off, n - off)
            if (rd < 0) break
            off += rd
        }
        return String(bytes, 0, off, Charsets.UTF_8)
    }

    /** Append a PDF/DOCX attachment's extracted text, or a failure note.
     *  v1.2.4 item 17: a PDF with no extractable text (a scan) renders its
     *  pages to images for a vision model, the way ChatGPT reads a PDF. */
    private fun appendExtracted(sb: StringBuilder, a: Att, pagesAllowed: Boolean = false,
                                question: String = "") {
        val txt = extractCached(a)
        // v1.2.8 item 27: broken-encoding PDFs extract GIBBERISH (subset fonts
        // with no usable ToUnicode maps); the model then reads scrambled text
        // and gives up ("the text is scrambled"). Unreadable text now takes the
        // page-image path — the garbage is never sent.
        val garbled = txt != null && DocText.looksGarbled(txt)
        if (sb.isNotEmpty()) sb.append("\n\n")
        if (txt.isNullOrBlank() || garbled) {
            if (a.kind == "pdf" && pagesAllowed) {
                val r = pagesFor(a)
                if (r.second.isNotEmpty()) {
                    a.sentPages = true
                    sb.append("[Attached file: ").append(a.name).append(", ")
                        .append(sizeLabel(a.size)).append(" — ")
                    if (garbled) sb.append("the document's embedded text is unreadable (broken font encoding)")
                    else sb.append("scanned PDF with no extractable text")
                    sb.append(". ")
                    if (r.first > r.second.size)
                        sb.append("First ").append(r.second.size).append(" of ").append(r.first).append(" ")
                    else
                        sb.append(r.second.size).append(" ")
                    sb.append("page(s) attached below as image(s); read the text from them.]")
                    return
                }
            }
            if (garbled) {
                sb.append("[Attached file: ").append(a.name).append(", ")
                    .append(sizeLabel(a.size))
                    .append(" — the document's embedded text is unreadable (broken font encoding)")
                if (a.kind == "pdf") sb.append("; page images could not be rendered")
                sb.append("]")
                Store.log("attach extract garbled: " + a.name)
                return
            }
            sb.append("[Attached file: ").append(a.name).append(", ")
                .append(sizeLabel(a.size)).append(" — text could not be extracted")
            if (a.kind == "pdf") sb.append(" (a scanned PDF? it needs a vision-capable model)")
            sb.append("]")
            Store.log("attach extract failed: " + a.name)
        } else {
            // Item 14: a long document is chunked and only the excerpts that
            // match the question are sent; short texts and blank questions
            // keep the old whole-text behaviour (RagKit returns null).
            // v1.3.8 item 43: for a long PDF the pages whose text best
            // matches the question are also rendered as page images, so
            // tables and figures from anywhere in the document are seen,
            // not just the first pages a scanned PDF gets.
            var imagesAttached = false
            if (a.kind == "pdf" && pagesAllowed && question.isNotBlank() &&
                txt.length > RagKit.WHOLE_TEXT_MAX) {
                val segs = segmentsFor(a)
                if (segs != null) {
                    // v1.3.9: segments are real per-page text now, so the
                    // count is exact — no renderer probe needed.
                    val total = segs.first.size
                    if (total > 0) {
                        if (a.totalPages <= 0) a.totalPages = total
                        val sel = RagKit.selectPages(question, segs.first, total, false)
                        if (sel != null) {
                            val r = pagesFor(a, sel)
                            if (r.second.isNotEmpty()) { a.sentPages = true; imagesAttached = true }
                        }
                    }
                }
            }
            val rag = RagKit.contextFor(question, txt, a.name, imagesAttached)
            if (rag != null) {
                sb.append(rag)
            } else {
                sb.append("[Attached file: ").append(a.name).append("]\n").append(txt)
                if (txt.length >= TEXT_CAP)
                    sb.append("\n[... file truncated at ").append(TEXT_CAP / 1000).append(" KB]")
            }
        }
    }

    /** Page images for a scanned PDF, rendered once and cached on the Att.
     *  v1.3.8 item 43: with [pages] set, the cached render is reused only
     *  when it covers exactly those pages; a new question re-selects, and
     *  stale page files from the earlier selection are removed. */
    private fun pagesFor(a: Att, pages: List<Int>? = null): Pair<Int, List<String>> {
        val f = File(homeDir(), a.path)
        if (!f.exists()) return Pair(0, emptyList())
        if (pages == null) {
            if (a.pagePaths.isNotEmpty() && a.pagePaths.all { File(homeDir(), it).exists() })
                return Pair(if (a.totalPages > 0) a.totalPages else a.pagePaths.size, a.pagePaths)
        } else {
            val have = a.pagePaths.mapNotNull {
                it.substringAfterLast("_p", "").substringBefore('.').toIntOrNull() }
            if (have.sorted() == pages && a.pagePaths.all { File(homeDir(), it).exists() })
                return Pair(if (a.totalPages > 0) a.totalPages else pages.size, a.pagePaths)
            for (p in a.pagePaths) try { File(homeDir(), p).delete() } catch (e: Exception) {}
            a.pagePaths.clear()
        }
        val r = PdfPages.render(f, a.id, homeDir(), pages)
        a.pagePaths.clear()
        a.pagePaths.addAll(r.second)
        a.totalPages = r.first
        return r
    }

    /** v1.3.9: per-page text of a PDF (DocPdf page-tree walk), cached per
     *  Att.id. The cap is much larger than the send cap: ranking pages
     *  anywhere in the document needs the whole document's text. The Int is
     *  a legacy objStm counter kept for the cache shape; it is always 0. */
    private val segCache = HashMap<String, Pair<List<String>, Int>>()
    private fun segmentsFor(a: Att): Pair<List<String>, Int>? {
        segCache[a.id]?.let { return it }
        val bytes = try {
            val f = File(homeDir(), a.path)
            if (f.exists()) f.readBytes() else null
        } catch (e: Exception) { null }
        if (bytes == null) return null
        val pages = DocText.extractPdfPages(bytes, 1_500_000) ?: return null
        val p = Pair(pages, 0)
        segCache[a.id] = p
        return p
    }

    /** Extracted text for a PDF/DOCX attachment, cached per Att.id (P1-3). */
    private fun extractCached(a: Att): String? {
        if (textCache.containsKey(a.id)) return textCache[a.id]
        val f = File(homeDir(), a.path)
        val bytes = try {
            if (f.exists()) f.readBytes() else null
        } catch (e: Exception) {
            null
        }
        val txt = if (bytes != null) DocText.extract(a.name, bytes) else null
        textCache[a.id] = txt
        return txt
    }

    /** Base64 of an image attachment file, cached per Att.id (P1-3). */
    private fun b64Cached(a: Att): String? {
        b64Cache[a.id]?.let { return it }
        return try {
            val f = File(homeDir(), a.path)
            val b64 = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
            b64Cache[a.id] = b64
            b64
        } catch (e: Exception) {
            Store.log("attach read failed: " + a.name)
            null
        }
    }

    /** OpenAI-compatible content for a user message that carries attachments.
     *  v1.2.4 item 17: [vision] gates the scanned-PDF page-image path and
     *  [allowPages] lets a send retry without the rendered pages. */
    private fun appendParts(sb: StringBuilder, m: Msg, vision: Boolean, allowPages: Boolean) {
        if (m.content.isNotBlank()) sb.append(m.content)
        for (a in m.atts) when (a.kind) {
            "text" -> {
                val f = File(homeDir(), a.path)
                val txt = readTextCap(f)
                if (sb.isNotEmpty()) sb.append("\n\n")
                sb.append("[Attached file: ").append(a.name).append("]\n").append(txt)
                if (f.length() > TEXT_CAP)
                    sb.append("\n[... file truncated at ").append(TEXT_CAP / 1000).append(" KB]")
            }
            "binary" -> {
                // Attachments saved by v0.3.3 as "binary" may still be a PDF/DOCX:
                // try extraction for those, otherwise say the content was not sent.
                val ext = a.name.substringAfterLast('.', "").lowercase()
                if (ext == "pdf" || ext == "docx") appendExtracted(sb, a, vision && allowPages, m.content)
                else {
                    if (sb.isNotEmpty()) sb.append("\n\n")
                    sb.append("[Attached file: ").append(a.name).append(", ")
                        .append(sizeLabel(a.size)).append(" — binary content not sent]")
                }
            }
            "pdf", "docx" -> appendExtracted(sb, a, allowPages, m.content)
        }
    }

    /** v1.4.6 item 69: plain-text rendering of a message that carries
     *  attachments, for providers that reject array content ("messages[N]
     *  .content must be a string"). Images are dropped — a note says so. */
    fun contentString(m: Msg, allowPages: Boolean = true): String {
        val sb = StringBuilder()
        appendParts(sb, m, true, allowPages)
        var imgs = m.atts.count { it.kind == "image" }
        if (allowPages) for (a in m.atts) if (a.kind == "pdf") imgs += a.pagePaths.size
        if (imgs > 0) sb.append("\n[").append(imgs)
            .append(" image(s) in this message were not sent — this provider accepts plain text only]")
        return sb.toString()
    }

    fun buildContent(m: Msg, vision: Boolean = true, allowPages: Boolean = true): JSONArray {
        val sb = StringBuilder()
        appendParts(sb, m, vision, allowPages)
        val arr = JSONArray()
        arr.put(JSONObject().put("type", "text").put("text", sb.toString()))
        for (a in m.atts) if (a.kind == "image") {
            val b64 = b64Cached(a) ?: continue
            arr.put(JSONObject().put("type", "image_url")
                .put("image_url", JSONObject().put("url", "data:" + a.mime + ";base64," + b64)))
        }
        // v1.2.4 item 17: the rendered pages of a scanned PDF ride along as images.
        // v1.3.8 item 43: allowPages=false (the retry after a provider
        // rejected the images) must not re-attach the pages either.
        for (a in m.atts) if (a.kind == "pdf" && allowPages) for (pg in a.pagePaths) {
            val b64 = b64Cached(Att(pg, pg, "image/jpeg", pg, 0, "image")) ?: continue
            arr.put(JSONObject().put("type", "image_url")
                .put("image_url", JSONObject().put("url", "data:image/jpeg;base64," + b64)))
        }
        return arr
    }

    // P1-1: thumbnail cache — thumbs were decoded from disk on the UI thread
    // on every repaint.
    // v1.4.6: lazy so the JVM test suite can touch Attachments.contentString
    // without the android.util stubs blowing up the object's class init.
    private val thumbCache: android.util.LruCache<String, android.graphics.Bitmap> by lazy {
        android.util.LruCache<String, android.graphics.Bitmap>(16)
    }

    /** Small bitmap for bubble/chip thumbnails; null when the file is missing. */
    fun thumb(path: String, px: Int): android.graphics.Bitmap? {
        val key = path + "@" + px
        try { thumbCache.get(key)?.let { return it } } catch (e: Exception) {}
        return try {
            val f = File(homeDir(), path)
            if (!f.exists()) return null
            val opts = BitmapFactory.Options()
            opts.inJustDecodeBounds = true
            BitmapFactory.decodeFile(f.absolutePath, opts)
            if (opts.outWidth <= 0) return null
            var s = 1
            while (Math.max(opts.outWidth, opts.outHeight) / (s * 2) >= px) s *= 2
            opts.inSampleSize = s
            opts.inJustDecodeBounds = false
            val bmp = BitmapFactory.decodeFile(f.absolutePath, opts)
            if (bmp != null) try { thumbCache.put(key, bmp) } catch (e: Exception) {}
            bmp
        } catch (e: Exception) { null }
    }

    fun deleteAtt(a: Att) {
        textCache.remove(a.id)
        b64Cache.remove(a.id)
        try { File(homeDir(), a.path).delete() } catch (e: Exception) {}
    }

    fun deleteAtts(list: List<Att>) {
        for (a in list) deleteAtt(a)
    }
}
