package bd.desertfox.lightchat

import android.app.Activity
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import org.json.JSONArray
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toolbar
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
/* Item 8: MainActivity split — attachments. Pure structure move, no behaviour
 * change: these are the same method bodies as extension functions on
 * MainActivity so every private member stays reachable via `internal`. */

internal fun MainActivity.urisFrom(data: android.content.Intent?): List<android.net.Uri> {
    val out = ArrayList<android.net.Uri>()
    val clip = data?.clipData
    if (clip != null) for (i in 0 until clip.itemCount) out.add(clip.getItemAt(i).uri)
    else data?.data?.let { out.add(it) }
    return out
}

internal fun MainActivity.importMany(uris: List<android.net.Uri>) {
    if (uris.isEmpty()) return
    Thread {
        val got = ArrayList<Att>()
        for (u in uris) Attachments.importUri(this, u)?.let { got.add(it) }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread  // P0-10
            Store.log("attach imported: " + got.size + " file(s)")
            pendingAtts.addAll(got)
            refreshChips()
        }
    }.start()
}

internal fun MainActivity.refreshChips() {
    chipsRow.removeAllViews()
    if (pendingAtts.isEmpty()) { chipsScroll.visibility = View.GONE; return }
    chipsScroll.visibility = View.VISIBLE
    for (a in pendingAtts) chipsRow.addView(chipView(a))
    chipsScroll.post { chipsScroll.fullScroll(android.view.View.FOCUS_RIGHT) }
}

internal fun MainActivity.chipView(a: Att): View {
    val row = LinearLayout(this)
    row.orientation = LinearLayout.HORIZONTAL
    row.gravity = Gravity.CENTER_VERTICAL
    row.background = Ui.round(Ui.SURFACE, 12f)
    row.setPadding(Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4))
    if (a.kind == "image") {
        val iv = android.widget.ImageView(this)
        iv.setImageBitmap(Attachments.thumb(a.path, 72))
        iv.setOnClickListener { viewImageDialog(a) }
        row.addView(iv, LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)))
    } else {
        row.addView(Ui.tv(this, "\uD83D\uDCC4", 15f, Ui.TEXT))
    }
    val name = Ui.tv(this, a.name, 12f, Ui.TEXT)
    name.maxWidth = Ui.dp(this, 110)
    name.setSingleLine(true)
    name.ellipsize = android.text.TextUtils.TruncateAt.END
    val nlp = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    nlp.marginStart = Ui.dp(this, 5)
    row.addView(name, nlp)
    val x = Ui.tv(this, "✕", 14f, Ui.DIM)
    x.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 2), 0)
    x.setOnClickListener { pendingAtts.remove(a); Attachments.deleteAtt(a); refreshChips() }
    row.addView(x)
    val lp = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    lp.marginEnd = Ui.dp(this, 6)
    return row
}

internal fun MainActivity.viewImageDialog(a: Att) {
    val f = java.io.File(Attachments.dir(this), a.path)
    if (!f.exists()) { Ui.toast(this, "File missing"); return }
    viewFileImageDialog(a.name, f.absolutePath)
}

internal fun MainActivity.decodeSample(path: String, maxPx: Int): android.graphics.Bitmap? {
    val opts = android.graphics.BitmapFactory.Options()
    opts.inJustDecodeBounds = true
    android.graphics.BitmapFactory.decodeFile(path, opts)
    if (opts.outWidth <= 0) return null
    var smp = 1
    while (Math.max(opts.outWidth, opts.outHeight) / (smp * 2) >= maxPx) smp *= 2
    opts.inSampleSize = smp
    opts.inJustDecodeBounds = false
    return android.graphics.BitmapFactory.decodeFile(path, opts)
}

internal fun MainActivity.viewFileImageDialog(name: String, absPath: String) {
    // v0.6.0: decode off the UI thread (was a blocking decode in the
    // dialog call). The dialog opens once the bitmap is ready.
    Thread {
        val bmp = decodeSample(absPath, 1600)
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread  // P0-10: a dialog on a finished Activity throws BadTokenException
            if (bmp == null) { Ui.toast(this, "Could not decode image"); return@runOnUiThread }
            val iv = android.widget.ImageView(this)
            iv.setImageBitmap(bmp)
            iv.adjustViewBounds = true
            val mime = Attachments.mimeFromName(name).ifEmpty { "image/png" }
            val b = android.app.AlertDialog.Builder(this)
            b.setTitle(name).setView(iv)
            b.setPositiveButton("Close", null)
            b.setNeutralButton("Share") { _, _ -> shareFile(name, mime, absPath) }
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                b.setNegativeButton("Save") { _, _ -> saveImageFileToGallery(name, absPath) }
            }
            Dialogs.beautify(b.show())
        }
    }.start()
}

internal fun MainActivity.viewBitmapDialog(name: String, bmp: android.graphics.Bitmap) {
    try {
        val f = java.io.File(OutputKit.cacheDir(this), "share_" + System.currentTimeMillis() + ".png")
        java.io.FileOutputStream(f).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 95, it) }
        viewFileImageDialog(name, f.absolutePath)
    } catch (e: Exception) { Ui.toast(this, "Could not show image") }
}

