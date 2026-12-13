package bd.desertfox.lightchat

import org.json.JSONObject

/** v1.3.7: items 39/40/42 — the dead-model registry, Settings persistence
 *  of themeStyle + deadModels, and the router skipping dead candidates. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    // Settings roundtrip: themeStyle + the dead-model registry survive json.
    val s = Settings("sys", "", "m")
    ck("s1 themeStyle default classic", s.themeStyle == "classic")
    s.themeStyle = "material"
    s.deadModels.getOrPut("anyapi") { LinkedHashSet() }
        .addAll(listOf("respan/span-01-lite", "convai/laya"))
    val s2 = Settings.from(s.toJson())
    ck("s2 themeStyle roundtrip", s2.themeStyle == "material")
    ck("s3 deadModels roundtrip",
        s2.deadModels["anyapi"]?.contains("respan/span-01-lite") == true &&
        s2.deadModels["anyapi"]?.size == 2)
    ck("s4 old config without the fields keeps defaults",
        Settings.from(JSONObject("{}")).themeStyle == "classic" &&
        Settings.from(JSONObject("{}")).deadModels.isEmpty())

    // Router dead registry
    Router.reset()
    val p = Provider(id = "tp", name = "anyapi", baseUrl = "https://t.io", apiKey = "k")
    val c1 = Router.Candidate(p, "respan/span-01-lite")
    val c2 = Router.Candidate(p, "google/gemini-2.5-flash-lite")
    ck("r1 not dead by default", !Router.isDead(c1))
    Store.settings = s2
    s2.deadModels.getOrPut("tp") { LinkedHashSet() }.add("respan/span-01-lite")
    ck("r2 dead when registered", Router.isDead(c1))
    ck("r3 live model not dead", !Router.isDead(c2))
    // A permanent "does not exist" answer marks the model dead and sets NO
    // cooldown — it is not coming back on its own.
    Router.reset()
    Router.cool(c1, "404 — Model 'respan/span-01-lite' does not exist. See available models: GET /v1/models")
    ck("r4 permanent error marks dead", Router.isDead(c1))
    ck("r5 permanent error sets no cooldown", !Router.isCool(c1))
    // The "answers only ..." relay error is permanent too.
    Router.reset()
    Router.cool(c1, "404 — This model answers only /v1/decisions and /v1/systemone.")
    ck("r6 answers-only marks dead", Router.isDead(c1))
    // A plain 429 still cools temporarily and never kills the model.
    Router.reset()
    Router.cool(c2, "429 — Rate limit reached: free-tier daily cap")
    ck("r7 429 cools only", Router.isCool(c2) && !Router.isDead(c2))
    Router.reset()
    // clearDead on a fresh model-list fetch re-enables the model.
    Router.clearDead("tp")
    ck("r8 clearDead wipes the provider", !Router.isDead(c1) && s2.deadModels["tp"] == null)

    // candidates() skips dead models in the auto chain.
    s2.deadModels.getOrPut("tp") { LinkedHashSet() }.add("respan/span-01-lite")
    p.models.clear()
    p.models.addAll(listOf("respan/span-01-lite", "google/gemini-2.5-flash-lite", "other"))
    val cands = Router.candidates(p, "google/gemini-2.5-flash-lite", true)
    ck("r9 chain skips the dead model",
        cands.none { it.p.name == "anyapi" && it.model == "respan/span-01-lite" })
    ck("r10 chain keeps the live models",
        cands.any { it.model == "google/gemini-2.5-flash-lite" } &&
        cands.any { it.model == "other" })
    // The explicit first candidate is kept even when dead — the user picked it.
    val cands2 = Router.candidates(p, "respan/span-01-lite", true)
    ck("r11 explicit pick stays first", cands2.firstOrNull()?.model == "respan/span-01-lite")

    Store.settings = Settings("You are a helpful assistant.", "", "")
    Router.reset()
    println("TestMain21 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
