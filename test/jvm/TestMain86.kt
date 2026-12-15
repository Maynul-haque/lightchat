package bd.desertfox.lightchat

import java.io.File
import kotlin.system.exitProcess

/** TestMain86 — Fo group-3 round (Dec 15): B60 the recreated-instance Stop
 *  wedge (a Stop press must never set the caller's local running flag),
 *  B69 provider-row liveness (p.enabled alone is not enough — the chain
 *  builder also filters through the Allowed set), B78 the doc-size skip
 *  rule (an over-size document is refused with a named reason, not
 *  silently; the search-doc supply itself is fork-only). */
fun main() {
    var pass = 0
    var fail = 0
    fun check(name: String, cond: Boolean, note: String = "") {
        if (cond) pass++ else { fail++; println("FAIL " + name + " " + note) }
    }

    // ---- B60: the Stop press raises only the shared stop flag ----
    run {
        ProvidersActivity.testAllRunningGlobal = true
        ProvidersActivity.testAllStop = false
        ProvidersActivity.onTestAllStopPressed()
        check("b60-a stop press raises the shared flag", ProvidersActivity.testAllStop)
        // the owning instance's completion clears its own field + the global
        ProvidersActivity.testAllRunningGlobal = false
        ProvidersActivity.testAllStop = false
        check("b60-b recreated instance can start a fresh run",
            ProvidersActivity.testAllCanStart(localRunning = false))
        check("b60-c a live local run still blocks a second",
            !ProvidersActivity.testAllCanStart(localRunning = true))
        ProvidersActivity.testAllRunningGlobal = true
        check("b60-d the global guard blocks a start",
            !ProvidersActivity.testAllCanStart(localRunning = false))
        ProvidersActivity.testAllRunningGlobal = false
    }

    // ---- B69: provider row liveness honors the Allowed set ----
    run {
        check("b69-a enabled + empty allowed = in chain",
            Router.providerInChain(true, listOf("a", "b"), emptySet()))
        check("b69-b enabled but allowed hides every model = out of chain",
            !Router.providerInChain(true, listOf("a", "b"), setOf("c")))
        check("b69-c allowed keeps one model = in chain",
            Router.providerInChain(true, listOf("a", "b"), setOf("b")))
        check("b69-d disabled = out of chain regardless",
            !Router.providerInChain(false, listOf("a"), emptySet()))
    }

    // ---- B78: the size rule is the real doc cap ----
    run {
        val tmp = File.createTempFile("b78big", ".pdf")
        try {
            tmp.writeText("0123456789ABCDEF")  // 16 bytes
            val saved = Attachments.MAX_DOC_BYTES
            Attachments.MAX_DOC_BYTES = 10L
            try {
                check("b78-j over-size doc refused with a reason",
                    Attachments.docSkipReason(tmp.absolutePath)?.startsWith("file over the") == true,
                    "got=" + Attachments.docSkipReason(tmp.absolutePath))
            } finally { Attachments.MAX_DOC_BYTES = saved }
            check("b78-k a normal-size doc parses fine",
                Attachments.docSkipReason(tmp.absolutePath) == null)
            val gone = File(tmp.absolutePath + ".gone")
            check("b78-l a missing file says so",
                Attachments.docSkipReason(gone.absolutePath) == "file missing")
        } finally { tmp.delete() }
    }

    println("TestMain86: $pass passed, $fail failed")
    exitProcess(if (fail == 0) 0 else 1)
}
