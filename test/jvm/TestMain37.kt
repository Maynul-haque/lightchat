package bd.desertfox.lightchat

/** Phase 2 Group E: routing/chat-core pins for P1-1, P1-4, P1-5, P1-2 and
 *  P1-10 (P1-3 is pinned by its lock rule comment + TestMain2/33 flush
 *  behaviour; P1-19/P1-20 are MainActivity-level, compile-checked). */
var t37pass = 0
var t37fail = 0
fun c37(name: String, ok: Boolean, extra: String = "") {
    if (ok) t37pass++ else t37fail++
    println((if (ok) "PASS " else "FAIL ") + name + (if (extra.isEmpty()) "" else "  [$extra]"))
}

fun main() {
    val hist = listOf(Msg("user", "hi", System.currentTimeMillis()))

    // ---------- P1-1: pickAuto eligibility ----------
    Router.reset(); Store.providers.clear(); Store.settings.comboResults.clear()
    val a = Provider("a", "Alpha", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("ma", "ma2"))
    Store.providers.add(a)
    val o1 = Router.pickAuto(a)
    c37("1a eligible primary opens its own first model",
        o1 != null && o1.first.id == "a" && o1.second == "ma", "$o1")
    a.enabled = false
    val o2 = Router.pickAuto(a)
    c37("1b disabled primary does not open Auto", o2 == null, "$o2")
    val b = Provider("b", "Beta", "http://127.0.0.1:8931/good/v1", "k2", mutableListOf("mb"))
    Store.providers.add(b)
    val o3 = Router.pickAuto(a)
    c37("1c disabled primary routes to the other provider",
        o3 != null && o3.first.id == "b", "$o3")
    a.enabled = true
    a.keys.clear()
    c37("1d keyless primary does not open Auto", Router.pickAuto(a)?.first?.id == "b")
    a.keys.add("k"); a.syncKeyUsage()
    a.dailyLimit = 1
    a.keyDay[0] = Router.todayUTC(); a.keyUsed[0] = 1
    c37("1e quota-exhausted primary does not open Auto", Router.pickAuto(a)?.first?.id == "b")
    a.dailyLimit = 0; a.keyUsed[0] = 0

    // ---------- P1-1: cooled entries rank last ----------
    Router.reset(); Store.providers.clear(); Store.settings.comboResults.clear()
    val a2 = Provider("a2", "Alpha2", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("x1"))
    val b2 = Provider("b2", "Beta2", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("y1"))
    Store.providers.addAll(listOf(a2, b2))
    Store.settings.comboResults["a2|x1"] = Router.ComboResult(true, false, 900)
    Store.settings.comboResults["b2|y1"] = Router.ComboResult(true, false, 100)
    c37("2a faster healthy result wins the opener", Router.pickAuto(a2)?.first?.id == "b2")
    Router.coolSlow(Router.Candidate(b2, "y1"), 60_000)
    c37("2b cooled entry loses the opener slot to a slower healthy one",
        Router.pickAuto(a2)?.first?.id == "a2")
    Router.coolSlow(Router.Candidate(a2, "x1"), 60_000)
    c37("2c all cooled still opens (last resort)", Router.pickAuto(a2) != null)
    Router.reset(); Store.providers.clear(); Store.settings.comboResults.clear()
    val a3 = Provider("a3", "Alpha3", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("x1", "x2", "x3"))
    Store.providers.add(a3)
    Router.coolSlow(Router.Candidate(a3, "x2"), 60_000)
    val chain = Router.candidates(a3, "x1", true)
    val order = chain.joinToString(",") { it.model }
    c37("2d cooled candidate ranks last in the chain",
        chain.size == 3 && order == "x1,x3,x2", order)

    // ---------- P1-4: dead-model registry keyed by provider id ----------
    Router.reset(); Store.providers.clear()
    val p1 = Provider("id1", "Same", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("m1"))
    val p2 = Provider("id2", "Same", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("m1"))
    Store.providers.addAll(listOf(p1, p2))
    Store.settings.deadModels.clear()
    Router.markDead(Router.Candidate(p1, "m1"))
    c37("3a registry keyed by provider id", Store.settings.deadModels.keys.single() == "id1")
    c37("3b same-name provider keeps its own models", !Router.isDead(Router.Candidate(p2, "m1")))
    c37("3c marked provider is dead", Router.isDead(Router.Candidate(p1, "m1")))
    p1.name = "Renamed"
    c37("3d rename keeps the dead list", Router.isDead(Router.Candidate(p1, "m1")))
    p1.name = "Same"
    Store.settings.deadModels.clear()
    Store.settings.deadModels["Same"] = linkedSetOf("m9")
    Store.settings.deadModels["Ghost"] = linkedSetOf("mx")
    Router.migrateDeadModels()
    c37("3e legacy name key migrates to the first matching provider",
        Store.settings.deadModels["id1"]?.contains("m9") == true)
    c37("3f legacy name keys removed",
        !Store.settings.deadModels.containsKey("Same") && !Store.settings.deadModels.containsKey("Ghost"))
    c37("3g orphan name key dropped", Store.settings.deadModels.size == 1)
    Router.migrateDeadModels()
    c37("3h migration idempotent",
        Store.settings.deadModels["id1"]?.contains("m9") == true && Store.settings.deadModels.size == 1)

    // ---------- P1-5: stats record only real outcomes ----------
    Router.reset(); Store.providers.clear(); Store.stats.clear(); Store.settings.comboResults.clear()
    val bad1 = Provider("bad1", "Bad1", "http://127.0.0.1:8931/bad/v1", "k", mutableListOf("m1"))
    Store.providers.add(bad1)
    var e5 = ""
    ChatClient.streamAuto(bad1, "m1", true, "sys", hist, StopFlag(),
        onDelta = {}, onSwitch = {}, onDone = { _, _ -> }, onError = { m, _ -> e5 = m })
    c37("4a failed attempt counts once, no success",
        Store.stat("bad1").attempts == 1 && Store.stat("bad1").successes == 0 && e5.isNotEmpty(),
        "a=${Store.stat("bad1").attempts} s=${Store.stat("bad1").successes}")
    val g5 = Provider("g5", "Good5", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("g1"))
    Store.providers.clear(); Store.providers.add(g5); Store.stats.clear()
    var r5b = ""
    ChatClient.streamAuto(g5, "g1", true, "sys", hist, StopFlag(),
        onDelta = { r5b += it }, onSwitch = {}, onDone = { f, _ -> r5b = f }, onError = { m, _ -> e5 = m })
    c37("4b completed attempt counts one success",
        Store.stat("g5").attempts == 1 && Store.stat("g5").successes == 1 && r5b == "hello",
        "a=${Store.stat("g5").attempts} s=${Store.stat("g5").successes} r=$r5b")
    Store.stats.clear()
    val f5 = StopFlag()
    var first5 = false
    ChatClient.streamAuto(g5, "g1", true, "sys", hist, f5,
        onDelta = { if (!first5) { first5 = true; f5.stop() } },
        onSwitch = {}, onDone = { _, _ -> }, onError = { _, _ -> })
    c37("4c user stop records neither success nor failure",
        Store.stat("g5").attempts == 0 && Store.stat("g5").successes == 0,
        "a=${Store.stat("g5").attempts} s=${Store.stat("g5").successes}")

    // ---------- P1-10: catalog-backed context window ----------
    CatalogSync.acceptCatalog(CatalogCore.Catalog(
        "v-test", System.currentTimeMillis(), 1, 2, listOf(
            CatalogCore.Entry("P", "Platform", "gpt-x", 128_000L, true, true),
            CatalogCore.Entry("Q", "Q-Platform", "mini-v", 8_000L, false, false))))
    c37("5a listed model returns its context window",
        CatalogSync.contextWindowOf("gpt-x") == 128_000L)
    c37("5b suffix id matches the catalog id",
        CatalogSync.contextWindowOf("gpt-x:extra") == 128_000L)
    c37("5c other listed model matches too",
        CatalogSync.contextWindowOf("Mini-V") == 8_000L)
    c37("5d unlisted model falls back to the 32k default path (0)",
        CatalogSync.contextWindowOf("zzz") == 0L)
    c37("5e isVision reads the catalog", CatalogSync.isVision("gpt-x") &&
        !CatalogSync.isVision("mini-v") && CatalogSync.isVision("zzz") == false)

    // ---------- P1-2: the latch timeout bounds complete() and stops the stream ----------
    Router.reset(); Store.providers.clear(); Store.stats.clear()
    val slow = Provider("slow", "Slow", "http://127.0.0.1:8931/slow/v1", "k", mutableListOf("s1"))
    Store.providers.add(slow)
    val t0 = System.currentTimeMillis()
    val (text, e2) = ChatClient.complete(slow, "s1", "sys", hist, 300L)
    val elapsed = System.currentTimeMillis() - t0
    c37("6a timeout bounds the call", elapsed < 2500 && e2.contains("no response in"),
        "ms=$elapsed err=$e2")
    c37("6b stopped stream wrote no late text", text.isEmpty(), "text=$text")

    println("T37 TOTAL: $t37pass PASS, $t37fail FAIL")
    if (t37fail > 0) kotlin.system.exitProcess(1)
}
