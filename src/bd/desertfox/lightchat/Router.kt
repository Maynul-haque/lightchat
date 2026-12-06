package bd.desertfox.lightchat

import java.util.concurrent.ConcurrentHashMap

/** v0.8.0 (v0.8.3): free-tier failover router, modelled on the decoded
 *  FreeLLMAPI auto-routing: try the chain from the top, cool a busy/limited
 *  entry down for a while and move on to the next candidate. Cooldown state
 *  lives in memory for the current process; the maps are concurrent because
 *  two chats can stream at once. */
object Router {
    class Candidate(val p: Provider, val model: String)

    private val modelCool = ConcurrentHashMap<String, Long>()    // "pid|model" -> until ms
    private val providerCool = ConcurrentHashMap<String, Long>() // "pid" -> until ms (bad key / bot wall)

    private const val LIMIT_COOL_MS = 90_000L          // 429 / busy / overload
    private const val DAY_COOL_MS = 15 * 60_000L       // daily quota or credits exhausted
    private const val AUTH_COOL_MS = 24 * 60 * 60_000L // 401/403 — key is not valid

    /** Primary pair first, then every enabled provider that holds a key and
     *  a fetched model list (whitelisted models only when allowed is set). */
    fun candidates(primary: Provider, model: String, auto: Boolean): List<Candidate> {
        val out = ArrayList<Candidate>()
        out.add(Candidate(primary, model))
        if (!auto) return out
        for (p in Store.providers) {
            if (!p.enabled) continue
            if (p.apiKey.isBlank()) continue
            if (p.models.isEmpty()) continue
            for (m in p.models) {
                if (p.allowed.isNotEmpty() && m !in p.allowed) continue
                if (p.id == primary.id && m == model) continue
                if (out.size >= 12) return out
                out.add(Candidate(p, m))
            }
        }
        return out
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
