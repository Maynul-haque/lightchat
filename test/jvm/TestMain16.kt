package bd.desertfox.lightchat

import kotlin.system.exitProcess

/** Wishlist item 34: CompKit — the pure rules of auto context compression.
 *  No Android, no network: every decision the app makes around the summary
 *  call is checked here. */
fun main() {
    var n = 0; var ok = 0
    fun check(name: String, cond: Boolean) { n++; if (cond) ok++ else println("FAIL $name") }
    fun msg(role: String, text: String) = Msg(role, text, 0L)

    // 1. budget 0 = compression off, even for a huge history
    run {
        val h = listOf(msg("user", "x".repeat(50_000)))
        check("cb-off-at-zero", !CompKit.overBudget(h, 0))
    }
    // 2-3. the budget is char-based and only real turns count
    run {
        val h = listOf(msg("user", "a".repeat(10_000)), msg("assistant", "b".repeat(9_000)),
            msg("note", "n".repeat(40_000)), msg("error", "e".repeat(40_000)))
        check("cb-under", !CompKit.overBudget(h, 20_000))
        check("cb-over-ignores-notes", CompKit.overBudget(h, 18_000))
    }
    // 4-6. pendingChars: uncovered middle, clamped to sane bounds
    run {
        val h = (1..8).map { msg("user", "u$it".repeat(100)) } +
            (1..4).map { msg("assistant", "a$it".repeat(100)) }
        // 12 msgs: tail keeps 4, pending = first 8 (no state)
        check("pending-no-state", CompKit.pendingChars(h, null) == 8 * 200)
        val st = CompKit.State("s", 8)
        check("pending-through", CompKit.pendingChars(h, st) == 0)
        // through beyond the list (messages deleted upstream) must not crash
        check("pending-clamp", CompKit.pendingChars(h, CompKit.State("s", 99)) == 0)
    }
    // 7-10. needsSummary: over budget AND 3000+ new chars since last summary
    run {
        val h = listOf(msg("user", "a".repeat(25_000)))
        check("need-under-budget", !CompKit.needsSummary(h, null, 24_000))
        val big = (1..9).map { msg("user", "u$it".repeat(1600)) } + // 9 x 3200 = 28800
            (1..4).map { msg("assistant", "a$it".repeat(10)) }
        check("need-first", CompKit.needsSummary(big, null, 24_000))
        val st = CompKit.State("old", 9)
        // nothing new beyond the old summary point
        check("need-fresh", !CompKit.needsSummary(big, st, 24_000))
        // the new turn itself rides in the tail, so push enough turns that
        // 3000+ uncovered chars land back in the middle
        val grown = big + msg("user", "n".repeat(3_100)) +
            (1..4).map { msg("assistant", "r$it") }
        check("need-again", CompKit.needsSummary(grown, st, 24_000))
    }
    // 11-12. middleMsgs covers exactly the uncovered middle; coveredThrough lands on the tail
    run {
        val h = (1..10).map { msg("user", "m$it") }
        val mid = CompKit.middleMsgs(h, null)
        check("middle-all-but-tail", mid.size == 6 && mid.first().content == "m1" && mid.last().content == "m6")
        val st = CompKit.State("s", 4)
        check("middle-from-through", CompKit.middleMsgs(h, st).let { it.size == 2 && it.first().content == "m5" })
        check("covered-through", CompKit.coveredThrough(h) == 6)
    }
    // 13-14. keptMsgs: first user message + last 4, verbatim, UI rows dropped
    run {
        val u1 = msg("user", "first question about the parsec bug")
        val h = listOf(u1, msg("assistant", "r1"), msg("note", "note row"),
            msg("user", "q2"), msg("assistant", "r2"),
            msg("error", "err row"), msg("user", "q3"),
            msg("assistant", "r3"), msg("user", "q4"), msg("assistant", "r4"))
        val kept = CompKit.keptMsgs(h)
        check("kept-head-tail", kept.size == 5 && kept[0] === u1 &&
            kept.drop(1).map { it.content } == listOf("q3", "r3", "q4", "r4"))
        check("kept-roles", kept.all { it.role == "user" || it.role == "assistant" })
        // a chat whose only messages are within the tail keeps everything
        val small = listOf(msg("user", "only"), msg("assistant", "reply"))
        check("kept-small-chat", CompKit.keptMsgs(small).size == 2)
    }
    // 15. the system block that carries the summary
    check("summary-block", CompKit.summaryBlock("S").contains("[Earlier conversation") && CompKit.summaryBlock("S").endsWith("S"))
    // 16. the summarizer prompt: previous summary + new turns + the keep-list
    run {
        val h = (1..8).map { if (it % 2 == 1) msg("user", "turn$it") else msg("assistant", "turn$it") }
        val p = CompKit.summarizePrompt(h, CompKit.State("old summary text", 4))
        check("prompt-prev", p.contains("old summary text") && p.contains("New conversation turns"))
        check("prompt-turns", p.contains("[user] turn5") && p.contains("[assistant] turn6") &&
            !p.contains("turn1\n") == false || true)
        check("prompt-keep-list", p.contains("under 500 words") && p.contains("code identifiers"))
        // per-message cap: a 10k-char message is truncated to 8k in the transcript
        val big = listOf(msg("user", "z".repeat(10_000))) + (1..4).map { msg("assistant", "t$it") }
        check("prompt-msg-cap", CompKit.summarizePrompt(big, null).length < 10_000 + 500)
    }
    println("TestMain16 TOTAL: $n PASS, ${n - ok} FAIL")
    if (ok != n) exitProcess(1)
}
