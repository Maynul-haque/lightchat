package bd.desertfox.lightchat

/** v1.4.3 batch (wishlist 62-67): the Allowed filter for the combo picker,
 *  live-key pruning, active-combo resolution, the uncapped combo, the
 *  Test-all-driven candidates order, and results persistence round-trip.
 *  Pure JVM — no mock upstream needed. */
var p30 = 0; var f30 = 0
fun check30(name: String, cond: Boolean, extra: String = "") {
    if (cond) { p30++; println("PASS  $name") } else { f30++; println("FAIL  $name  $extra") }
}

fun main() {
    // --- A: comboVisibleModels (wishlist 62) ---
    val models = listOf("m1", "m2", "m3")
    check30("A: empty allowed = whole catalog",
        Router.comboVisibleModels(models, emptySet<String>()) == models)
    check30("A: allowed set filters, catalog order held",
        Router.comboVisibleModels(models, setOf("m3", "m1")) == listOf("m1", "m3"))
    check30("A: allowed names nothing visible = empty",
        Router.comboVisibleModels(models, setOf("zz")).isEmpty())

    // --- B: comboLiveKeys ---
    val live = Router.comboLiveKeys(listOf(
        Triple("p1", listOf("a", "b"), emptySet<String>()),
        Triple("p2", listOf("a"), setOf("a"))))
    check30("B: live keys cover visible models only",
        live == setOf("p1|a", "p1|b", "p2|a"), "" + live)

    // --- C: activeCombo resolution (wishlist 66) ---
    Router.reset(); Store.stats.clear(); Store.providers.clear()
    Store.settings.combos.clear(); Store.settings.activeComboId = ""
    check30("C: no combos = null", Router.activeCombo() == null)
    val c1 = Combo("one", "One", mutableListOf(ComboEntry("p", "m")))
    val c2 = Combo("two", "Two", mutableListOf(ComboEntry("p", "m2")))
    Store.settings.combos.addAll(listOf(c1, c2))
    check30("C: blank id falls back to the first combo", Router.activeCombo()?.id == "one")
    Store.settings.activeComboId = "two"
    check30("C: active id wins", Router.activeCombo()?.id == "two")
    Store.settings.activeComboId = "ghost"
    check30("C: dangling id falls back to the first combo", Router.activeCombo()?.id == "one")
    check30("C: displayModel shows the active combo's name",
        Router.displayModel(Router.COMBO) == "One")
    Store.settings.activeComboId = ""

    // --- D: the uncapped combo (wishlist 67) ---
    val big = Combo("big", "Big", mutableListOf())
    var added = 0
    repeat(30) { if (Router.comboAdd(big.entries, "p" + it, "m" + it)) added++ }
    check30("D: 30 entries all add", added == 30 && big.entries.size == 30, "n=${big.entries.size}")
    check30("D: duplicates still refused", !Router.comboAdd(big.entries, "p0", "m0"))

    // --- E: comboCandidates resolves the active combo, uncapped ---
    Router.reset(); Store.stats.clear(); Store.providers.clear()
    Store.settings.comboResults.clear()
    Store.settings.combos.clear(); Store.settings.activeComboId = "big2"
    val pp = Provider("pp", "P", "http://127.0.0.1:8931/good/v1", "k", mutableListOf())
    Store.providers.add(pp)
    val big2 = Combo("big2", "Big2", mutableListOf())
    repeat(15) {
        val m = "mm" + it
        pp.models.add(m)
        big2.entries.add(ComboEntry("pp", m))
    }
    Store.settings.combos.add(big2)
    val ch = Router.comboCandidates()
    check30("E: 15-entry combo walks whole", ch.size == 15, "n=${ch.size}")
    check30("E: order held", ch.first().model == "mm0" && ch.last().model == "mm14")
    Store.settings.combos.clear(); Store.settings.activeComboId = ""

    // --- F: candidates() walks in Test-all order (wishlist 64) ---
    Router.reset(); Store.stats.clear(); Store.providers.clear()
    val a = Provider("a", "A", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("ma", "ma2"))
    val b = Provider("b", "B", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("mb"))
    val c = Provider("c", "C", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("mc"))
    Store.providers.addAll(listOf(a, b, c))
    Store.settings.comboResults["b|mb"] = Router.ComboResult(true, false, 900)
    Store.settings.comboResults["a|ma2"] = Router.ComboResult(true, false, 200)
    Store.settings.comboResults["c|mc"] = Router.ComboResult(false, false, 0)
    val chain = Router.candidates(a, "ma", true)
    check30("F: fastest Ready first, Failed last",
        chain.drop(1).map { it.p.id + "/" + it.model } ==
            listOf("a/ma2", "b/mb", "c/mc"),
        "" + chain.drop(1).map { it.p.id + "/" + it.model })
    Store.settings.comboResults.clear()

    // --- G: results persistence round-trip (wishlist 63) ---
    Store.settings.comboResults["a|ma"] = Router.ComboResult(true, false, 1234)
    Store.settings.comboResultDetails["c|mc"] = "401 unauthorized"
    Store.settings.comboTestSummary = "1 ready, 0 failed"
    Store.settings.comboTestAt = 777L
    val s2 = Settings.from(Store.settings.toJson())
    check30("G: results + details + summary round-trip",
        s2.comboResults["a|ma"]?.ok == true && s2.comboResults["a|ma"]?.ms == 1234L &&
            s2.comboResultDetails["c|mc"] == "401 unauthorized" &&
            s2.comboTestSummary == "1 ready, 0 failed" && s2.comboTestAt == 777L)
    Store.settings.comboResults.clear(); Store.settings.comboResultDetails.clear()
    Store.settings.comboTestSummary = ""; Store.settings.comboTestAt = 0

    println("RESULT30 pass=$p30 fail=$f30")
    if (f30 > 0) kotlin.system.exitProcess(1)
}
