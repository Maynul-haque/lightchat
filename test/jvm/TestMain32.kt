package bd.desertfox.lightchat

/** v1.4.6: items 69-73 — string-only content retry, compaction backoff
 *  state, 30 s combo first-response window, trace shape hints. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    // item 71: the combo first-response window is 30 s now.
    ck("combo window 30s", ChatClient.COMBO_FIRST_RESPONSE_MS == 30_000L)

    // item 73: shape hints — what WE sent at messages[N].
    val h = ChatClient.historyJson("", listOf(
        Msg("user", "hello", 1L), Msg("assistant", "hi there", 2L)))
    ck("plain history built", h.length() == 2)
    ck("shape idx0 user string",
        ChatClient.shapeHint("messages[0].content must be a string") ==
            "messages[0] = role user, string content, 5 chars")
    ck("shape idx1 assistant", ChatClient.shapeHint("messages[1].content must be a string")!!
        .startsWith("messages[1] = role assistant, string content"))
    val h2 = ChatClient.historyJson("SYS", listOf(Msg("user", "hello", 1L)))
    ck("shape idx0 system with system prompt",
        ChatClient.shapeHint("messages[0]...") == "messages[0] = role system, string content")
    ck("shape out of range", ChatClient.shapeHint("messages[9].content must be a string")!!
        .contains("beyond"))
    ck("shape no index", ChatClient.shapeHint("some unrelated error") == "")

    // item 69: stringify renders an attachment message as plain text.
    val img = Msg("user", "look at this", 1L, 0,
        mutableListOf(Att("a1", "pic.jpg", "image/jpeg", "x", 10, "image")))
    val cs = Attachments.contentString(img)
    ck("contentString keeps text", cs.startsWith("look at this"))
    ck("contentString image note", cs.contains("1 image(s) in this message were not sent"))
    ck("contentString no image_url", !cs.contains("image_url"))
    val hs = ChatClient.historyJson("", listOf(img), null, true, true, "", "", true)
    ck("stringify sends string content", hs.getJSONObject(0).get("content") is String)
    ck("stringify shape notes it", ChatClient.shapeHint("messages[0].content must be a string")!!
        .contains("stringified"))
    ck("contentString no attachments passthrough",
        Attachments.contentString(Msg("user", "plain", 1L)) == "plain")

    // item 70: compaction backoff state survives a save/load round-trip.
    val c = Conversation("id1", "t", "p", "m", 1L, 2L, ArrayList())
    c.compRetryAt = 12345L
    val c2 = Conversation.from(c.toJson())
    ck("compRetryAt round-trip", c2.compRetryAt == 12345L)
    val c3 = Conversation("id2", "t", "p", "m", 1L, 2L, ArrayList())
    val c4 = Conversation.from(c3.toJson())
    ck("compRetryAt defaults 0", c4.compRetryAt == 0L)

    println("TestMain32 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
