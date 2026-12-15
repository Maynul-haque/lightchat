package bd.desertfox.lightchat

import kotlin.system.exitProcess

/** Muse residual group-5 (shared items): 55 cumulative docx drain budget,
 *  78 search sees past the 100k doc cap, 43 StreamState snapshot one-pass. */

private var t65pass = 0
private var t65fail = 0
private fun ck(c: Boolean, m: String) {
    if (c) t65pass++ else { t65fail++; println("FAIL " + m) }
}

fun main() {
    // ---- item 55: the cumulative drain budget fails extraction cleanly
    val bos = java.io.ByteArrayOutputStream()
    java.util.zip.ZipOutputStream(bos).use { z ->
        z.putNextEntry(java.util.zip.ZipEntry("zz.bin"))
        z.write(ByteArray(4096)); z.closeEntry()
        z.putNextEntry(java.util.zip.ZipEntry("word/document.xml"))
        z.write("<w:document><w:body><w:p><w:r><w:t>hello drain</w:t></w:r></w:p></w:body></w:document>"
            .toByteArray()); z.closeEntry()
    }
    val bytes = bos.toByteArray()
    DocText.DRAIN_TOTAL_CAP_BYTES = 1024
    val over = DocText.extract("t.docx", bytes)
    DocText.DRAIN_TOTAL_CAP_BYTES = 128L * 1024 * 1024
    ck(over == null, "cumulative drain over budget fails cleanly")
    val ok = DocText.extract("t.docx", bytes)
    ck(ok != null && ok!!.contains("hello drain"), "normal docx still extracts")

    // ---- item 78: the search cap clears the chat cap
    ck(Attachments.SEARCH_DOC_TEXT_CAP > Attachments.TEXT_CAP,
        "search doc cap above the chat-context cap")
    ck(Attachments.MAX_DOC_BYTES == 32L * 1024 * 1024, "doc extraction size guard on file")

    // ---- item 43: StreamState snapshot builds the visible text once and
    // still cuts a trailing partial marker
    val seen = HashSet<String>()
    val st = MemKit.StreamState(seen)
    st.append("hello [[memory: likes tea]] world")
    val (vis1, fresh1) = st.snapshot()
    ck(fresh1.size == 1 && fresh1[0] == "likes tea", "stream marker drained once")
    ck(vis1.contains("hello") && !vis1.contains("[[memory"), "marker stripped from visible")
    st.append(" more [[memo")
    val (vis2, fresh2) = st.snapshot()
    ck(fresh2.isEmpty(), "no new markers while partial")
    // The design: a trailing PARTIAL marker stays hidden from the visible
    // text while streaming; the raw tail still carries it until it completes.
    ck(!vis2.contains("[["), "partial marker stays hidden while streaming")
    ck(vis2.endsWith("more "), "visible prose survives the partial cut")
    st.append("ry: late]] done")
    val (vis3, fresh3) = st.snapshot()
    ck(fresh3.size == 1 && fresh3[0] == "late", "split marker drains after completion")
    ck(!vis3.contains("[[memo"), "completed split marker stripped")

    println("TestMain65 TOTAL: " + t65pass + " PASS, " + t65fail + " FAIL")
    if (t65fail > 0) exitProcess(1)
}
