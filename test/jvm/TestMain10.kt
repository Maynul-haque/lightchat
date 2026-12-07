package bd.desertfox.lightchat

/** P1-3 tests: the cooldown sweep clears expired entries and keeps live ones. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }
    fun map(field: String) = run {
        val f = Router.javaClass.getDeclaredField(field); f.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        f.get(null) as java.util.concurrent.ConcurrentHashMap<String, Long>
    }

    Router.reset()
    val model = map("modelCool"); val prov = map("providerCool"); val keys = map("keyCool")
    val past = System.currentTimeMillis() - 1000
    val future = System.currentTimeMillis() + 60_000
    model["a|gpt"] = past; prov["a"] = future; keys["a|0"] = past
    Router.sweep()
    ck("rt-1 expired model cooldown gone", !model.containsKey("a|gpt"))
    ck("rt-2 live provider cooldown kept", prov.containsKey("a"))
    ck("rt-3 expired key cooldown gone", !keys.containsKey("a|0"))
    // Real flow still works: cool then isCool, then sweep clears it later.
    Router.reset()
    val p = Provider(id = "tp", name = "T", baseUrl = "https://t.io", keys = mutableListOf("k"))
    val c = Router.Candidate(p, "m")
    Router.cool(c, "429 — busy")
    ck("rt-4 cool parks candidate", Router.isCool(c))
    Router.sweep(System.currentTimeMillis() + 200_000)
    ck("rt-5 sweep clears after limit window", !Router.isCool(c))
    Router.reset()
    println("TestMain10 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
