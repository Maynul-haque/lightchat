package bd.desertfox.lightchat

/** v1.4.5: combo entry reordering — Router.comboMove (the editor's
 *  drag-and-drop drop target) and its removal-shift adjustment. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }
    fun ids(l: List<ComboEntry>) = l.joinToString(",") { it.m }
    fun l3() = mutableListOf(ComboEntry("p1", "a"), ComboEntry("p2", "b"), ComboEntry("p3", "c"))

    var l = l3(); Router.comboMove(l, 0, 2)
    ck("move-down lands last", ids(l) == "b,c,a")
    l = l3(); Router.comboMove(l, 2, 0)
    ck("move-up lands first", ids(l) == "c,a,b")
    l = l3(); Router.comboMove(l, 0, 1)
    ck("move-one-down swaps", ids(l) == "b,a,c")
    l = l3(); Router.comboMove(l, 1, 1)
    ck("no-op keeps order", ids(l) == "a,b,c")
    l = l3()
    ck("out-of-range refused", !Router.comboMove(l, 0, 5) && !Router.comboMove(l, -1, 1) && ids(l) == "a,b,c")

    // 27 entries — the reported case: drop m3 on the row showing m20. The
    // moved entry takes the target's original slot (index 20), so it ends
    // just below m20 and everything between shifts up one.
    val big = (0 until 27).map { ComboEntry("p", "m" + it) }.toMutableList()
    Router.comboMove(big, 3, 20)
    val expect = (listOf("m0", "m1", "m2") + (4..20).map { "m$it" } + "m3" +
        (21..26).map { "m$it" }).joinToString(",")
    ck("27-entry drop takes target slot", ids(big) == expect)
    ck("27-entry count kept", big.size == 27)

    println("TestMain31 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
