package bd.desertfox.lightchat

/** v1.3.11 item 49: partial-reply flag + retry tail trimming. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    fun user(t: String) = Msg("user", t, 1000L)
    fun asst(t: String, partial: Boolean = false) =
        Msg("assistant", t, 2000L).also { it.partial = partial }
    fun err(t: String = "chat error") = Msg("error", t, 3000L)

    // 1: single trailing error removed, complete assistant above it stays
    run {
        val m = ArrayList<Msg>(); m.add(user("q")); m.add(asst("full answer"))
        m.add(err())
        val r = trimForRetryTail(m)
        ck("t1 error removed", r && m.size == 2 && m.last().role == "assistant")
        ck("t1b complete assistant kept", m[1].content == "full answer" && !m[1].partial)
    }
    // 2: several trailing errors all removed
    run {
        val m = ArrayList<Msg>(); m.add(user("q")); m.add(err("a")); m.add(err("b")); m.add(err("c"))
        val r = trimForRetryTail(m)
        ck("t2 three errors removed", r && m.size == 1 && m.last().role == "user")
    }
    // 3: error + interrupted partial assistant both removed
    run {
        val m = ArrayList<Msg>(); m.add(user("q")); m.add(asst("partial frag", true)); m.add(err())
        val r = trimForRetryTail(m)
        ck("t3 partial+error removed", r && m.size == 1 && m.last().role == "user")
    }
    // 4: error + blank assistant removed (old rule kept)
    run {
        val m = ArrayList<Msg>(); m.add(user("q")); m.add(asst("", false)); m.add(err())
        val r = trimForRetryTail(m)
        ck("t4 blank assistant removed", r && m.size == 1 && m.last().role == "user")
    }
    // 5: complete assistant under errors is NEVER dropped by the retry
    run {
        val m = ArrayList<Msg>(); m.add(user("q")); m.add(asst("keep me", false)); m.add(err())
        trimForRetryTail(m)
        ck("t5 complete reply kept", m.size == 2 && m.last().content == "keep me")
    }
    // 6: clean tail untouched
    run {
        val m = ArrayList<Msg>(); m.add(user("q")); m.add(asst("done"))
        val r = trimForRetryTail(m)
        ck("t6 clean tail untouched", !r && m.size == 2)
    }
    // 7: partial without any error row still replaced
    run {
        val m = ArrayList<Msg>(); m.add(user("q")); m.add(asst("frag", true))
        val r = trimForRetryTail(m)
        ck("t7 lone partial removed", r && m.size == 1 && m.last().role == "user")
    }
    // 8: user tail untouched
    run {
        val m = ArrayList<Msg>(); m.add(user("hello"))
        val r = trimForRetryTail(m)
        ck("t8 user tail untouched", !r && m.size == 1)
    }
    // 9: empty list safe
    ck("t9 empty safe", !trimForRetryTail(ArrayList()))

    // 10: JSON round-trip keeps partial=true
    run {
        val a = asst("frag", true)
        val b = Msg.from(a.toJson())
        ck("t10 partial round-trips", b.partial && b.content == "frag")
    }
    // 11: complete reply stays complete across JSON
    run {
        val a = asst("done", false)
        val b = Msg.from(a.toJson())
        ck("t11 no partial key", !b.partial && !a.toJson().has("partial"))
    }
    // 12: old stores without the key load as complete
    run {
        val o = org.json.JSONObject()
        o.put("role", "assistant"); o.put("content", "old"); o.put("ts", 5L)
        val b = Msg.from(o)
        ck("t12 missing key defaults false", !b.partial)
    }
    // 13: queued + partial persist together
    run {
        val a = user("q").also { it.queued = true }
        val b = Msg.from(a.toJson())
        ck("t13 queued still round-trips", b.queued && !b.partial)
    }
    // 14: failStream marking is what flips the flag — simulate: partial content kept
    run {
        val m = ArrayList<Msg>(); m.add(user("q"))
        val placeholder = Msg("assistant", "", 9L)
        m.add(placeholder)
        // failStream with partial text carried
        val partial = "Genetic Sonogram (Genetic Ultra"
        placeholder.content = partial
        placeholder.partial = true
        m.add(err("net died"))
        val r = trimForRetryTail(m)
        ck("t14 real dup scenario cleaned", r && m.size == 1 && m.last().role == "user")
    }

    // 14 (v1.3.15): error + note + partial assistant - the UI-only note
    // must not stop the trim, or the retry streams a second copy under
    // the old partial.
    run {
        val m = ArrayList<Msg>(); m.add(user("q")); m.add(asst("frag", true))
        m.add(Msg("note", "\uD83D\uDEE0 tool", 4000L)); m.add(err())
        val r = trimForRetryTail(m)
        ck("t14 note+partial+error removed", r && m.size == 1 && m.last().role == "user")
    }
    // 15 (v1.3.15): note above a COMPLETE reply stays - only the tail is
    // touched, never a finished answer.
    run {
        val m = ArrayList<Msg>(); m.add(user("q"))
        m.add(Msg("note", "\uD83D\uDD0D searched", 4000L)); m.add(asst("full answer"))
        val r = trimForRetryTail(m)
        ck("t15 note above complete kept", !r && m.size == 3 && m[1].role == "note")
    }
    // 16 (v1.3.15): trailing notes with a complete reply above an error -
    // the note is dropped with the tail, the finished answer is kept.
    run {
        val m = ArrayList<Msg>(); m.add(user("q")); m.add(asst("full answer"))
        m.add(Msg("note", "\uD83D\uDD0D searched", 4000L)); m.add(err())
        val r = trimForRetryTail(m)
        ck("t16 error+note dropped, reply kept", r && m.size == 2 && m.last().content == "full answer")
    }

    println("TestMain24 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
