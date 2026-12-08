package bd.desertfox.lightchat

import java.util.zip.Deflater

/** v1.3.8 item 43: question-guided page selection for big PDFs — per-stream
 *  text segments from DocText, the ranking/mapping in RagKit, and the
 *  selection guards. Pure JVM: no android.graphics.PdfRenderer here. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    fun flate(data: String): ByteArray {
        val d = Deflater()
        d.setInput(data.toByteArray(Charsets.ISO_8859_1))
        d.finish()
        val buf = ByteArray(65536)
        val n = d.deflate(buf)
        d.end()
        return buf.copyOf(n)
    }

    // A minimal PDF: one FlateDecode content stream per "page".
    fun makePdf(pages: List<String>, objStmText: String? = null): ByteArray {
        val sb = StringBuilder("%PDF-1.4\n")
        var obj = 1
        for (txt in pages) {
            val comp = flate("BT ($txt) Tj ET")
            sb.append(obj).append(" 0 obj<</Length ").append(comp.size)
                .append("/Filter/FlateDecode>>stream")
            sb.append(String(comp, Charsets.ISO_8859_1))
            sb.append("endstream endobj\n")
            obj++
        }
        if (objStmText != null) {
            val comp = flate(objStmText)
            sb.append(obj).append(" 0 obj<</Type/ObjStm/Length ").append(comp.size)
                .append("/Filter/FlateDecode>>stream")
            sb.append(String(comp, Charsets.ISO_8859_1))
            sb.append("endstream endobj\n")
            obj++
        }
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    // ---- segments ----
    val pdf = makePdf(listOf("alpha beta gamma", "delta epsilon", "zeta eta theta"))
    val segs = DocText.extractPdfSegments(pdf, 100_000)
    ck("p1 one segment per content stream", segs?.first?.size == 3)
    ck("p2 plain streams are not objStm", segs?.second == 0)
    ck("p3 extract equals joined segments",
        DocText.extract("t.pdf", pdf) == segs!!.first.joinToString("\n").trim())

    val mixed = makePdf(listOf("alpha beta gamma", "delta epsilon"), "(objstm hello world) Tj")
    val mseg = DocText.extractPdfSegments(mixed, 100_000)
    ck("p4 objStm segment counted", mseg?.first?.size == 3 && mseg?.second == 1)

    val five = makePdf((1..5).map { "page$it words" })
    ck("p5 cap stops extraction early",
        DocText.extractPdfSegments(five, 25)?.first?.size == 2)

    // ---- ranking ----
    val rankedSegs = listOf("sepsis management in adults", "ventilation basics",
        "neonatal sepsis management")
    val ranked = RagKit.rankPages("neonatal sepsis", rankedSegs)
    ck("p6 rare term outranks common one", ranked.firstOrNull() == 2)
    ck("p7 positive scorers all present", ranked.size == 2)

    val ties = RagKit.rankPages("sepsis", listOf("sepsis one", "sepsis two"))
    ck("p8 ties keep document order", ties == listOf(0, 1))

    ck("p9 blank-ish question ranks nothing",
        RagKit.rankPages("ki keno", listOf("alpha", "beta")).isEmpty())

    // ---- mapping ----
    ck("p10 exact when counts match", RagKit.mapToPage(136, 638, 638) == 137)
    val mapped = RagKit.mapToPage(50, 100, 638)
    ck("p11 proportional mapping in bounds", mapped in 300..345)
    ck("p12 maps clamp into range", RagKit.mapToPage(999, 10, 638) == 638)

    // ---- selection ----
    val segs638 = (1..638).map { if (it == 137) "neonatal sepsis management protocol" else "page $it filler words" }
    val sel = RagKit.selectPages("neonatal sepsis", segs638, 638, objStmHeavy = false)
    ck("p13 selection includes intro pages", sel?.contains(1) == true && sel?.contains(2) == true)
    ck("p14 best page selected", sel?.contains(137) == true)
    ck("p15 selection small and ordered", sel != null && sel == sel!!.sorted() && sel.size <= 10 && sel.toSet().size == sel.size)

    val capSel = RagKit.selectPages("sepsis", (1..20).map { "sepsis note $it" }, 20, objStmHeavy = false)
    ck("p16 capped at intro + ranked", capSel != null && capSel!!.size <= RagKit.INTRO_PAGES + RagKit.MAX_RANKED_PAGES)

    ck("p17 objStm-heavy PDF selects nothing",
        RagKit.selectPages("sepsis", listOf("sepsis", "sepsis"), 638, objStmHeavy = true) == null)
    ck("p18 unmatched question selects nothing",
        RagKit.selectPages("zzz qqq", segs638, 638, objStmHeavy = false) == null)
    ck("p19 no pages selects nothing",
        RagKit.selectPages("sepsis", listOf("sepsis"), 0, objStmHeavy = false) == null)

    // ---- contextFor wording ----
    val long = (1..400).joinToString("\n\n") { "paragraph $it about sepsis management details" }
    val block = RagKit.contextFor("what does it say about sepsis", long, "notes.pdf",
        imagesAttached = true)
    ck("p20 images note present", block?.contains("Page images") == true)
    ck("p21 no images note when absent", RagKit.contextFor(
        "what does it say about sepsis", long, "notes.pdf", imagesAttached = false)
        ?.contains("Page images") == false)

    println("TestMain22 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) throw RuntimeException("TestMain22 failed")
}
