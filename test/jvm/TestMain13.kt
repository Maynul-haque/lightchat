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

    println("TestMain13 TOTAL: $n PASS, ${n - ok} FAIL")
    if (ok < n) throw RuntimeException("test failures")
}
