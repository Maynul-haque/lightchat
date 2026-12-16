package bd.desertfox.lightchat

/** Bug-fix round Dec 16 2026 (runtime report): regression tests for the
 *  Router quota-day desync fixes, blank-key handling, the keyless-provider
 *  attempt path and the specific final-error message. Pure JVM. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }
    val today = Router.todayUTC()

    // ---- B1: resetDay fixes per-key desync even when dailyDay is current ----
    run {
        Store.providers.clear()
        val p = Provider("b1", "P1", "https://x/v1", "k1").apply {
            models.clear(); models.add("m1"); dailyLimit = 10
            keys.clear(); keys.add("k1"); syncKeyUsage()
            dailyDay = today; dailyUsed = 0
            keyDay[0] = "2026-12-14"; keyUsed[0] = 9   // stale day, exhausted-looking
        }
        Store.providers.add(p)
        Router.resetDay()
        ck("b1 stale keyDay reset while dailyDay current", p.keyDay[0] == today && p.keyUsed[0] == 0)
        ck("b1 dailyUsed untouched when day current", p.dailyUsed == 0 && p.dailyDay == today)
        ck("b1 key quota usable again", Router.keyQuotaLeft(p, 0))
        p.keyUsed[0] = 2_000_000; Router.resetDay()
        ck("b1 oversized counter normalised", p.keyUsed[0] == 0)
        p.keyUsed[0] = -5; Router.resetDay()
        ck("b1 negative counter normalised", p.keyUsed[0] == 0)
        p.dailyUsed = -3; Router.resetDay()
        ck("b1 negative dailyUsed normalised", p.dailyUsed == 0)
        // day roll still resets everything together
        p.dailyDay = "2026-12-14"; p.dailyUsed = 5; p.keyDay[0] = "2026-12-14"; p.keyUsed[0] = 5
        Router.resetDay()
        ck("b1 day roll resets provider", p.dailyUsed == 0 && p.keyUsed[0] == 0 && p.dailyDay == today)
    }

    // ---- B2: blank keys never count as capacity or get picked ----
    run {
        Store.providers.clear()
        val bp = Provider("b2a", "BlankOnly", "https://x/v1", "").apply {
            models.clear(); models.add("m1"); models.add("m2"); keys.clear(); keys.add(""); keys.add("  "); syncKeyUsage()
        }
        Store.providers.add(bp)
        ck("b2 blank-only pickKey -1", Router.pickKey(bp) == -1)
        ck("b2 blank-only keyAvailable false", !Router.keyAvailable(bp))
        val mp = Provider("b2b", "Mixed", "https://x/v1", "").apply {
            models.clear(); models.add("m1"); keys.clear(); keys.add(""); keys.add("k2"); syncKeyUsage()
        }
        Store.providers.add(mp)
        ck("b2 pickKey skips blank slot", Router.pickKey(mp) == 1)
        ck("b2 keyless pickKey still 0 (local provider)", Router.pickKey(Provider("b2c", "K", "https://x/v1", "").apply { keys.clear() }) == 0)
        // anyQuota via candidates: a blank-only provider (limit > 0) keeps no extra models
        Store.providers.clear()
        Store.providers.add(Provider("b2d", "BlankQ", "https://x/v1", "").apply {
            models.clear(); models.add("m1"); models.add("m2"); keys.clear(); keys.add(""); keys.add(""); dailyLimit = 10; syncKeyUsage()
        })
        val cands = Router.candidates(Store.providers[0], "m1", true)
        ck("b2 blank-only provider: no extra models in chain", cands.all { it.model == "m1" })
        // real key exhausted + blank slot: still out of quota
        Store.providers.clear()
        Store.providers.add(Provider("b2e", "Q", "https://x/v1", "").apply {
            models.clear(); models.add("m1"); models.add("m2"); keys.clear(); keys.add("k1"); keys.add(""); dailyLimit = 2; syncKeyUsage()
            keyDay[0] = today; keyUsed[0] = 2
        })
        val cands2 = Router.candidates(Store.providers[0], "m1", true)
        ck("b2 exhausted real key + blank slot: out of quota", cands2.all { it.model == "m1" })
    }

    // ---- B3: keyQuotaLeft robustness ----
    run {
        val p = Provider("b3", "P", "https://x/v1", "k").apply {
            dailyLimit = 3; keys.clear(); keys.add("k"); syncKeyUsage()
        }
        ck("b3 unmanaged limit available", Router.keyQuotaLeft(Provider("b3b", "P", "https://x/v1", "k").apply { keys.clear(); keys.add("k") }, 0))
        ck("b3 out-of-range idx available", Router.keyQuotaLeft(p, 99))
        p.keyDay[0] = Router.todayUTC(); p.keyUsed[0] = 3
        ck("b3 exhausted today blocked", !Router.keyQuotaLeft(p, 0))
        p.keyDay[0] = "2026-12-14"
        ck("b3 stale day available", Router.keyQuotaLeft(p, 0))
    }

    // ---- B5: desynced provider stays in the auto chain after resetDay ----
    run {
        Store.providers.clear()
        val dp = Provider("b5a", "DP", "https://x/v1", "dk").apply {
            models.clear(); models.add("dm"); enabled = true; dailyLimit = 5
            keys.clear(); keys.add("dk"); syncKeyUsage()
            keyDay[0] = "2026-12-14"; keyUsed[0] = 5
        }
        Store.providers.add(dp)
        val prim = Provider("b5b", "Prim", "https://y/v1", "pk").apply { models.clear(); models.add("pm1") }
        Router.resetDay()
        val out = Router.candidates(prim, "pm1", true)
        ck("b5 desynced provider back in the chain", out.any { it.p.id == "b5a" && it.model == "dm" })
    }

    // ---- B6: combo chain still includes a desynced provider ----
    run {
        Store.providers.clear()
        val cp = Provider("b6a", "CP", "https://x/v1", "ck").apply {
            models.clear(); models.add("cm"); enabled = true; dailyLimit = 5
            keys.clear(); keys.add("ck"); syncKeyUsage()
            keyDay[0] = "2026-12-14"; keyUsed[0] = 5
        }
        Store.providers.add(cp)
        Store.settings.combos.clear()
        Store.settings.combos.add(Combo("c1", "Fav").apply { entries.add(ComboEntry("b6a", "cm")) })
        Store.settings.activeComboId = "c1"
        Router.resetDay()
        val out = Router.comboCandidates()
        ck("b6 combo keeps desynced entry", out.size == 1 && out[0].p.id == "b6a")
    }

    // ---- B7: specific final error ----
    run {
        val e1 = Router.finalRunError(true, 3, 2, 0, 1, null, "")
        ck("b7 combo message lists reasons", e1.startsWith("Favourite combo") &&
            e1.contains("2 cooling down") && e1.contains("1 without a usable key") &&
            e1.contains("edit the combo"))
        val e2 = Router.finalRunError(false, 1, 1, 0, 0, null, "")
        ck("b7 single selected model message", e2.startsWith("The selected model") && e2.contains("cooling down"))
        val e3 = Router.finalRunError(false, 5, 1, 1, 1, "429 — rate limited", "Nara / gpt-x")
        ck("b7 auto message names last error", e3.startsWith("Auto") && e3.contains("5 tried") &&
            e3.contains("Last error — Nara / gpt-x: 429 — rate limited"))
        val e4 = Router.finalRunError(true, 2, 0, 0, 0, "timeout", "X / y")
        ck("b7 no-reason combo still specific", e4.startsWith("Favourite combo") && e4.contains("Last error"))
        val e5 = Router.finalRunError(false, 0, 0, 0, 0, null, "")
        ck("b7 empty chain handled", e5.isNotEmpty())
    }

    println("TestMain36 PASS (RESULT pass=$pass fail=$fail)")
    if (fail > 0) kotlin.system.exitProcess(1)
}
