package bd.desertfox.lightchat
import java.util.concurrent.TimeUnit

var pass = 0; var fail = 0
fun check(name: String, cond: Boolean, extra: String = "") {
    if (cond) { pass++; println("PASS  $name") } else { fail++; println("FAIL  $name  $extra") }
}

fun main() {
    val p1 = Provider("p1", "Good", "https://a.example/v1", "key1", mutableListOf("m-a", "m-b"))
    val p2 = Provider("p2", "NoKey", "https://b.example/v1", "")
    val p3 = Provider("p3", "Limited", "https://c.example/v1", "key3", mutableListOf("m-c"))
    val p4 = Provider("p4", "Allowed", "https://d.example/v1", "key4", mutableListOf("m-d", "m-e"), true, mutableSetOf("m-e"))
    val p5 = Provider("p5", "Disabled", "https://e.example/v1", "key5", mutableListOf("m-f"), false)
    Store.providers.addAll(listOf(p1, p2, p3, p4, p5))
    val cands = Router.candidates(p1, "m-a", true)
    check("primary first", cands.first().p.id == "p1" && cands.first().model == "m-a")
    check("no-key provider skipped", cands.none { it.p.id == "p2" })
    check("allowed whitelist honoured", cands.any { it.p.id == "p4" && it.model == "m-e" } && cands.none { it.model == "m-d" })
    check("disabled provider skipped", cands.none { it.p.id == "p5" })
    check("candidate cap 12", cands.size <= 12)
    check("manual mode single", Router.candidates(p1, "m-a", false).size == 1)

    check("429 retryable", Router.retryable("429 — rate limit"))
    check("402 retryable", Router.retryable("402 — out of credits"))
    check("5xx retryable", Router.retryable("503 — overloaded"))
    check("404 retryable", Router.retryable("404 — no such model"))
    check("401 retryable (provider skip)", Router.retryable("401 — bad key"))
    check("timeout retryable", Router.retryable("No response in 30 s — the model may be hanging"))
    check("400 not retryable", !Router.retryable("400 — bad request"))
    check("dns failure retryable", Router.retryable("nonexistent.invalid: Name or service not known"))

    val cA = Router.Candidate(p1, "m-a")
    Router.cool(cA, "401 — invalid key")
    check("auth cools whole provider", Router.isCool(Router.Candidate(p1, "m-b")))
    val cB = Router.Candidate(p3, "m-c")
    Router.cool(cB, "429 — limit reached")
    check("limit cools only that model", Router.isCool(cB) && !Router.isCool(Router.Candidate(p3, "m-x")))
    val cD = Router.Candidate(p4, "m-e")
    Router.cool(cD, "daily quota exhausted")
    check("daily quota cooled", Router.isCool(cD))

    check("catalog size 58", FreeCatalog.ENTRIES.size == 58, "got " + FreeCatalog.ENTRIES.size)
    check("catalog urls unique", FreeCatalog.ENTRIES.map { it.baseUrl }.toSet().size == FreeCatalog.ENTRIES.size)
    check("catalog fields filled", FreeCatalog.ENTRIES.all { it.baseUrl.startsWith("https://") && it.signup.isNotBlank() && it.note.isNotBlank() })

    // ---- live end-to-end failover through the real ChatClient code path ----
    println("\nLIVE: failover simulation (dead provider -> keyless fallbacks)")
    val dead = Provider("dead", "DeadHost", "https://nonexistent.invalid/v1", "x")
    val horde = Provider("horde", "AI Horde", "https://oai.aihorde.net/v1", "0000000000", mutableListOf())
    val ovh = Provider("ovh", "OVH", "https://oai.endpoints.kepler.ai.cloud.ovh.net/v1", "", mutableListOf())
    try {
        val hm = ChatClient.fetchModels(horde); horde.models.addAll(hm)
        println("horde models: " + hm.take(3))
    } catch (e: Exception) { println("horde /models failed: " + e.message) }
    try {
        val om = ChatClient.fetchModels(ovh); ovh.models.addAll(om)
        println("ovh models: " + om.take(3))
    } catch (e: Exception) { println("ovh /models failed: " + e.message) }
    if (horde.models.isEmpty()) horde.models.add("mistralai/Mistral-7B-Instruct-v0.3")
    if (ovh.models.isEmpty()) ovh.models.add("gpt-3.5-turbo")
    Store.providers.clear(); Store.providers.add(dead); Store.providers.add(horde); Store.providers.add(ovh)
    val hist = listOf(Msg("user", "Reply with just: OK", System.currentTimeMillis()))
    var switched = 0; var done = false; var result = ""; var err = ""
    val t0 = System.currentTimeMillis()
    ChatClient.streamAuto(dead, "test-model", true, "You are terse.", hist, StopFlag(),
        onDelta = {}, onSwitch = { switched++; println("SWITCH -> $it") },
        onDone = { full, tok -> done = true; result = full; println("DONE ($tok tokens, " + (System.currentTimeMillis()-t0)/1000 + "s): $full") },
        onError = { msg, partial -> err = msg; println("ERR: $msg") })
    check("failover fired (at least one switch)", switched > 0)
    check("live reply produced", done && result.isNotBlank(), "err=$err")
    check("active model recorded", ChatClient.lastServed != null, "served=${ChatClient.lastServed}")
    check("switch flagged after failover", ChatClient.lastSwitched)
    println("\nRESULT pass=$pass fail=$fail")
    // Item 5: a FAILing suite must fail CI, not just print it.
    if (fail > 0) kotlin.system.exitProcess(1)
}
