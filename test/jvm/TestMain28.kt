package bd.desertfox.lightchat

/** v1.4.0 routing batch: stats time-decay, one attempt per candidate, the
 *  primary failover loop honouring Allowed, and pickAuto — the strategy
 *  picking the opener in Auto mode (priority keeps the old opener). Pure JVM
 *  except the attempts check, which uses the mock upstream. */
var p28 = 0; var f28 = 0
fun check28(name: String, cond: Boolean, extra: String = "") {
    if (cond) { p28++; println("PASS  $name") } else { f28++; println("FAIL  $name  $extra") }
}

fun main() {
    java.io.File("/tmp/mockcount").delete()

    // --- A: Stats.decayed ---
    val now = System.currentTimeMillis()
    val s = Stats(100, 100, 5, 900L).also { it.lastTouched = now - 3L * 86_400_000L }
    val d = s.decayed(now)
    check28("A: 3 idle days halve the record 3x", d.attempts == 12 && d.successes == 12,
        "a=${d.attempts} s=${d.successes}")
    check28("A: stored totals never mutated", s.attempts == 100 && s.successes == 100)
    check28("A: latency rides along", d.latMs == 900L)
    val fresh = Stats(4, 4).also { it.lastTouched = now - 60_000L }
    check28("A: under a day idle = unchanged", fresh.decayed(now).attempts == 4)
    val never = Stats(9, 3)
    check28("A: lastTouched 0 never decays", never.decayed(now).attempts == 9 && never.decayed(now).successes == 3)
    // two days of a small record floor out to zero but never negative
    val tiny = Stats(3, 1).also { it.lastTouched = now - 20L * 86_400_000L }
    val td = tiny.decayed(now)
    check28("A: long idle floors at zero", td.attempts == 0 && td.successes == 0, "a=${td.attempts} s=${td.successes}")
    // rel stays sane after decay (no divide noise)
    check28("A: decayed rel == 1 for a perfect record",
        (d.successes.toDouble() / d.attempts) == 1.0)
    // JSON round-trip keeps the touch time; old JSON without "w" loads as 0
    val sj = Stats(7, 5).also { it.lastTouched = 12345L }
    val sb = sj.toJson()
    check28("A: w persisted", sb.optLong("w") == 12345L && sb.optInt("a") == 7)
    check28("A: w round-trips", Stats.from(sb).lastTouched == 12345L)
    check28("A: legacy JSON w=0 (no decay)", Stats.from(org.json.JSONObject("{\"a\":2,\"s\":2}")).lastTouched == 0L)

    // --- B: pickAuto ---
    Router.reset(); Store.stats.clear(); Store.providers.clear()
    val a = Provider("a", "Alpha", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("ma", "ma2", "ma3"))
    val b = Provider("b", "Beta", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("mb"))
    Store.providers.addAll(listOf(a, b))
    val pr = Router.pickAuto(a)
    check28("B: catalog order keeps the old opener", pr != null && pr.first.id == "a" && pr.second == "ma",
        "pr=$pr")

    // priority walks to the next non-dead, allowed model
    Store.settings.deadModels.getOrPut("Alpha") { LinkedHashSet() }.add("ma")
    val pr2 = Router.pickAuto(a)
    check28("B: priority skips a dead model", pr2 != null && pr2.second == "ma2", "pr=$pr2")
    Router.clearDead("Alpha")

    // the ONE strategy: a fast Ready result floats that provider as the opener
    Store.settings.comboResults["b|mb"] = Router.ComboResult(true, false, 800)
    val th = Router.pickAuto(a)
    check28("B: fastest Ready result becomes the opener", th != null && th.first.id == "b", "pr=$th")

    // the primary's own faster Ready result keeps it on top
    Store.settings.comboResults["a|ma"] = Router.ComboResult(true, false, 500)
    val sm = Router.pickAuto(a)
    check28("B: primary's own fastest Ready keeps the opener",
        sm != null && sm.first.id == "a" && sm.second == "ma", "pr=$sm")
    Store.settings.comboResults.remove("a|ma"); Store.settings.comboResults.remove("b|mb")

    // a Failed result ranks last: the untested primary still opens
    Store.providers.clear(); Store.providers.addAll(listOf(a, b))
    val c = Provider("c", "Gamma", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("mc"))
    c.priority = 3
    Store.providers.add(c)
    Store.settings.comboResults["c|mc"] = Router.ComboResult(false, false, 0)
    val rel = Router.pickAuto(a)
    check28("B: Failed model never opens over an untested primary", rel != null && rel.first.id == "a", "pr=$rel")
    Store.settings.comboResults.clear()

    // --- C: candidates() honours Allowed on the primary's own models ---
    Router.reset(); Store.stats.clear(); Store.providers.clear()
    val ap = Provider("ap", "AlphaP", "http://127.0.0.1:8931/good/v1", "k",
        mutableListOf("x1", "x2", "x3"))
    ap.allowed.add("x1")
    Store.providers.add(ap)
    val chain = Router.candidates(ap, "x1", true)
    check28("C: primary failover models respect Allowed",
        chain.none { it.p.id == "ap" && it.model != "x1" },
        chain.joinToString { it.p.id + "/" + it.model })

    // --- D: one attempt per candidate, not per key (mock upstream) ---
    Router.reset(); Store.stats.clear(); Store.providers.clear()
    val bad2 = Provider("bad2", "TwoKey", "http://127.0.0.1:8931/bad/v1", "k1",
        mutableListOf("m1"))
    bad2.keys.clear(); bad2.keys.addAll(listOf("k1", "k2"))
    val good = Provider("good", "Good", "http://127.0.0.1:8931/good/v1", "gk", mutableListOf("g1"))
    Store.providers.addAll(listOf(bad2, good))
    val hist = listOf(Msg("user", "hi", System.currentTimeMillis()))
    var reply = ""; var err = ""
    ChatClient.streamAuto(bad2, "m1", true, "sys", hist, StopFlag(), onDelta = { reply += it },
        onSwitch = {}, onDone = { full, _ -> reply = full }, onError = { m, _ -> err = m })
    check28("D: failover lands on good", reply == "hello" && err.isEmpty(), "reply=$reply err=$err")
    check28("D: two refused keys = ONE attempt",
        Store.stat("bad2").attempts == 1, "a=${Store.stat("bad2").attempts}")
    check28("D: success touches the record",
        Store.stat("good").attempts == 1 && Store.stat("good").successes == 1 &&
            Store.stat("good").lastTouched > 0)
    val counts = java.io.File("/tmp/mockcount").readText().lines().filter { it.isNotBlank() }
    check28("D: both keys really dialled, good dialled once",
        counts.count { it == "bad" } == 2 && counts.count { it == "good" } == 1, counts.toString())

    // --- E: Conversation.lastServedModel round-trip ---
    val conv = Conversation("id1", "T", "p", "m", 1L, 2L)
    check28("E: default empty", conv.lastServedModel.isEmpty())
    val cj = conv.toJson()
    check28("E: empty stays out of the JSON", !cj.has("lastServedModel"))
    conv.lastServedModel = "Bansos / gpt-4o"
    val back = Conversation.from(conv.toJson())
    check28("E: round-trips", back.lastServedModel == "Bansos / gpt-4o")
    val old = org.json.JSONObject(
        "{\"id\":\"i\",\"title\":\"t\",\"providerId\":\"p\",\"modelId\":\"m\",\"createdAt\":1,\"updatedAt\":2,\"messages\":[]}")
    check28("E: old chats.json loads clean", Conversation.from(old).lastServedModel.isEmpty())

    println("RESULT28 pass=$p28 fail=$f28")
    // Item 5: a FAILing suite must fail CI, not just print it.
    if (f28 > 0) kotlin.system.exitProcess(1)
}
