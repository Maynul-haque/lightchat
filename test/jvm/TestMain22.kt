package bd.desertfox.lightchat

import java.util.zip.Deflater

/** v1.3.9 item 44: DocPdf — the RikkaHub-style parser (page tree, font
 *  decoding with ToUnicode/Differences, ObjStm expansion) is the app's ONLY
 *  PDF text path now; the old scan-the-bytes extractor is gone. These tests
 *  build real structured PDFs (catalog, page tree, fonts, ToUnicode CMap)
 *  and check per-page text, ordering and fallbacks; plus the RagKit
 *  ranking/mapping/selection checks. Pure JVM. */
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

    fun objText(num: Int, body: String): String = "$num 0 obj $body endobj\n"

    fun flateStreamObj(num: Int, extraDict: String, data: String): String {
        val comp = flate(data)
        val sb = StringBuilder("$num 0 obj<</Length ${comp.size}$extraDict>>stream")
        sb.append(String(comp, Charsets.ISO_8859_1))
        sb.append("endstream endobj\n")
        return sb.toString()
    }

    val ISO = Charsets.ISO_8859_1

    // A structured 3-page PDF: WinAnsi simple font, Type0 Identity-H font
    // with a ToUnicode CMap, and a simple font with a /Differences override.
    val pdfA = buildString {
        append("%PDF-1.4\n")
        append(objText(1, "<</Type/Catalog/Pages 2 0 R>>"))
        append(objText(2, "<</Type/Pages/Kids[3 0 R 4 0 R 5 0 R]/Count 3>>"))
        append(objText(3, "<</Type/Page/Parent 2 0 R/Contents 6 0 R/Resources<</Font<</F1 9 0 R>>>>>>"))
        append(objText(4, "<</Type/Page/Parent 2 0 R/Contents 7 0 R/Resources<</Font<</F2 10 0 R>>>>>>"))
        append(objText(5, "<</Type/Page/Parent 2 0 R/Contents 8 0 R/Resources<</Font<</F3 11 0 R>>>>>>"))
        append(flateStreamObj(6, "/Filter/FlateDecode",
            "BT /F1 12 Tf 72 720 Td (Hello WinAnsi can\u0092t) Tj ET"))
        append(flateStreamObj(7, "/Filter/FlateDecode",
            "BT /F2 12 Tf 72 700 Td <00410042> Tj 0 -20 Td <00620063> Tj ET"))
        append(flateStreamObj(8, "/Filter/FlateDecode",
            "BT /F3 12 Tf 72 700 Td (x\u0041y) Tj 0 -20 Td (second line) Tj ET"))
        append(objText(9, "<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>"))
        append(objText(10, "<</Type/Font/Subtype/Type0/BaseFont/Test/Encoding/Identity-H/DescendantFonts[13 0 R]/ToUnicode 12 0 R>>"))
        append(objText(11, "<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Differences[65 /agrave]>>"))
        append(flateStreamObj(12, "/Filter/FlateDecode",
            "/CIDInit /ProcSet findresource begin\nbeginbfchar\n<0041> <0041>\n<0042> <0042>\nendbfchar\nbeginbfrange\n<0061> <0063> <0061>\nendbfrange\nend"))
        append(objText(13, "<</Type/Font/Subtype/CIDFontType2/BaseFont/Test/CIDSystemInfo<</Registry (Adobe) /Ordering (Identity) /Supplement 0>>>>"))
        append("trailer<</Root 1 0 R>>\n%%EOF")
    }.toByteArray(ISO)

    val pagesA = DocText.extractPdfPages(pdfA, 100_000)
    ck("p1 three pages in tree order", pagesA?.size == 3)
    ck("p2 WinAnsi high byte decoded (cp1252 quote)",
        pagesA?.get(0)?.contains("Hello WinAnsi") == true &&
        pagesA[0].contains("can\u2019t"))
    ck("p3 Type0 hex strings via ToUnicode (bfchar + bfrange)",
        pagesA?.get(1)?.contains("AB") == true && pagesA[1].contains("bc"))
    ck("p4 Td line break becomes newline", pagesA?.get(1)?.contains('\n') == true)
    ck("p5 /Differences glyph name decoded",
        pagesA?.get(2)?.contains("x\u00E0y") == true && pagesA[2].contains("second line"))
    ck("p6 extract joins pages", DocText.extract("t.pdf", pdfA)
        ?.contains("AB") == true && DocText.extract("t.pdf", pdfA)!!.contains("x\u00E0y"))

    // ObjStm: the Type0 font dict and its descendant live inside a compressed
    // object stream; the parser must expand it before decoding page 1.
    val fontDict = "<</Type/Font/Subtype/Type0/BaseFont/Test/Encoding/Identity-H/DescendantFonts[13 0 R]/ToUnicode 12 0 R>>"
    val descDict = "<</Type/Font/Subtype/CIDFontType2/BaseFont/Test/CIDSystemInfo<</Registry (Adobe) /Ordering (Identity)>>>>"
    val stmHeader = "10 0 13 ${fontDict.length} "
    val pdfB = buildString {
        append("%PDF-1.4\n")
        append(objText(1, "<</Type/Catalog/Pages 2 0 R>>"))
        append(objText(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>"))
        append(objText(3, "<</Type/Page/Parent 2 0 R/Contents 6 0 R/Resources<</Font<</F2 10 0 R>>>>>>"))
        append(flateStreamObj(6, "/Filter/FlateDecode", "BT /F2 12 Tf 72 700 Td <00410042> Tj ET"))
        append(flateStreamObj(12, "/Filter/FlateDecode", "beginbfchar\n<0041> <0041>\n<0042> <0042>\nendbfchar"))
        append(flateStreamObj(20, "/Type/ObjStm/N 2/First ${stmHeader.length}/Filter/FlateDecode",
            stmHeader + fontDict + descDict))
        append("trailer<</Root 1 0 R>>")
    }.toByteArray(ISO)
    val pagesB = DocText.extractPdfPages(pdfB, 100_000)
    ck("p7 ObjStm-expanded font resolves", pagesB?.size == 1 && pagesB[0].contains("AB"))

    // No catalog: nothing readable → null all the way through.
    val pdfC = (objText(1, "<</Type/Pages/Kids[]>>") +
        flateStreamObj(2, "/Filter/FlateDecode", "BT (nope) Tj ET")).toByteArray(ISO)
    ck("p8 no catalog gives null",
        DocText.extractPdfPages(pdfC, 100_000) == null && DocText.extract("t.pdf", pdfC) == null)

    // Encrypted: refused before any parsing.
    val pdfD = pdfA.toString(Charsets.ISO_8859_1).replace("%%EOF", "trailer<</Encrypt 99 0 R>>%%EOF")
        .toByteArray(ISO)
    ck("p9 encrypted gives null", DocText.extractPdfPages(pdfD, 100_000) == null)

    // Cap: the budget stops the text, never the page structure.
    val capped = DocText.extractPdfPages(pdfA, 25)
    ck("p10 cap stops text early", capped != null &&
        capped.sumOf { it.length } in 1..30)

    // Blank page keeps its slot in the per-page list.
    val pdfE = buildString {
        append("%PDF-1.4\n")
        append(objText(1, "<</Type/Catalog/Pages 2 0 R>>"))
        append(objText(2, "<</Type/Pages/Kids[3 0 R 4 0 R]/Count 2>>"))
        append(objText(3, "<</Type/Page/Parent 2 0 R/Contents 5 0 R/Resources<</Font<</F1 6 0 R>>>>>>"))
        append(objText(4, "<</Type/Page/Parent 2 0 R/Contents 7 0 R/Resources<</Font<</F1 6 0 R>>>>>>"))
        append(objText(6, "<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>"))
        append(flateStreamObj(5, "/Filter/FlateDecode", "BT /F1 12 Tf 72 720 Td (only text) Tj ET"))
        append(flateStreamObj(7, "/Filter/FlateDecode", ""))
        append("trailer<</Root 1 0 R>>")
    }.toByteArray(ISO)
    val pagesE = DocText.extractPdfPages(pdfE, 100_000)
    ck("p11 blank page keeps its slot", pagesE?.size == 2 && pagesE!![1].isEmpty())

    // TJ kerning gap and Tm positioning still produce text.
    val pdfTj = buildString {
        append("%PDF-1.4\n")
        append(objText(1, "<</Type/Catalog/Pages 2 0 R>>"))
        append(objText(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>"))
        append(objText(3, "<</Type/Page/Parent 2 0 R/Contents 4 0 R/Resources<</Font<</F1 9 0 R>>>>>>"))
        append(objText(9, "<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>"))
        append(flateStreamObj(4, "/Filter/FlateDecode",
            "BT /F1 12 Tf 1 0 0 1 72 720 Tm [(wor) -180 (d)] TJ 1 0 0 1 72 700 Tm (tm line) Tj ET"))
        append("trailer<</Root 1 0 R>>")
    }.toByteArray(ISO)
    val pagesTj = DocText.extractPdfPages(pdfTj, 100_000)
    ck("p12 TJ array + Tm text", pagesTj?.get(0)?.contains("wor d") == true &&
        pagesTj[0].contains("tm line"))

    // Selection on REAL per-page text: exact page hits, no approximation.
    val pdfF = buildString {
        append("%PDF-1.4\n")
        append(objText(1, "<</Type/Catalog/Pages 2 0 R>>"))
        append(objText(2, "<</Type/Pages/Kids[3 0 R 4 0 R 5 0 R 6 0 R 7 0 R]/Count 5>>"))
        for (i in 3..7) append(objText(i,
            "<</Type/Page/Parent 2 0 R/Contents ${i + 5} 0 R/Resources<</Font<</F1 9 0 R>>>>>>"))
        append(objText(9, "<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>"))
        val texts = listOf("intro chapter", "filler words one", "filler words two",
            "neonatal sepsis management protocol", "outro chapter")
        for (k in texts.indices) append(flateStreamObj(8 + k, "/Filter/FlateDecode",
            "BT /F1 12 Tf 72 720 Td (${texts[k]}) Tj ET"))
        append("trailer<</Root 1 0 R>>")
    }.toByteArray(ISO)
    val segsF = DocText.extractPdfPages(pdfF, 100_000)!!
    val selF = RagKit.selectPages("neonatal sepsis", segsF, segsF.size, false)
    ck("p13 real-page selection hits the right page",
        selF?.contains(4) == true && selF?.contains(1) == true)

    // ---- ranking ----
    val rankedSegs = listOf("sepsis management in adults", "ventilation basics",
        "neonatal sepsis management")
    val ranked = RagKit.rankPages("neonatal sepsis", rankedSegs)
    ck("p14 rare term outranks common one", ranked.firstOrNull() == 2)
    ck("p15 positive scorers all present", ranked.size == 2)

    val ties = RagKit.rankPages("sepsis", listOf("sepsis one", "sepsis two"))
    ck("p16 ties keep document order", ties == listOf(0, 1))

    ck("p17 blank-ish question ranks nothing",
        RagKit.rankPages("ki keno", listOf("alpha", "beta")).isEmpty())

    // ---- mapping ----
    ck("p18 exact when counts match", RagKit.mapToPage(136, 638, 638) == 137)
    val mapped = RagKit.mapToPage(50, 100, 638)
    ck("p19 proportional mapping in bounds", mapped in 300..345)
    ck("p20 maps clamp into range", RagKit.mapToPage(999, 10, 638) == 638)

    // ---- selection ----
    val segs638 = (1..638).map { if (it == 137) "neonatal sepsis management protocol" else "page $it filler words" }
    val sel = RagKit.selectPages("neonatal sepsis", segs638, 638, objStmHeavy = false)
    ck("p21 selection includes intro pages", sel?.contains(1) == true && sel?.contains(2) == true)
    ck("p22 best page selected", sel?.contains(137) == true)
    ck("p23 selection small and ordered", sel != null && sel == sel!!.sorted() && sel.size <= 10 && sel.toSet().size == sel.size)

    val capSel = RagKit.selectPages("sepsis", (1..20).map { "sepsis note $it" }, 20, objStmHeavy = false)
    ck("p24 capped at intro + ranked", capSel != null && capSel!!.size <= RagKit.INTRO_PAGES + RagKit.MAX_RANKED_PAGES)

    ck("p25 objStm-heavy PDF selects nothing",
        RagKit.selectPages("sepsis", listOf("sepsis", "sepsis"), 638, objStmHeavy = true) == null)
    ck("p26 unmatched question selects nothing",
        RagKit.selectPages("zzz qqq", segs638, 638, objStmHeavy = false) == null)
    ck("p27 no pages selects nothing",
        RagKit.selectPages("sepsis", listOf("sepsis"), 0, objStmHeavy = false) == null)

    // ---- contextFor wording ----
    val long = (1..400).joinToString("\n\n") { "paragraph $it about sepsis management details" }
    val block = RagKit.contextFor("what does it say about sepsis", long, "notes.pdf",
        imagesAttached = true)
    ck("p28 images note present", block?.contains("Page images") == true)
    ck("p29 no images note when absent", RagKit.contextFor(
        "what does it say about sepsis", long, "notes.pdf", imagesAttached = false)
        ?.contains("Page images") == false)

    println("TestMain22 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) throw RuntimeException("TestMain22 failed")
}
