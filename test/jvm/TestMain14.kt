package bd.desertfox.lightchat

import org.json.JSONObject

/** Wishlist item 6 (offline queue): the persistence side of the queue —
 *  queued survives a save/reload round-trip so a message queued while
 *  offline still shows its hint after the app is killed. */
fun main() {
    var n = 0; var ok = 0
    fun check(name: String, cond: Boolean) { n++; if (cond) ok++ else println("FAIL $name") }

    // 1. queued flag round-trips through toJson/from
    run {
        val m = Msg("user", "hello offline", 123L)
        m.queued = true
        val m2 = Msg.from(m.toJson())
        check("round-trip", m2.queued && m2.content == "hello offline" && m2.role == "user")
    }
    // 2. queued=false stays out of the json (no extra bytes for normal msgs)
    run {
        val m = Msg("user", "hi", 5L)
        check("absent-key", !m.toJson().has("queued"))
    }
    // 3. queued=false round-trips as false
    run {
        val m2 = Msg.from(Msg("user", "hi", 5L).toJson())
        check("default-false", !m2.queued)
    }
    // 4. queued survives with attachments too
    run {
        val m = Msg("user", "pic offline", 9L)
        m.queued = true
        m.atts.add(Att("att1", "x.jpg", "image/jpeg", "/tmp/x.jpg", 1000L, "image"))
        val m2 = Msg.from(m.toJson())
        check("with-atts", m2.queued && m2.atts.size == 1)
    }
    // 5. flush-pick logic: the first chat (newest-first store order) holding
    //    any queued user message wins — mirrors flushOutbox's predicate
    run {
        data class FC(val id: String, val flags: List<Boolean>)
        val chats = listOf(FC("b", listOf(false, false)), FC("a", listOf(false, true)))
        val picked = chats.firstOrNull { ch -> ch.flags.any { it } }
        check("flush-pick", picked?.id == "a")
    }
    println("TestMain14 TOTAL: $ok PASS, ${n - ok} FAIL")
    if (n - ok > 0) kotlin.system.exitProcess(1)
}
