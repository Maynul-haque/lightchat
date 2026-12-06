package bd.desertfox.lightchat

import java.util.concurrent.ConcurrentHashMap

/** v0.9.0: free-tier auto-routing engine, modelled on the decoded FreeLLMAPI
 *  router: an ordered chain of candidates, cooldowns for busy/limited/auth
 *  entries, an optional daily request quota per provider, and two ordering
 *  strategies — fixed priority, or Thompson sampling over each provider's
 *  success record so good providers float up and untried ones get explored.
 *  Cooldown state lives in memory for the current process; the maps are
 *  concurrent because two chats (and the LAN server) can route at once. */
object Router {
    class Candidate(val p: Provider, val model: String)

    private val modelCool = ConcurrentHashMap<String, Long>()    // "pid|model" -> until ms
    private val providerCool = ConcurrentHashMap<String, Long>() // "pid" -> until ms (bad key / bot wall)

    private const val LIMIT_COOL_MS = 90_000L          // 429 / busy / overload
    private const val DAY_COOL_MS = 15 * 60_000L       // daily quota or credits exhausted
    private const val AUTH_COOL_MS = 24 * 60 * 60_000L // 401/403 — key is not valid

    /** UTC day key; daily quotas reset when this changes. */
    fun todayUTC(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }.format(java.util.Date())

    fun resetDay() {
        val today = todayUTC()
        for (p in Store.providers) if (p.dailyDay != today) {
            p.dailyDay = today
            p.dailyUsed = 0
        }
    }

    private fun quotaLeft(p: Provider) = !(p.dailyLimit > 0 && p.dailyUsed >= p.dailyLimit)

    /** The auto chain: the conversation's pair first, then the primary's other
     *  models, then every other enabled keyed provider by strategy. Capped. */
    fun candidates(primary: Provider, model: String, auto: Boolean): List<Candidate> {
        resetDay()
        val out = ArrayList<Candidate>()
        out.add(Candidate(primary, model))
        if (!auto) return out
        if (quotaLeft(primary)) {
            for (m in primary.models) {
                if (m == model) continue
                if (out.size >= 12) return out
                out.add(Candidate(primary, m))
            }
        }
        val pool = Store.providers.filter {
            it.enabled && it.id != primary.id && it.apiKey.isNotBlank() &&
                it.models.isNotEmpty() && quotaLeft(it)
        }
        val ordered = when (Store.settings.routingStrategy) {
            "thompson" -> pool.map { p ->
                val st = Store.stat(p.id)
                p to betaDraw(st.successes, st.attempts - st.successes)
            }.sortedByDescending { it.second }.map { it.first }
            "balanced", "fastest", "reliable", "smartest" -> {
                // FreeLLMAPI score axes: reliability (success rate), speed
                // (rolling latency), intelligence (your priority order).
                val (wr, ws, wm) = when (Store.settings.routingStrategy) {
                    "fastest" -> Triple(0.35, 0.55, 0.10)
                    "reliable" -> Triple(0.70, 0.15, 0.15)
                    "smartest" -> Triple(0.35, 0.10, 0.55)
                    else -> Triple(0.50, 0.25, 0.25)
                }
                pool.map { p ->
                    val st = Store.stat(p.id)
                    val rel = if (st.attempts > 0) st.successes.toDouble() / st.attempts else 0.5
                    val spd = if (st.latMs > 0) 1.0 / (1.0 + st.latMs / 4000.0) else 0.5
                    val smart = 1.0 / (1.0 + p.priority)
                    p to wr * rel + ws * spd + wm * smart
                }.sortedByDescending { it.second }.map { it.first }
            }
            else -> pool.sortedBy { it.priority }
        }
        for (p in ordered) {
            for (m in p.models) {
                if (p.allowed.isNotEmpty() && m !in p.allowed) continue
                if (out.size >= 12) return out
                out.add(Candidate(p, m))
            }
        }
        return out
    }

    /** One draw from Beta(s+1, f+1): exact for the integer shapes used here
     *  (Erlang sum of exponentials for each Gamma side). A provider with no
     *  history draws from a flat prior, so it still gets explored. */
    fun betaDraw(successes: Int, failures: Int): Double {
        val a = (successes + 1).coerceAtLeast(1).coerceAtMost(40)
        val b = (failures + 1).coerceAtLeast(1).coerceAtMost(40)
        val x = gammaErlang(a)
        val y = gammaErlang(b)
        return x / (x + y)
    }

    private fun gammaErlang(k: Int): Double {
        var sum = 0.0
        for (i in 0 until k) sum += -Math.log(Math.random().coerceIn(1e-12, 1.0))
        return sum
    }

    fun isCool(c: Candidate): Boolean {
        val now = System.currentTimeMillis()
        if ((providerCool[c.p.id] ?: 0L) > now) return true
        return (modelCool[c.p.id + "|" + c.model] ?: 0L) > now
    }

    /** Read the failure text and park the failed candidate for a while.
     *  Auth problems cool the whole provider; quota/credit problems cool the
     *  model for longer than a plain busy spike. */
    fun cool(c: Candidate, err: String) {
        val now = System.currentTimeMillis()
        val m = err.lowercase()
        val code = err.substringBefore(" —").trim()
        when {
            code == "401" || code == "403" || m.contains("cloudflare") ->
                providerCool[c.p.id] = now + AUTH_COOL_MS
            code == "402" || m.contains("daily") || m.contains("month") || m.contains("exhaust") ->
                modelCool[c.p.id + "|" + c.model] = now + DAY_COOL_MS
            else -> modelCool[c.p.id + "|" + c.model] = now + LIMIT_COOL_MS
        }
    }

    /** Name of a provider currently parked for an auth problem, if any —
     *  used to give the retry a clear "fix the key" message. */
    fun authCoolProvider(): String? {
        val now = System.currentTimeMillis()
        for ((id, until) in providerCool) if (until > now) {
            Store.provider(id)?.let { return it.name }
        }
        return null
    }

    /** True when a failure is worth trying the next candidate for. */
    fun retryable(msg: String): Boolean {
        val m = msg.lowercase()
        val code = m.substringBefore(" —").trim()
        if (code == "429" || code == "402" || code == "404" || code.startsWith("5")) return true
        if (code == "401" || code == "403") return true  // skip this provider, try the next
        val kws = listOf("quota", "limit", "exhaust", "credit", "busy", "overload",
            "temporarily", "no response in", "rate", "capacity", "concurrency",
            "cloudflare", "insufficient", "failed to connect", "unreachable",
            "resolve", "timed out", "timeout", "name or service not known",
            "unknown host", "unable to resolve", "connection refused", "network error")
        return kws.any { it in m }
    }

    /** Test hook and future UI action: clear every cooldown. */
    fun reset() {
        modelCool.clear()
        providerCool.clear()
    }
}
