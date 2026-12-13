package bd.desertfox.lightchat

/** P0-1: the combo first-response watchdog seam. A first response (the
 *  interrupt fired from the onDelta2/onThinking2 wrappers) disarms it; silence
 *  with no stop fires it and marks the attempt timed out; a user stop or an
 *  already-answered window never times out. 6f: fully deterministic — every
 *  assertion reads the flags only after joining the watchdog thread, and the
 *  disarm window is widened so no runner-speed race can flip a result. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    // 1. no first response, no stop -> the watchdog fires and marks timed out.
    run {
        val fresp = java.util.concurrent.atomic.AtomicBoolean(false)
        val to = java.util.concurrent.atomic.AtomicBoolean(false)
        val flag = StopFlag()
        val t = ChatClient.armWatchdog(120, fresp, flag, to)
        // 6f: join with a generous timeout instead of a fixed sleep — the flag
        // is read only after the watchdog thread has actually finished, so a
        // loaded CI runner cannot flake this check. The 120 ms window itself
        // is unchanged.
        t.join(10_000)
        ck("watchdog fires on silence", to.get() && !t.isAlive)
    }
    // 2. an interrupt before the window elapses disarms it — this is exactly
    //    what onDelta2/onThinking2 do on the first delta/thinking piece.
    //    6f: the window is widened to 2 s (the interrupt still comes at 40 ms)
    //    so a loaded runner's scheduling delay can never push the interrupt
    //    past the window; the pin is the same, the margin is now ~50x.
    run {
        val fresp = java.util.concurrent.atomic.AtomicBoolean(false)
        val to = java.util.concurrent.atomic.AtomicBoolean(false)
        val flag = StopFlag()
        val t = ChatClient.armWatchdog(2000, fresp, flag, to)
        Thread.sleep(40)
        t.interrupt()
        t.join(10_000)
        ck("first response disarms watchdog", !to.get() && !t.isAlive)
    }
    // 3. first response already recorded when the window elapses.
    run {
        val fresp = java.util.concurrent.atomic.AtomicBoolean(true)
        val to = java.util.concurrent.atomic.AtomicBoolean(false)
        val flag = StopFlag()
        val t = ChatClient.armWatchdog(120, fresp, flag, to)
        t.join(10_000)
        ck("answered inside window: no timeout", !to.get() && !t.isAlive)
    }
    // 4. a stopped message never times out (the whole message is aborting
    //    anyway; the chain must not walk on for a stopped message).
    run {
        val fresp = java.util.concurrent.atomic.AtomicBoolean(false)
        val to = java.util.concurrent.atomic.AtomicBoolean(false)
        val flag = StopFlag()
        flag.stop.set(true)
        val t = ChatClient.armWatchdog(120, fresp, flag, to)
        t.join(10_000)
        ck("user stop: no watchdog timeout", !to.get() && !t.isAlive)
    }

    println("TestMain33 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
