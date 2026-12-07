package bd.desertfox.lightchat

import org.json.JSONObject

/** Wishlist item 3: per-model temperature/max_tokens — ModelParams + Store plumbing. */
fun main() {
    var n = 0; var ok = 0
    fun check(name: String, cond: Boolean) { n++; if (cond) ok++ else println("FAIL $name") }

    // 1. JSON round-trip
    run {
        val p = ModelParams.Params(0.7, 1024)
        val q = ModelParams.Params.from(p.toJson())
        check("round-trip", q.temperature == 0.7 && q.maxTokens == 1024 && !q.isEmpty)
    }
    // 2. temperature only / tokens only
    run {
        val q = ModelParams.Params.from(ModelParams.Params(0.3, null).toJson())
        check("temp-only", q.temperature == 0.3 && q.maxTokens == null && !q.isEmpty)
        val q2 = ModelParams.Params.from(ModelParams.Params(null, 512).toJson())
        check("tokens-only", q2.temperature == null && q2.maxTokens == 512)
    }
    // 3. empty JSON / non-positive maxTokens load as an empty param set
    run {
        val q = ModelParams.Params.from(JSONObject())
        check("empty-json", q.temperature == null && q.maxTokens == null && q.isEmpty)
        val q2 = ModelParams.Params.from(JSONObject().put("maxTokens", 0))
        check("bad-tokens-dropped", q2.maxTokens == null)
    }
    // 4. key shape
    check("key", ModelParams.key("abc", "gpt-x") == "abc:gpt-x")
    // 5. apply onto a chat-completions body
    run {
        val b = JSONObject().put("model", "m")
        ModelParams.apply(b, ModelParams.Params(0.7, 1024), false)
        check("apply-chat", b.optDouble("temperature") == 0.7 && b.optInt("max_tokens") == 1024 &&
            !b.has("max_output_tokens"))
    }
    // 6. apply onto a Responses body (different token-cap field name)
    run {
        val b = JSONObject().put("model", "m")
        ModelParams.apply(b, ModelParams.Params(0.7, 1024), true)
        check("apply-responses", b.optDouble("temperature") == 0.7 &&
            b.optInt("max_output_tokens") == 1024 && !b.has("max_tokens"))
    }
    // 7. nothing set -> nothing sent (P1-4: reasoning models reject temperature)
    run {
        val b = JSONObject().put("model", "m")
        ModelParams.apply(b, ModelParams.Params(null, null), false)
        ModelParams.apply(b, null, false)
        check("apply-empty", b.length() == 1 && b.optString("model") == "m")
    }
    // 8. Store-level set/clear round-trip (no disk writes needed for the map itself)
    run {
        Store.setParams("p1", "model-a", 0.9, 2048)
        val got = Store.params("p1", "model-a")
        check("store-set", got != null && got.temperature == 0.9 && got.maxTokens == 2048)
        Store.setParams("p1", "model-a", null, null)
        check("store-clear", Store.params("p1", "model-a") == null)
        // a different model keeps its own entry
        Store.setParams("p1", "model-b", 0.5, null)
        Store.setParams("p1", "model-a", 0.9, null)
        check("store-keyed", Store.params("p1", "model-b")?.temperature == 0.5)
        check("store-independent", Store.params("p1", "model-a")?.temperature == 0.9)
        Store.setParams("p1", "model-a", null, null)
        Store.setParams("p1", "model-b", null, null)
    }
    // 9. config serialization includes the map (the save path writes modelParams)
    run {
        Store.setParams("p9", "m9", 0.2, 128)
        // The snapshot lives in flushNow; here we check the map is reflected
        // in what Provider-free settings JSON the store would write is not
        // directly reachable, so instead verify the entry survived set+get.
        check("store-persist-entry", Store.params("p9", "m9")?.maxTokens == 128)
        Store.setParams("p9", "m9", null, null)
        check("store-persist-cleared", Store.params("p9", "m9") == null)
    }

    // 10. Settings: estPricePerM round-trip (wishlist item 4)
    run {
        val st = Settings("s", "p", "m").apply { estPricePerM = 2.5 }
        val back = Settings.from(st.toJson())
        check("price-roundtrip", back.estPricePerM == 2.5)
        // old config without the field reads as 0 (estimate off)
        val j = st.toJson(); j.remove("estPricePerM")
        val old = Settings.from(j)
        check("price-default", old.estPricePerM == 0.0)
    }

    // 11. pinned round-trip (wishlist item 2)
    run {
        val c = Conversation("i1", "t", "p", "m", 1L, 2L)
        check("pinned-default", !c.pinned)
        c.pinned = true
        val back = Conversation.from(c.toJson())
        check("pinned-roundtrip", back.pinned)
        val j = c.toJson(); j.remove("pinned")
        check("pinned-old-config", !Conversation.from(j).pinned)
    }
    // 12. markdown export shape (wishlist item 2)
    run {
        val c = Conversation("i2", "My Chat! v2 (beta)", "p", "model-x", 1L, 2L)
        c.messages.add(Msg("user", "hello world", 1L))
        c.messages.add(Msg("assistant", "**hi** there", 2L, 42))
        val md = ChatExport.markdown(c, java.util.Date(0))
        check("md-title", md.startsWith("# My Chat! v2 (beta)"))
        check("md-you", md.contains("## You\n\nhello world"))
        check("md-assistant", md.contains("## Assistant\n\n**hi** there"))
        check("md-blank-skip", !md.contains("## Note"))
        check("md-stamp", md.contains("Exported 1970-01-01"))
        check("slug", ChatExport.slug("My Chat! v2 (beta)") == "my-chat-v2-beta")
        check("slug-fallback", ChatExport.slug("!!!") == "chat")
    }

    // 13. search providers (wishlist item 1)
    run {
        // chain: auto with credentials in priority order, then ddg
        val auto = WebSearch.SearchCfg("auto", "bk", "tk", "https://s.example", "sk", "week")
        check("chain-auto", WebSearch.chainFor(auto) == listOf("brave", "tavily", "searxng", "ddg"))
        val autoPartial = WebSearch.SearchCfg("auto", "", "", "", "", "")
        check("chain-auto-ddg-only", WebSearch.chainFor(autoPartial) == listOf("ddg"))
        val fixed = WebSearch.SearchCfg("tavily", "tk", "tk", "", "", "")
        check("chain-fixed-fallback", WebSearch.chainFor(fixed) == listOf("tavily", "ddg"))
        check("chain-ddg-never-twice", WebSearch.chainFor(WebSearch.SearchCfg("ddg")) == listOf("ddg"))
        // brave JSON parse
        val braveJson = """{"web":{"results":[
            {"title":"A","url":"https://a.example","description":"first"},
            {"title":"","url":"https://b.example","description":"no title"},
            {"title":"C","url":"https://c.example","description":"third"}]}}"""
        val br = WebSearch.parseBrave(braveJson)
        check("brave-parse", br.size == 2 && br[0].title == "A" && br[0].snippet == "first")
        check("brave-parse-bad", WebSearch.parseBrave("not json").isEmpty())
        // tavily / searx JSON parse
        val tavJson = """{"results":[
            {"title":"T1","url":"https://t1.example","content":"c1"},
            {"title":"T2","url":"https://t2.example","content":"c2"}]}"""
        val tv = WebSearch.parseTavily(tavJson)
        check("tavily-parse", tv.size == 2 && tv[1].snippet == "c2")
        check("searx-parse", WebSearch.parseSearx(tavJson).size == 2)
        check("tavily-parse-bad", WebSearch.parseTavily("[]").isEmpty())
        // cap: dedupe by url minus scheme/query, 5 max, snippet clip
        val many = (1..7).map { WebResult("T$it", "s", "https://x.example/r?$it") }
        val capped = WebSearch.cap(many)
        check("cap-max5", capped.size == 5)
        val dupe = WebSearch.cap(listOf(
            WebResult("a", "", "https://same.example/one?z=1"),
            WebResult("b", "", "http://same.example/one")))
        check("cap-dedupe", dupe.size == 1)
        val long = WebSearch.cap(listOf(WebResult("big", "x".repeat(500), "https://y.example")))
        check("cap-snippet-clip", long[0].snippet.length == 400)
        // settings round-trip for the six new fields
        val st = Settings("sp", "dp", "dm")
        st.searchProvider = "brave"; st.searchBraveKey = "k1"
        st.searchTavilyKey = "k2"; st.searchSearxUrl = "https://sx.example"
        st.searchSearxKey = "k3"; st.searchDateFilter = "month"
        val back = Settings.from(st.toJson())
        check("searchcfg-roundtrip", back.searchProvider == "brave" && back.searchBraveKey == "k1" &&
            back.searchTavilyKey == "k2" && back.searchSearxUrl == "https://sx.example" &&
            back.searchSearxKey == "k3" && back.searchDateFilter == "month")
        val oldJ = org.json.JSONObject().put("systemPrompt", "s")
            .put("defaultProviderId", "p").put("defaultModel", "m")
        val fromOld = Settings.from(oldJ)
        check("searchcfg-old-config", fromOld.searchProvider == "auto" &&
            fromOld.searchDateFilter == "" && fromOld.searchBraveKey == "")
        // cfgFrom mirrors the settings into a SearchCfg
        check("cfg-from", WebSearch.cfgFrom(back).provider == "brave")
    }

    println("TestMain13 TOTAL: $n PASS, ${n - ok} FAIL")
    if (ok < n) throw RuntimeException("test failures")
}
