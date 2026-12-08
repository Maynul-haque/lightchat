package bd.desertfox.lightchat

/** Item 9 (fork): pure-logic checks for the RecyclerView chat-list swap.
 *  The adapter itself is Android-UI-bound; the role→viewType mapping and the
 *  floating-↓ bottom-detection rule it uses are extracted as pure functions. */
fun main() {
    check("atBottom true on last row", chatAtBottom(9, 10))
    check("atBottom true single row", chatAtBottom(0, 1))
    check("atBottom false mid-list", !chatAtBottom(5, 10))
    check("atBottom false before first layout (-1)", !chatAtBottom(-1, 10))
    check("atBottom false empty list", !chatAtBottom(-1, 0))
    check("atBottom true exactly at count-1", chatAtBottom(4, 5))
    check("viewType user", viewTypeOf("user") == 0)
    check("viewType assistant", viewTypeOf("assistant") == 1)
    check("viewType note", viewTypeOf("note") == 2)
    check("viewType error", viewTypeOf("error") == 2)
    println("TestMain17: $pass passed, $fail failed")
    if (fail > 0) kotlin.system.exitProcess(1)
}
