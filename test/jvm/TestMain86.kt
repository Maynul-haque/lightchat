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

    // ---- B69 round-3: the REAL provider-row build — the exact rows the
    // models screen shows (helper-only coverage was the flagged gap) ----
    run {
        val pOn = Provider("p1", "Prov", "https://api.test/v1", "sk-1",
            mutableListOf("m-a", "m-b"))
        pOn.allowed.add("m-b")
        val pOff = Provider("p2", "Off", "https://api.test/v2", "sk-2",
            mutableListOf("m-x"))
        pOff.enabled = false
        val rows = ModelsActivity.providerRows(listOf(Pair(pOn, "prov"), Pair(pOff, "off")), "")
        val ra = rows.first { it.model == "m-a" }
        val rb = rows.first { it.model == "m-b" }
        val rx = rows.first { it.model == "m-x" }
        check("b69-row-a disallowed model on an enabled provider = not live", !ra.live)
        check("b69-row-b allowed model on an enabled provider = live", rb.live)
        check("b69-row-c disabled provider's model = not live", !rx.live)
        check("b69-row-d row identity kept (provider id, name, keyless)",
            ra.providerId == "p1" && ra.providerName == "Prov" && !ra.keyless)
        val filtered = ModelsActivity.providerRows(listOf(Pair(pOn, "prov")), "m-a")
        check("b69-row-e search filter still applies",
            filtered.size == 1 && filtered[0].model == "m-a")
        val pKeyless = Provider("p3", "Local", "http://127.0.0.1:9", "", mutableListOf("m-l"))
        val rows2 = ModelsActivity.providerRows(listOf(Pair(pKeyless, "local")), "")
        check("b69-row-f keyless row kept and live", rows2.size == 1 && rows2[0].keyless && rows2[0].live)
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
