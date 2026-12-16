package bd.desertfox.lightchat

/** Part B (Dec 15): regression tests for the Part B residual batch — the
 *  incremental streaming split (item 43) and the synchronized budgeted LRU
 *  (item 79). Fork-only checks (MCP stale-404, ToolCtx cancel plumbing)
 *  live in the fork's copy. */
fun main() {
    var pass = 0
    var fail = 0
    fun check(name: String, cond: Boolean) {
        if (cond) pass++ else { fail++; println("FAIL " + name) }
    }

    fun eqBlock(a: Markdown.Block?, b: Markdown.Block?): Boolean {
        if (a == null || b == null) return a === b
        if (a.text?.toString() != b.text?.toString()) return false
        if (a.code?.lang != b.code?.lang || a.code?.code?.toString() != b.code?.code?.toString()) return false
        if (a.table != b.table) return false
        if (a.img?.alt != b.img?.alt || a.img?.url != b.img?.url) return false
        if (a.fileUrl != b.fileUrl) return false
        return true
    }
    fun eq(list: List<Markdown.Block>, other: List<Markdown.Block>): Boolean =
        list.size == other.size && list.zip(other).all { (x, y) -> eqBlock(x, y) }

    val corpus = listOf(
        "plain text",
        "para one\n\npara two",
        "```kotlin\nval x = 1\n```",
        "```python\nprint('unterminated",
        "|a|b|\n|-|-|\n|1|2|",
        "no pipe row\n|a|b|\n|-|-|\n|1|2|",
        "![alt](https://example.com/x.png)",
        "text before\n```js\nvar y = 2\n```\ntext after\n|c|d|\n|-|-|\n|3|4|\n![i](http://e.io/1.jpg)\nend",
        "- list item 1\n- list item 2\n\n1. num one\n2. num two"
    )
    // T78.1 splitStarts block lists match split() on the corpus. NOTE: no
    // file-link cases — the file branch calls OutputKit.isFileUrl, whose
    // class-init builds an android.util.LruCache (a JVM "Stub!"); the file
    // branch's offset handling mirrors the image branch exactly.
    for ((i, src) in corpus.withIndex())
        check("T78.1 corpus $i", eq(Markdown.splitStarts(src).map { it.first }, Markdown.split(src)))

    // T78.2 streaming: incremental blocks == full split at every append step
    val chunks = listOf(
        "Hello ", "world", " this is a ", "reply.\n\n",
        "```kt\n", "val a = 1\n", "val b = 2\n", "```\n",
        "|h1|h2|\n", "|-|-|\n", "|r1c1|r1c2|\n", "|r2c1|r2c2|\n",
        "![pic](https://e.io/p.png)\n",
        "tail text ", "more tail\n\n", "final line"
    )
    var bad = 0
    val rnd = java.util.Random(78L)
    for (outer in 0 until 6) {
        val inc = Markdown.IncrementalSplit()
        var content = ""
        for (step in 0 until 14) {
            content += chunks[rnd.nextInt(chunks.size)]
            val got = inc.blocks(content)
            val want = Markdown.split(content)
            if (!eq(got, want)) {
                bad++
                println("  stream $outer step $step content=" + content.replace("\n", "\\n"))
            }
        }
    }
    check("T78.2 incremental equals split (84 stream states)", bad == 0)

    // T78.3 a non-append edit (retry tail) falls back to a full re-split
    val inc3 = Markdown.IncrementalSplit()
    inc3.blocks("a\n\nb\n\nc")
    val edited = "a\n\nX"
    check("T78.3 fallback equals split", eq(inc3.blocks(edited), Markdown.split(edited)))

    // T78.5 CharBudgetLru: concurrent get/put/remove must not corrupt the map
    val lru = CharBudgetLru<String>(50_000) { it.length.toLong() }
    val errs = java.util.concurrent.atomic.AtomicInteger(0)
    val threads = ArrayList<Thread>()
    for (tI in 0 until 4) {
        val th = Thread {
            try {
                for (i in 0 until 2000) {
                    val k = "k" + ((i * 7 + tI) % 100)
                    when (i % 3) {
                        0 -> lru.put(k, "x".repeat(800))
                        1 -> lru.get(k)
                        else -> if (i % 9 == 0) lru.remove("k" + ((i * 3) % 100))
                    }
                }
            } catch (e: Exception) { errs.incrementAndGet() }
        }
        threads.add(th); th.start()
    }
    for (th in threads) th.join()
    check("T78.5a no concurrent exceptions", errs.get() == 0)
    check("T78.5b budget holds", lru.costChars <= 50_000)
    lru.put("probe", "y".repeat(10))
    check("T78.5c get returns put", lru.get("probe") == "y".repeat(10))

    println("TestMain78 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
