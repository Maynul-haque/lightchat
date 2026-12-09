package bd.desertfox.lightchat

var p6 = 0; var f6 = 0
fun check6(name: String, cond: Boolean, extra: String = "") {
    if (cond) { p6++; println("PASS  $name") } else { f6++; println("FAIL  $name  $extra") }
}

fun http6(url: String, method: String, body: String? = null, auth: String? = null): Pair<Int, String> {
    val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
    c.requestMethod = method
    c.connectTimeout = 5000
    c.readTimeout = 90_000
    if (auth != null) c.setRequestProperty("Authorization", auth)
    if (body != null) { c.doOutput = true; c.getOutputStream().write(body.toByteArray()) }
    val code = c.responseCode
    val text = (if (code < 400) c.inputStream else c.errorStream).bufferedReader().readText()
    return code to text
}

fun main() {
    // ---- CatalogCore.parse: the live feed shape, chat models only
    val feed = """{"version":"2026.12.06","generatedAt":"x","tier":"monthly",
      "counts":{"platforms":2,"models":4},
      "platforms":[{"id":"groq","name":"Groq"},{"id":"cloudflare","name":"Cloudflare Workers AI"}],
      "models":[
        {"platform":"groq","modelId":"llama-3","displayName":"Llama 3","modality":"text","enabled":true,"contextWindow":131072,"supportsVision":false,"supportsTools":true},
        {"platform":"cloudflare","modelId":"aura-1","displayName":"Aura","modality":"audio","enabled":true},
        {"platform":"groq","modelId":"dead","modality":"text","enabled":false},
        {"platform":"groq","modelId":"vision","modality":"","enabled":true,"supportsVision":true}]}"""
    val cat = CatalogCore.parse(feed)
    check6("catalog: parsed", cat != null)
    check6("catalog: chat-only rows", cat!!.entries.size == 2, "got ${cat.entries.size}")
    check6("catalog: version + counts", cat.version == "2026.12.06" && cat.modelCount == 4 && cat.platformCount == 2)
    check6("catalog: context + flags", cat.entries.any {
        it.modelId == "llama-3" && it.contextWindow == 131072L && it.tools && it.platformName == "Groq" })
    check6("catalog: garbage rejected",
        CatalogCore.parse("not json") == null && CatalogCore.parse("{}") == null && CatalogCore.parse("") == null)

    // ---- KeyImport: FreeLLMAPI export shapes
    Router.reset()
    val arr = """[{"name":"Mine","baseUrl":"https://api.example.com/v1","apiKey":"sk-1","models":["a","b"]},
                   {"name":"Mine","baseUrl":"https://api.example.com/v1","apiKey":"sk-2"},
                   {"name":"NoKey","baseUrl":"https://api.example.com/v1"}]"""
    val got1 = KeyImport.parse(arr)
    check6("keyimport: array, dup skipped, keyless skipped",
        got1.size == 1 && got1[0].models.size == 2 && got1[0].apiKey == "sk-1", "n=${got1.size}")
    val keys = """{"keys":[{"platform":"groq","key":"gq-9"}],
                   "models":[{"platform":"groq","modelId":"llama-3.3-70b"},{"platform":"openrouter","modelId":"x"}]}"""
    val got2 = KeyImport.parse(keys)
    check6("keyimport: platform id matched to catalog",
        got2.size == 1 && got2[0].baseUrl.contains("groq.com"),
        "n=${got2.size} url=${got2.firstOrNull()?.baseUrl}")
    check6("keyimport: roster models merged",
        got2.firstOrNull()?.models?.contains("llama-3.3-70b") == true)
    check6("keyimport: unknown platform skipped",
        KeyImport.parse("""{"keys":[{"platform":"zzz-unknown","key":"k"}]}""").isEmpty())
    check6("keyimport: garbage in, nothing out",
        KeyImport.parse("hello").isEmpty() && KeyImport.parse("").isEmpty())

    // ---- Settings round-trip: the new v1.0.0 fields survive a save/load
    val s = Settings("sys", "", "")
    s.theme = "light"; s.serverPort = 3001; s.serverAutoStart = true
    s.serverBatteryGuard = true; s.unifiedKey = "lc-abc"; s.catalogSyncedAt = 12345L
    s.routingStrategy = "smartest"
    val s2 = Settings.from(s.toJson())
    check6("settings: round-trip", s2.theme == "light" && s2.serverPort == 3001 && s2.serverAutoStart &&
        s2.serverBatteryGuard && s2.unifiedKey == "lc-abc" && s2.catalogSyncedAt == 12345L &&
        s2.routingStrategy == "smartest",
        "t=${s2.theme} p=${s2.serverPort} k=${s2.unifiedKey} r=${s2.routingStrategy}")

    // ---- Router: the four score strategies order the chain correctly
    fun stat(id: String, att: Int, ok: Int, lat: Long) {
        Store.stats[id] = Stats(att, ok, 0, lat)
    }
    val primary = Provider("p", "Primary", "u", "k", mutableListOf("m"))
    Router.reset(); Store.stats.clear(); Store.providers.clear()
    val fast = Provider("f", "Fast", "u", "k", mutableListOf("m"))
    val slow = Provider("s", "Slow", "u", "k", mutableListOf("m"))
    Store.providers.add(primary); Store.providers.add(fast); Store.providers.add(slow)
    stat("f", 10, 10, 500); stat("s", 10, 10, 20000)
    Store.settings.routingStrategy = "fastest"
    check6("router: fastest puts the quick provider first",
        Router.candidates(primary, "m", true)[1].p.id == "f",
        "got ${Router.candidates(primary, "m", true)[1].p.id}")

    Router.reset(); Store.stats.clear(); Store.providers.clear()
    val flaky = Provider("fl", "FlakyFast", "u", "k", mutableListOf("m"))
    val steady = Provider("st", "Steady", "u", "k", mutableListOf("m"))
    Store.providers.add(primary); Store.providers.add(flaky); Store.providers.add(steady)
    stat("fl", 10, 5, 500); stat("st", 10, 10, 8000)
    Store.settings.routingStrategy = "reliable"
    check6("router: reliable prefers the steady record",
        Router.candidates(primary, "m", true)[1].p.id == "st",
        "got ${Router.candidates(primary, "m", true)[1].p.id}")

    Router.reset(); Store.stats.clear(); Store.providers.clear()
    val top = Provider("t", "Top", "u", "k", mutableListOf("m")); top.priority = 0
    val bottom = Provider("b", "Bottom", "u", "k", mutableListOf("m")); bottom.priority = 5
    Store.providers.add(primary); Store.providers.add(top); Store.providers.add(bottom)
    stat("t", 10, 5, 5000); stat("b", 10, 10, 8000)
    Store.settings.routingStrategy = "smartest"
    check6("router: smartest prefers the top of the chain",
        Router.candidates(primary, "m", true)[1].p.id == "t",
        "got ${Router.candidates(primary, "m", true)[1].p.id}")

    Store.settings.routingStrategy = "thompson"
    stat("t", 10, 10, 0); stat("b", 10, 0, 0)
    var topFirst = 0
    for (i in 0 until 20) if (Router.candidates(primary, "m", true)[1].p.id == "t") topFirst++
    check6("router: thompson floats the proven provider", topFirst >= 15, "won $topFirst/20")

    // quota + auto=false
    Router.reset(); Store.stats.clear(); Store.providers.clear()
    val q1 = Provider("q1", "Full", "u", "k", mutableListOf("m")); q1.dailyLimit = 5
    q1.dailyDay = Router.todayUTC(); q1.dailyUsed = 5
    // Bug hunt: v1.2.0 made per-key keyUsed the real quota gate (dailyUsed is
    // only the display counter) — the test must exhaust the KEY, not the legacy field.
    q1.keyUsed[0] = 5
    val q2 = Provider("q2", "Free", "u", "k", mutableListOf("m"))
    Store.providers.add(primary); Store.providers.add(q1); Store.providers.add(q2)
    Store.settings.routingStrategy = "priority"
    check6("router: quota-exhausted provider is out of the chain",
        Router.candidates(primary, "m", true).none { it.p.id == "q1" })
    check6("router: auto off = primary only", Router.candidates(primary, "m", false).size == 1)

    // ---- LanServer: real socket E2E — auth, models, OpenAI + Anthropic chat
    Store.providers.clear(); Store.stats.clear()
    val good = Provider("good", "Good", "http://127.0.0.1:8931/good/v1", "gk", mutableListOf("g1"))
    val jgood = Provider("jgood", "Json", "http://127.0.0.1:8931/json/good/v1", "gk", mutableListOf("jm"))
    Store.providers.add(good); Store.providers.add(jgood)
    Store.settings.unifiedKey = "lc-suite6"
    Store.settings.defaultProviderId = "good"
    Store.settings.routingStrategy = "priority"
    LanServer.port = 8932
    LanServer.start()
    Thread.sleep(300)
    val (c1, b1) = http6("http://127.0.0.1:8932/v1/models", "GET", auth = "Bearer wrong")
    check6("server: wrong unified key rejected", c1 == 401, "code=$c1 body=${b1.take(60)}")
    val (c2, b2) = http6("http://127.0.0.1:8932/v1/models", "GET", auth = "Bearer lc-suite6")
    check6("server: /v1/models lists the chain", c2 == 200 && b2.contains("g1"), "code=$c2 body=${b2.take(80)}")
    val (c3, b3) = http6("http://127.0.0.1:8932/v1/chat/completions", "POST",
        """{"model":"good/g1","messages":[{"role":"user","content":"hi"}],"stream":true}""",
        auth = "lc-suite6")
    check6("server: streamed OpenAI reply through the chain",
        c3 == 200 && b3.contains("\"content\":\"hel\"") && b3.contains("\"content\":\"lo\"") &&
            b3.contains("[DONE]"), "code=$c3 body=${b3.take(120)}")
    val (c4, b4) = http6("http://127.0.0.1:8932/v1/chat/completions", "POST",
        """{"model":"jgood/jm","messages":[{"role":"user","content":"hi"}]}""", auth = "Bearer lc-suite6")
    check6("server: non-streamed OpenAI reply",
        c4 == 200 && b4.contains("hello"), "code=$c4 body=${b4.take(120)}")
    val (c5, b5) = http6("http://127.0.0.1:8932/v1/messages", "POST",
        """{"model":"jgood/jm","messages":[{"role":"user","content":"hi"}]}""", auth = "Bearer lc-suite6")
    check6("server: Anthropic-shaped endpoint",
        c5 == 200 && b5.contains("hello"), "code=$c5 body=${b5.take(120)}")
    val (c6, _) = http6("http://127.0.0.1:8932/v1/nope", "GET", auth = "Bearer lc-suite6")
    check6("server: unknown route 404", c6 == 404)
    Store.settings.unifiedKey = ""
    val (c7, _) = http6("http://127.0.0.1:8932/v1/models", "GET")
    // Bug hunt: P0-4 made a blank key FAIL CLOSED (503) while the server
    // runs — the old open-when-blank behavior is gone by design.
    check6("server: blank unified key refused (fail-closed)", c7 == 503, "code=$c7")
    Store.settings.unifiedKey = "lc-suite6"
    check6("server: recent-request log filled", LanServer.recent().size >= 3,
        "n=${LanServer.recent().size}")
    LanServer.stop()
    check6("server: stops cleanly", !LanServer.isRunning())

    println("SUITE6: $p6 passed, $f6 failed")
    if (f6 > 0) kotlin.system.exitProcess(1)
}
