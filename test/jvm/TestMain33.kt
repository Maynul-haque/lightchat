package bd.desertfox.lightchat

/** P0-1: the combo first-response watchdog seam. A first response (the
 *  interrupt fired from the onDelta2/onThinking2 wrappers) disarms it; silence
 *  with no stop fires it and marks the attempt timed out; a user stop or an
 *  already-answered window never times out. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    // 1. no first response, no stop -> the watchdog fires and marks timed out.
    run {
        val fresp = java.util.concurrent.atomic.AtomicBoolean(false)
        val to = java.util.concurrent.atomic.AtomicBoolean(false)
        val flag = StopFlag()
        val t = ChatClient.armWatchdog(120, fresp, flag, to)
        Thread.sleep(340)
        ck("watchdog fires on silence", to.get())
        t.join()
    }
    // 2. an interrupt before the window elapses disarms it — this is exactly
    //    what onDelta2/onThinking2 do on the first delta/thinking piece.
    run {
        val fresp = java.util.concurrent.atomic.AtomicBoolean(false)
        val to = java.util.concurrent.atomic.AtomicBoolean(false)
        val flag = StopFlag()
        val t = ChatClient.armWatchdog(220, fresp, flag, to)
        Thread.sleep(40)
        t.interrupt()
        Thread.sleep(340)
        ck("first response disarms watchdog", !to.get())
        t.join()
    }
    // 3. first response already recorded when the window elapses.
    run {
        val fresp = java.util.concurrent.atomic.AtomicBoolean(true)
        val to = java.util.concurrent.atomic.AtomicBoolean(false)
        val flag = StopFlag()
        val t = ChatClient.armWatchdog(120, fresp, flag, to)
        Thread.sleep(340)
        ck("answered inside window: no timeout", !to.get())
        t.join()
    }
    // 4. a stopped message never times out (the whole message is aborting
    //    anyway; the chain must not walk on for a stopped message).
    run {
        val fresp = java.util.concurrent.atomic.AtomicBoolean(false)
        val to = java.util.concurrent.atomic.AtomicBoolean(false)
        val flag = StopFlag()
        flag.stop.set(true)
        val t = ChatClient.armWatchdog(120, fresp, flag, to)
        Thread.sleep(340)
        ck("user stop: no watchdog timeout", !to.get())
        t.join()
    }

    println("TestMain33 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
