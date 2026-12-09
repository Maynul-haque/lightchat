package bd.desertfox.lightchat

/** v1.3.12 screenshot task §9: tests for the new icon/UI work — the usage
 *  event log (§10.5), the chat-bottom / fast-scroller thresholds (§10.2),
 *  the dynamic-colour round-trip (§8.1). Pure JVM. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    // ---- UsageEvent round-trip (§10.5) ----
    val ev = UsageEvent(1234567L, "prov-1", "deepseek-v4", true, 512, 3400)
    val ev2 = UsageEvent.from(ev.toJson())
    ck("event rt ts", ev2.ts == 1234567L)
    ck("event rt provider", ev2.providerId == "prov-1")
    ck("event rt model", ev2.model == "deepseek-v4")
    ck("event rt ok", ev2.ok)
    ck("event rt tokens", ev2.tokens == 512)
    ck("event rt lat", ev2.latMs == 3400L)
    ck("event rt err blank", ev2.err.isEmpty())

    val evErr = UsageEvent(1L, "p", "m", false, 0, 0, "x".repeat(500))
    val evErr2 = UsageEvent.from(evErr.toJson())
    ck("event rt err kept", evErr2.err.isNotEmpty())

    // err truncation happens in Store.logUsage, not in the event itself.

    // ---- Store.logUsage cap + truncation (§10.5) ----
    synchronized(Store.events) { Store.events.clear() }
    Store.logUsage(1L, "p1", "m1", true, 10, 100, "y".repeat(300))
    val first = synchronized(Store.events) { Store.events.first() }
    ck("logUsage truncates err", first.err.length == 120 && first.err.startsWith("y"))
    ck("logUsage keeps ok", first.ok && first.tokens == 10)
    for (i in 0 until Store.EVENT_CAP + 40) Store.logUsage(i.toLong(), "p", "m", true, 1, 0)
    ck("logUsage cap size", synchronized(Store.events) { Store.events.size } == Store.EVENT_CAP)
    val oldest = synchronized(Store.events) { Store.events.first() }
    ck("logUsage drops oldest", synchronized(Store.events) { Store.events.first().ts } ==
        (Store.EVENT_CAP + 39).toLong() - (Store.EVENT_CAP - 1))
    synchronized(Store.events) { Store.events.clear() }

    // ---- chatAtBottom edges (§10.2 ↓ button) ----
    ck("atBottom empty list", !chatAtBottom(0, 0))
    ck("atBottom no lm", !chatAtBottom(-1, 5))
    ck("atBottom last", chatAtBottom(4, 5))
    ck("atBottom past last", chatAtBottom(9, 5))
    ck("atBottom not last", !chatAtBottom(3, 5))
    ck("atBottom first of many", !chatAtBottom(0, 5))

    // ---- FastScroller threshold (§10.2) ----
    ck("FAST_MIN is 21", FastScroller.FAST_MIN == 21)

    // ---- Settings.dynamicColor round-trip (§8.1) ----
    val st = Settings("", "", "")
    ck("dynamicColor default false", !st.dynamicColor)
    st.dynamicColor = true
    val st2 = Settings.from(st.toJson())
    ck("dynamicColor rt true", st2.dynamicColor)

    println("TestMain23 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