/** Full-size view of an image the model produced. */
internal fun MainActivity.viewOutputImage(alt: String, url: String) {
    val nm = alt.ifBlank { "image" }
    if (url.startsWith("data:")) {
        // P0-6: decode off the UI thread (was a blocking full-res decode).
        OutputKit.loadDataUrl(this, url, 1600) { b ->
            if (b == null) Ui.toast(this, "Could not decode image")
            else viewBitmapDialog(nm, b)
        }
        return
    }
    val cached = OutputKit.cacheFile(this, url)
    if (cached.exists() && cached.length() > 0) {
        viewFileImageDialog(nm, cached.absolutePath)
        return
    }
    Ui.toast(this, "Loading image…")
    OutputKit.download(this, url) { f ->
        if (f == null) Ui.toast(this, "Image load failed")
        else viewFileImageDialog(nm, f.absolutePath)
    }
}

internal fun MainActivity.saveImageFileToGallery(name: String, absPath: String) {
    if (android.os.Build.VERSION.SDK_INT < 29) { Ui.toast(this, "Needs Android 10+"); return }
    try {
        val values = android.content.ContentValues()
        values.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
        values.put(android.provider.MediaStore.Images.Media.MIME_TYPE,
            Attachments.mimeFromName(name).ifEmpty { "image/png" })
        values.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/LightChat")
        val u = contentResolver.insert(
            android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (u == null) { Ui.toast(this, "Save failed"); return }
        contentResolver.openOutputStream(u)?.use { os ->
            java.io.FileInputStream(absPath).use { it.copyTo(os) }
        }
        Ui.toast(this, "Saved to Pictures/LightChat")
    } catch (e: Exception) { Ui.toast(this, "Save failed: " + e.message) }
}

internal fun MainActivity.saveImageToGallery(a: Att) {
    saveImageFileToGallery(a.name, java.io.File(Attachments.dir(this), a.path).absolutePath)
}

internal fun MainActivity.downloadAndOpen(url: String) {
    Ui.toast(this, "Downloading…")
    OutputKit.download(this, url) { f ->
        if (f == null) { Ui.toast(this, "Download failed (see Logs)"); return@download }
        val rel = f.absolutePath.removePrefix(filesDir.absolutePath + "/")
        val uri = android.net.Uri.parse("content://bd.desertfox.lightchat.files/" + rel)
        val i = android.content.Intent(android.content.Intent.ACTION_VIEW)
        i.setDataAndType(uri, Attachments.mimeFromName(f.name).ifEmpty { "application/octet-stream" })
        i.clipData = android.content.ClipData.newRawUri(f.name, uri)
        i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { startActivity(i) }
        catch (e: Exception) { Ui.toast(this, "Saved " + f.name + " — no app to open it") }
    }
}

internal fun MainActivity.saveCodeAsFile(code: String, lang: String) {
    // v0.6.0: the extension comes from the model's lang string — sanitise
    // it to [a-z0-9] (max 6) so "../" can never escape the downloads dir.
    val ext = when (lang.trim().lowercase()) {
        "kotlin", "kt" -> "kt"; "java" -> "java"; "python", "py" -> "py"
        "javascript", "js" -> "js"; "typescript", "ts" -> "ts"; "json" -> "json"
        "html" -> "html"; "css" -> "css"; "xml" -> "xml"
        "bash", "sh", "shell" -> "sh"; "c" -> "c"; "cpp", "c++" -> "cpp"
        "sql" -> "sql"; "markdown", "md" -> "md"; "yaml", "yml" -> "yml"
        "" -> "txt"
        else -> lang.trim().lowercase()
            .filter { it in 'a'..'z' || it in '0'..'9' }.take(6).ifEmpty { "txt" }
    }
    try {
        val f = java.io.File(OutputKit.downloadsDir(this),
            System.currentTimeMillis().toString() + "_snippet." + ext)
        f.writeText(code)
        Ui.toast(this, "Saved " + f.name)
        Store.log("code saved: " + f.name + " " + Attachments.sizeLabel(f.length()))
    } catch (e: Exception) { Ui.toast(this, "Save failed: " + e.message) }
}

/** Wishlist item 9: write a reply to the downloads dir as .md (the
 *  markdown source, unchanged) or .docx (DocxWriter conversion). The
 *  filename comes from the reply's first line via the chat-export
 *  slugger, capped, so it is readable and filesystem-safe. */
internal fun MainActivity.saveReplyFile(m: Msg, format: String) {
    try {
        val first = m.content.split('\n').firstOrNull { it.isNotBlank() } ?: "reply"
        val stem = ChatExport.slug(first.trim().take(40)).ifEmpty { "reply" }
        val name = stem + "." + format
        val f = java.io.File(OutputKit.downloadsDir(this), name)
        if (format == "docx") f.writeBytes(DocxWriter.build(m.content))
        else f.writeText(m.content)
        Ui.toast(this, "Saved " + f.name)
        Store.log("reply saved: " + f.name + " " + Attachments.sizeLabel(f.length()))
    } catch (e: Exception) { Ui.toast(this, "Save failed: " + e.message) }
}

internal fun MainActivity.shareAtt(a: Att) {
    shareFile(a.name, a.mime, java.io.File(Attachments.dir(this), a.path).absolutePath)
}

internal fun MainActivity.shareFile(name: String, mime: String, absPath: String) {
    val rel = absPath.removePrefix(filesDir.absolutePath + "/")
    val uri = android.net.Uri.parse("content://bd.desertfox.lightchat.files/" + rel)
    val i = android.content.Intent(android.content.Intent.ACTION_SEND)
    i.type = mime
    i.putExtra(android.content.Intent.EXTRA_STREAM, uri)
    i.clipData = android.content.ClipData.newRawUri(name, uri)
    i.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { startActivity(android.content.Intent.createChooser(i, "Share " + name)) }
    catch (e: Exception) { Ui.toast(this, "No app to share with") }
}

