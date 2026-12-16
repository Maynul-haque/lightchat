package bd.desertfox.lightchat

import org.json.JSONArray
import org.json.JSONObject

/** Bug-fix round Dec 16 2026 (static review): regression tests for the
 *  stream-lifecycle, store-persistence, outbox, attachment-read and combo
 *  failover fixes. Pure JVM, no Android. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    // ---- item 1: per-request web-search sources ----
    run {
        val s = RequestWebSources()
        ck("r1 fresh holder empty", s.take().isEmpty())
        val rs = listOf(WebResult("t", "sn", "u"))
        s.set(rs)
        val got = s.take()
        ck("r1 set then take", got.size == 1 && got[0].url == "u")
        ck("r1 take clears", s.take().isEmpty())
        s.set(rs); s.clear()
        ck("r1 explicit clear", s.take().isEmpty())
    }

    // ---- item 2: stream owner + stale guard ----
    run {
        val a = Conversation("a", "A", "", "", 1L, 1L)
        val b = Conversation("b", "B", "", "", 2L, 2L)
        ck("r2 owner by id", streamOwnerConv(listOf(a, b), "b") === b)
        ck("r2 owner null id", streamOwnerConv(listOf(a), null) == null)
        ck("r2 owner blank id", streamOwnerConv(listOf(a), "") == null)
        ck("r2 owner unknown id", streamOwnerConv(listOf(a), "zzz") == null)
        val f1 = StopFlag(); val f2 = StopFlag()
        ck("r2 stale when other stream owns slot", streamCallbackStale(f2, f1))
        ck("r2 not stale when own slot", !streamCallbackStale(f1, f1))
        ck("r2 not stale when slot idle", !streamCallbackStale(null, f1))
    }

    // ---- item 3: load-failure flags reset + parse seams ----
    run {
        Store.resetLoadFailFlags()
        ck("r3 reset clears both", !Store.configLoadFailed && !Store.chatsLoadFailed)
        ck("r3 corrupt config refused", !Store.loadConfigText("{ definitely not json"))
        // one good provider + one junk entry: the junk entry parses to an
        // empty provider (per-entry fields are all optional) — the FILE is
        // still good, so the parse must succeed.
        val good = Provider("p1", "P One", "https://x/v1", "k").toJson()
        val cfg = JSONObject().put("providers", JSONArray().put(good).put(JSONObject().put("junk", 1))).toString()
        val nBefore = Store.providers.size
        ck("r3 config with junk entry accepted", Store.loadConfigText(cfg))
        ck("r3 config providers loaded", Store.providers.size == nBefore + 2)
        Store.resetLoadFailFlags()
        ck("r3 corrupt chats refused", !Store.loadChatsText("[ not an array "))
        val cj = Conversation("c1", "Hello", "", "", 1L, 2L).toJson()
        val chArr = JSONArray().put(cj).toString()
        val nChBefore = Store.chats.size
        ck("r3 chats accepted", Store.loadChatsText(chArr))
        ck("r3 chats loaded", Store.chats.size == nChBefore + 1)
        // gate cycle: corrupt cycle blocks the failed file, clean cycle restores it
        Store.configLoadFailed = true
        Store.configDirty = true; Store.chatsDirty = true
        val r = Store.consumeDirtyFlags(true, true)
        ck("r3 gate blocks failed-load config", r.first == false)
        ck("r3 gate still writes chats", r.second == true)
        Store.resetLoadFailFlags()
        Store.configDirty = true; Store.chatsDirty = true
        val r2 = Store.consumeDirtyFlags(true, true)
        ck("r3 clean cycle persists again", r2.first == true && r2.second == true)
        ck("r3 flags consumed", !Store.configDirty && !Store.chatsDirty)
    }

    // ---- item 4: single-flight dirty consume + failed-write restore ----
    run {
        Store.resetLoadFailFlags()
        Store.configDirty = true; Store.chatsDirty = true
        // 8 threads race one consume: exactly one may take each file.
        val res = java.util.Collections.synchronizedList(ArrayList<Pair<Boolean, Boolean>>())
        val ts = ArrayList<Thread>()
        for (i in 0 until 8) {
            ts.add(Thread { res.add(Store.consumeDirtyFlags(true, true)) })
        }
        ts.forEach { it.start() }; ts.forEach { it.join() }
        ck("r4 exactly one config write", res.count { it.first } == 1)
        ck("r4 exactly one chats write", res.count { it.second } == 1)
        // a failed write re-marks only the file(s) that never landed
        Store.consumeDirtyFlags(true, true)
        Store.restoreDirtyOnWriteFailure(writeConfig = true, writeChats = true,
            cfgDone = true, chatsDone = false)
        ck("r4 config stayed consumed", !Store.configDirty)
        ck("r4 chats re-marked", Store.chatsDirty)
        Store.chatsDirty = false
    }

    // ---- item 5: outbox flush pick ----
    run {
        val q = fun(c: Conversation, t: Long) = Msg("user", "hi", t).also { it.queued = true }
        val a = Conversation("a", "A", "", "", 1L, 1L)
        val b = Conversation("b", "B", "", "", 2L, 2L)
        ck("r5 nothing queued", outboxFlushPick(listOf(a, b), null) == null)
        a.messages.add(q(a, 100L))
        ck("r5 oldest queued wins", outboxFlushPick(listOf(a, b), null) === a)
        b.messages.add(q(b, 50L))
        ck("r5 older message wins over list order", outboxFlushPick(listOf(a, b), null) === b)
        // the current chat wins even when another chat holds an older row
        val a2 = Conversation("a2", "A2", "", "", 3L, 3L)
        a2.messages.add(q(a2, 10L))
        ck("r5 current chat preferred", outboxFlushPick(listOf(a2, b), b) === b)
        // mixed chat: queued + already-sent rows still picked
        val m = Conversation("m", "M", "", "", 4L, 4L)
        m.messages.add(Msg("user", "sent", 5L))
        m.messages.add(q(m, 6L))
        ck("r5 mixed chat picked", outboxFlushPick(listOf(m), null) === m)
    }

    // ---- item 7: attachment text read fills the cap across short reads ----
    run {
        val data = "0123456789".toByteArray(Charsets.UTF_8)
        val oneByte = object : java.io.InputStream() {
            var i = 0
            override fun read(): Int = if (i < data.size) data[i++].toInt() else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (i >= data.size) return -1
                b[off] = data[i++]; return 1
            }
        }
        val full = Attachments.readStreamCap(oneByte, data.size)
        ck("r7 one-byte reads fill whole buffer", full == "0123456789")
        val early = object : java.io.InputStream() {
            var i = 0
            override fun read(): Int = if (i < 3) data[i++].toInt() else -1
        }
        ck("r7 early EOF keeps partial", Attachments.readStreamCap(early, 5) == "012")
        ck("r7 zero cap empty", Attachments.readStreamCap(oneByte, 0) == "")
        // real file path still works end to end
        val f = java.io.File.createTempFile("lc35", ".txt")
        f.writeText("abcdefghij")
        ck("r7 file read full", Attachments.readTextCap(f, 100) == "abcdefghij")
        ck("r7 file read capped", Attachments.readTextCap(f, 4) == "abcd")
        f.delete()
    }

    // ---- item 8: combo key-loop decision ----
    run {
        ck("r8 done stops loop", comboKeyLoopNext("done", false, true, 3) == "stop")
        ck("r8 fail stops loop", comboKeyLoopNext("fail", false, true, 3) == "stop")
        ck("r8 candidate-level timeout skips keys", comboKeyLoopNext("next", true, true, 3) == "candidate")
        ck("r8 key failure rotates keys", comboKeyLoopNext("next", false, true, 3) == "key")
        ck("r8 single key stops", comboKeyLoopNext("next", false, true, 1) == "stop")
        ck("r8 no available key stops", comboKeyLoopNext("next", false, false, 5) == "stop")
    }

    println("TestMain35 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
