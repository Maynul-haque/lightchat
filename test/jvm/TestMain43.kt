package bd.desertfox.lightchat

import org.json.JSONObject

/** Group L (P2-25..37): DocPdf hardening (encrypt/trailer, BT-less streams,
 *  optional /Type, big-Kids dict, quote operators, CMap cap), RagKit Bengali
 *  tokenisation, KeyImport empty-field fallback, MemKit unterminated markers,
 *  ModelParams NaN sanitising, TraceLog redaction, Markdown table/link edges,
 *  FreeCatalog Gemini base URL, CatalogCore hygiene. Pure JVM. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    // ---- tiny PDF builder (no xref needed: the parser scans objects) ----
    fun pdf(vararg objs: String): ByteArray {
        val sb = StringBuilder("%PDF-1.4\n")
        for (o in objs) { sb.append(o); sb.append('\n') }
        sb.append("trailer\n<</Root 1 0 R>>\nstartxref\n9\n%%EOF")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    // P2-25a: an uncompressed content stream WITHOUT a BT prefix still works
    run {
        val b = pdf(
            "1 0 obj<</Type /Catalog /Pages 2 0 R>>endobj",
            "2 0 obj<</Type /Pages /Count 1 /Kids [3 0 R]>>endobj",
            "3 0 obj<</Type /Page /Contents 4 0 R>>endobj",
            "4 0 obj<</Length 11>>stream\n(Hello) Tj\nendstream endobj"
        )
        val r = DocPdf.pages(b, 10_000)
        ck("p2-25a bt-less stream", r != null && r.isNotEmpty() && r[0].trim() == "Hello")
    }

    // P2-25b: /Encrypt inside a content stream must NOT refuse the file
    run {
        val b = pdf(
            "1 0 obj<</Type /Catalog /Pages 2 0 R>>endobj",
            "2 0 obj<</Type /Pages /Count 1 /Kids [3 0 R]>>endobj",
            "3 0 obj<</Type /Page /Contents 4 0 R>>endobj",
            "4 0 obj<</Length 24>>stream\n(word /Encrypt inside) Tj\nendstream endobj"
        )
        val r = DocPdf.pages(b, 10_000)
        ck("p2-25b encrypt-in-content ok", r != null && r.isNotEmpty() && r[0].contains("Encrypt"))
    }

    // P2-25c: a trailer /Encrypt still refuses
    run {
        val b = pdf(
            "1 0 obj<</Type /Catalog /Pages 2 0 R>>endobj",
            "2 0 obj<</Type /Pages /Count 1 /Kids [3 0 R]>>endobj",
            "3 0 obj<</Type /Page /Contents 4 0 R>>endobj",
            "4 0 obj<</Length 11>>stream\n(Hello) Tj\nendstream endobj"
        )
        val withEnc = String(b, Charsets.ISO_8859_1)
            .replace("<</Root 1 0 R>>", "<</Root 1 0 R /Encrypt 99 0 R>>")
        ck("p2-25c trailer-encrypt refuses", DocPdf.pages(withEnc.toByteArray(Charsets.ISO_8859_1), 10_000) == null)
    }

    // P2-25d: the ' and " show operators work (the lexer used to eat them)
    run {
        val content = "BT /F1 12 Tf 72 700 Td (A) Tj 14 TL (B) ' 2 3 (C) \" ET"
        val b = pdf(
            "1 0 obj<</Type /Catalog /Pages 2 0 R>>endobj",
            "2 0 obj<</Type /Pages /Count 1 /Kids [3 0 R]>>endobj",
            "3 0 obj<</Type /Page /Contents 4 0 R>>endobj",
            "4 0 obj<</Length ${content.length}>>stream\n$content\nendstream endobj"
        )
        val r = DocPdf.pages(b, 10_000)
        val t = r?.joinToString("") ?: ""
        ck("p2-25d quote ops", t.contains("A") && t.contains("B") && t.contains("C") && t.contains("A\nB\nC"))
    }

    // P2-25e: /Type optional in the page tree
    run {
        val b = pdf(
            "1 0 obj<</Type /Catalog /Pages 2 0 R>>endobj",
            "2 0 obj<</Count 1 /Kids [3 0 R]>>endobj",
            "3 0 obj<</Contents 4 0 R>>endobj",
            "4 0 obj<</Length 15>>stream\n(Plain text) Tj\nendstream endobj"
        )
        val r = DocPdf.pages(b, 10_000)
        ck("p2-25e type-optional tree", r != null && r.isNotEmpty() && r[0].trim() == "Plain text")
    }

    // P2-25f: a Kids array past the 64 KB dict cap is no longer dropped
    run {
        val pad = "x".repeat(66_000)
        val kids = (1..3000).joinToString(" ") { "$it 0 R" }
        val objs = ArrayList<String>()
        objs.add("30000 0 obj<</Type /Catalog /Pages 9000 0 R>>endobj")
        objs.add("9000 0 obj<</Type /Pages /Count 3000 /Pad ($pad) /Kids [$kids]>>endobj")
        for (n in 1..3000) {
            val c = 20_000 + n
            objs.add("$n 0 obj<</Type /Page /Contents $c 0 R>>endobj")
            val content = "(P$n) Tj"
            objs.add("$c 0 obj<</Length ${content.length}>>stream\n$content\nendstream endobj")
        }
        val b = pdf(*objs.toTypedArray())
        val r = DocPdf.pages(b, 200_000)
        ck("p2-25f big kids not dropped", r != null && r.size == 3000)
    }

    // P2-25g: parseCmap is bounded
    run {
        val sb = StringBuilder("beginbfchar\n")
        for (i in 1..150_000) sb.append("<%08X> <0041>\n".format(i))
        sb.append("endbfchar")
        val m = DocPdf.parseCmap(sb.toString())
        ck("p2-25g cmap capped", m.size == 100_000)
    }

    // P2-27: RagKit Bengali tokenisation / tie-break / word boundary
    run {
        val terms = RagKit.terms("বাংলা ভাষা কী")
        ck("p2-27a bengali terms kept", terms.contains("বাংলা") && terms.contains("ভাষা"))
        val r = RagKit.retrieve("বাংলা ভাষা", listOf("english text only here", "বাংলা ভাষার ইতিহাস সমৃদ্ধ"))
        ck("p2-27b bengali retrieval", r.size == 1 && r[0].startsWith("বাংলা"))
        val det = (1..50).map { RagKit.retrieve("apple", listOf("apple one", "apple two", "nothing")) }
        ck("p2-27c deterministic ties", det.all { it == det[0] } && det[0] == listOf("apple one", "apple two"))
        val wb = RagKit.retrieve("art", listOf("part of it", "art piece"))
        ck("p2-27d no substring match", wb.size == 1 && wb[0] == "art piece")
    }

    // P2-28: KeyImport — present-but-empty apiKey falls back
    run {
        val a = KeyImport.parse("""[{"platform":"Tst","baseUrl":"https://t.example/v1","apiKey":"","key":"K2"}]""")
        ck("p2-28a empty falls back", a.size == 1 && a[0].apiKey == "K2")
        val b = KeyImport.parse("""[{"platform":"Tst","baseUrl":"https://t.example/v1","apiKey":"V1","key":"K2"}]""")
        ck("p2-28b present wins", b.size == 1 && b[0].apiKey == "V1")
        val c = KeyImport.parse("""[{"platform":"Tst","baseUrl":"https://t.example/v1","apiKey":""}]""")
        ck("p2-28c all-blank skipped", c.isEmpty())
    }

    // P2-29: MemKit — unterminated marker stays literal
    run {
        val r = MemKit.extract("hello [[memory: open", HashSet(), true)
        ck("p2-29a unterminated kept", r.first.contains("hello [[memory: open") && r.second.isEmpty())
        val m = MemKit.extract("a [[memory: x\nb]] c", HashSet(), true)
        ck("p2-29b multiline kept", m.first.contains("a [[memory: x") && m.first.contains("b]] c") && m.second.isEmpty())
        val w = MemKit.extract("ok [[memory: note it]] done", HashSet(), true)
        ck("p2-29c well-formed still works", w.second == listOf("note it") && !w.first.contains("[[memory:"))
    }

    // P2-30: ModelParams — NaN/range sanitised, send never throws
    run {
        ck("p2-30a string nan", ModelParams.Params.from(JSONObject("""{"temperature":"NaN"}""")).temperature == null)
        ck("p2-30b string inf", ModelParams.Params.from(JSONObject("""{"temperature":"Infinity"}""")).temperature == null)
        ck("p2-30c out of range", ModelParams.Params.from(JSONObject("""{"temperature":"5"}""")).temperature == null)
        ck("p2-30d valid kept", ModelParams.Params.from(JSONObject("""{"temperature":"0.7"}""")).temperature == 0.7)
        val bad = ModelParams.Params.from(JSONObject("""{"temperature":"NaN","maxTokens":"999"}"""))
        val body = JSONObject()
        var threw = false
        try { ModelParams.apply(body, bad, responses = false) } catch (e: Exception) { threw = true }
        ck("p2-30e send never throws", !threw && !body.has("temperature"))
    }

    // P2-31: TraceLog redaction
    run {
        val r = TraceLog.redact("boom near sk-abcdefgh12345678 end")
        ck("p2-31a sk masked", !r.contains("sk-abcdefgh12345678") && r.contains("redacted"))
        val r2 = TraceLog.redact("auth Bearer abc123def456ghi failed")
        ck("p2-31b bearer masked", !r2.contains("abc123def456ghi"))
        Store.providers.add(Provider("t1", "T", "https://x/v1", "CONFIGKEY123456", ArrayList()))
        val r3 = TraceLog.redact("key CONFIGKEY123456 leaked")
        ck("p2-31c configured key masked", !r3.contains("CONFIGKEY123456"))
        Store.providers.clear()
    }

    // P2-34: Markdown — table without leading pipe, [text](url) link, inline cap
    run {
        val t = Markdown.split("a | b\n- | -\nc | d")
        ck("p2-34a unpiped table", t.size == 1 && t[0].table != null && t[0].table!!.size == 2)
        val t2 = Markdown.split("| a | b |\n| - | - |\n| c | d |")
        ck("p2-34b piped table still works", t2.size == 1 && t2[0].table != null && t2[0].table!!.size == 2)
        val nt = Markdown.split("just a | word")
        ck("p2-34c no sep row no table", nt.size == 1 && nt[0].table == null)
        val lm = Markdown.INLINE.find("[Go](https://ex.com) rest")
        ck("p2-34d link groups", lm != null && lm.groups[8]?.value == "Go" && lm.groups[9]?.value == "https://ex.com")
        val bm = Markdown.INLINE.find("see https://a.b/x end")
        ck("p2-34e bare url still matched", bm != null && bm.groups[10]?.value == "https://a.b/x")
        val big = "x".repeat(200_000)
        val sp = Markdown.split(big)
        ck("p2-34f huge line handled", sp.isNotEmpty())
    }

    // P2-35: FreeCatalog Gemini OpenAI-compatible base
    run {
        val g = FreeCatalog.ENTRIES.firstOrNull { it.name == "Google Gemini" }
        ck("p2-35 gemini base", g != null && g.baseUrl == "https://generativelanguage.googleapis.com/v1beta/openai")
    }

    // P2-37: CatalogCore — case-insensitive modality, blank modelId dropped
    run {
        val c = CatalogCore.parse("""{"platforms":[{"id":"p1","name":"P"}],"models":[
            {"platform":"p1","modelId":"m1","modality":"TEXT"},
            {"platform":"p1","modelId":"","modality":"text"},
            {"platform":"p1","modelId":"m2","modality":"Text"}]}""")
        ck("p2-37 modality+blank", c != null && c!!.entries.size == 2 &&
            c.entries.any { it.modelId == "m1" } && c.entries.none { it.modelId.isBlank() })
    }

    println("TestMain43 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
