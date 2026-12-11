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
    Router.rng = java.util.Random(7)
    val a = Provider("a", "Alpha", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("ma", "ma2", "ma3"))
    val b = Provider("b", "Beta", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("mb"))
    Store.providers.addAll(listOf(a, b))
    Store.settings.routingStrategy = "priority"
    val pr = Router.pickAuto(a)
    check28("B: priority keeps the old opener", pr != null && pr.first.id == "a" && pr.second == "ma",
        "pr=$pr")

    // priority walks to the next non-dead, allowed model
    Store.settings.deadModels.getOrPut("Alpha") { LinkedHashSet() }.add("ma")
    val pr2 = Router.pickAuto(a)
    check28("B: priority skips a dead model", pr2 != null && pr2.second == "ma2", "pr=$pr2")
    Router.clearDead("Alpha")

    // thompson picks the strong provider as the opener (strategy picks first now)
    Store.settings.routingStrategy = "thompson"
    Store.stat("a").attempts = 100; Store.stat("a").successes = 0
    Store.stat("b").attempts = 100; Store.stat("b").successes = 100
    var betaWins = 0
    repeat(20) {
        Router.rng = java.util.Random(it.toLong())
        val r = Router.pickAuto(a)
        if (r != null && r.first.id == "b") betaWins++
    }
    check28("B: thompson opener = strong provider", betaWins >= 19, "betaWins=$betaWins")

    // smartest: priority dominates, so the priority-0 primary still opens
    Store.settings.routingStrategy = "smartest"
    b.priority = 5
    val sm = Router.pickAuto(a)
    check28("B: smartest keeps priority-0 primary on top", sm != null && sm.first.id == "a", "pr=$sm")
    b.priority = 0

    // decay folds into the opener: a stale perfect record no longer outranks
    Store.settings.routingStrategy = "reliable"
    Store.providers.clear(); Store.providers.addAll(listOf(a, b))
    Store.stats.clear()
    val c = Provider("c", "Gamma", "http://127.0.0.1:8931/good/v1", "k", mutableListOf("mc"))
    c.priority = 3
    Store.providers.add(c)
    Store.stat("c").attempts = 100; Store.stat("c").successes = 100
    Store.stat("c").lastTouched = now - 30L * 86_400_000L   // month idle -> ~0/0
    val rel = Router.pickAuto(a)
    check28("B: stale perfect record decays out of the opener", rel != null && rel.first.id == "a", "pr=$rel")

    // --- C: candidates() honours Allowed on the primary's own models ---
    Router.reset(); Store.stats.clear(); Store.providers.clear()
    Store.settings.routingStrategy = "priority"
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
    Store.settings.routingStrategy = "priority"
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
}
