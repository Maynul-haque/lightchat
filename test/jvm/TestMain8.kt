package bd.desertfox.lightchat

/** P1-1 tests: parse dedup, the 10000-char cap, and the uddg unwrap. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    val html = """<a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fa">Alpha</a>
<a class="result__snippet" href="#">First snippet</a>
<a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fa">Alpha again</a>
<a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fb">Beta</a>"""
    val r = WebSearch.parse(html)
    ck("ws-1 parse count", r.size == 2)
    ck("ws-2 dedup same url", r.none { it.url.endsWith("/a") && it.title == "Alpha again" })
    ck("ws-3 unwrap uddg", r.any { it.url == "https://example.com/a" })

    ck("ws-4 cleanUrl unwrap", WebSearch.cleanUrl("//duckduckgo.com/l/?uddg=https%3A%2F%2Ftest.org%2Fx%3Fq%3D1") == "https://test.org/x?q=1")
    ck("ws-5 cleanUrl plain", WebSearch.cleanUrl("https://plain.org/page") == "https://plain.org/page")

    // The context cap: long snippets must stop the list, never exceed 10000 chars.
    val big = StringBuilder()
    for (i in 0 until 30) big.append("""<a class="result__a" href="https://ex.com/page$i">T$i</a><a class="result__snippet" href="#">${"s".repeat(500)}</a>""")
    val rb = WebSearch.parse(big.toString())
    ck("ws-6 max results 8", rb.size == 8)
    var total = 0
    for (x in rb) total += x.title.length + x.snippet.length + x.url.length + 8
    ck("ws-7 cap honoured", total <= 10000)

    println("TestMain8 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
