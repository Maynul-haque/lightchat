package bd.desertfox.lightchat

/** P2 items 11, 13 and 14: edit->regenerate truncation, deep-search capping
 *  and long-document retrieval. */
fun main() {
    var pass = 0; var fail = 0
    fun check(name: String, cond: Boolean, note: String = "") {
        if (cond) pass++ else fail++
        println((if (cond) "PASS " else "FAIL ") + name + (if (note.isNotBlank()) "  $note" else ""))
    }

    // Item 11: the pure edit truncation.
    val msgs = ArrayList<Msg>()
    val m1 = Msg("user", "first", 1L)
    val m2 = Msg("user", "second", 2L)
    m2.atts.add(Att("id1", "doc.pdf", "application/pdf", "p/x", 10L, "pdf"))
    val m3 = Msg("assistant", "reply", 3L)
    msgs.addAll(listOf(m1, m2, m3))
    val r = EditKit.truncateForEdit(msgs, m2)
    check("edit truncates from the message onward", msgs.size == 1 && msgs[0] === m1)
    check("edit keeps the message text + attachments",
        r != null && r!!.first == "second" && r.second.size == 1)
    check("edit of an unknown message is a no-op",
        EditKit.truncateForEdit(msgs, Msg("user", "ghost", 9L)) == null)

    // Item 14: chunking and retrieval.
    val chunks = RagKit.chunk((1..200).joinToString("\n\n") {
        "Paragraph $it about gardening and soil quality. " })
    check("chunking splits long text", chunks.size > 3, "chunks=" + chunks.size)
    check("chunks stay within the cap", chunks.all { it.length <= RagKit.CHUNK_CHARS })
    val long = (1..60).joinToString("\n\n") { i ->
        "Section $i. " + (if (i == 30)
            "The mitochondria produces ATP through oxidative phosphorylation. "
        else "General filler text about unrelated matters. ").repeat(20) }
    check("rag only fires on long text", RagKit.contextFor("q", "short", "a.pdf") == null)
    check("blank question falls back",
        RagKit.contextFor("", "x".repeat(20000), "a.pdf") == null)
    val hits = RagKit.retrieve("how does the mitochondria produce ATP?", RagKit.chunk(long))
    check("retrieval finds the matching section",
        hits.size == 1 && hits[0].contains("mitochondria"), "hits=" + hits.size)
    val ctx = RagKit.contextFor("how does the mitochondria produce ATP?", long, "book.pdf")
    check("long text returns excerpts",
        ctx != null && ctx!!.contains("excerpt") && ctx.contains("mitochondria"))
    check("no match falls back to whole text",
        RagKit.contextFor("zzz qqq yyy", long, "b.pdf") == null)

    // Item 13: deep-search capping + settings round trip.
    val dup = listOf(
        WebResult("a", "s", "https://Example.com/x?utm=1"),
        WebResult("b", "t", "http://example.com/x"))
    check("capAt dedups across providers", WebSearch.capAt(dup, 16, 100_000).size == 1)
    check("capAt honours the caller cap", WebSearch.capAt(dup, 1, 100_000).size == 1)
    check("searchDeep defaults off", !Settings.from(org.json.JSONObject()).searchDeep)
    check("searchDeep migrates from json",
        Settings.from(org.json.JSONObject().put("searchDeep", true)).searchDeep)
    val s2 = Settings.from(org.json.JSONObject())
    s2.promptTemplates = arrayListOf("one", "two")
    check("templates round-trip",
        Settings.from(s2.toJson()).promptTemplates == listOf("one", "two"))
    check("built-in templates ship by default",
        Settings.from(org.json.JSONObject()).promptTemplates.isNotEmpty())

    println("TestMain20 TOTAL: $pass PASS, $fail FAIL")
    // Item 5: a FAILing suite must fail CI, not just print it.
    if (fail > 0) kotlin.system.exitProcess(1)
}
