package bd.desertfox.lightchat

/** P2-2: the per-model history budget. */
fun main() {
    var n = 0; var ok = 0
    fun check(name: String, cond: Boolean) { n++; if (cond) ok++ else println("FAIL $name") }
    check("unknown-32k", CatalogCore.historyChars(0L) == 32_000L)
    check("tiny-32k", CatalogCore.historyChars(4095L) == 32_000L)
    check("8k-window", CatalogCore.historyChars(8192L) == 8192L * 3 / 4 * 3)
    check("128k-window", CatalogCore.historyChars(131072L) == 131072L * 3 / 4 * 3)
    check("floor", CatalogCore.historyChars(4096L) >= 2_000L * 3)
    println("TestMain11 TOTAL: $ok PASS, ${n - ok} FAIL")
    if (ok != n) throw RuntimeException("test failures")
}
