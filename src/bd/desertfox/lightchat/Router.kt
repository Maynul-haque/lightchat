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

    internal val modelCool = ConcurrentHashMap<String, Long>()    // "pid|model" -> until ms
    private val providerCool = ConcurrentHashMap<String, Long>() // "pid" -> until ms (bad key / bot wall)
    // v1.2.0: multi-key rotation — every provider may hold several keys on the
    // same base URL; quota stacks across them. keyCursor is the next key slot
    // to try; keyCool parks one key without touching the others.
    private val keyCursor = ConcurrentHashMap<String, Int>()
    private val keyCool = ConcurrentHashMap<String, Long>()

    /** v1.2.0: model-id sentinel for "Auto — the routing strategy picks". */
    const val AUTO = "__auto__"

    /** v1.4.2: model-id sentinel for "Favourite combo" — the chat's model
     *  field holds this exactly like Auto, and it must never be displayed
     *  raw or sent to a provider (Router.displayModel maps it for UI/export). */
    const val COMBO = "__combo__"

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
            // v1.2.0: per-key counters reset with the day too.
            for (i in p.keyDay.indices) p.keyDay[i] = today
            for (i in p.keyUsed.indices) p.keyUsed[i] = 0
        }
    }

    /** v1.2.0: per-key quota — key i still has room under the daily limit. */
    fun keyQuotaLeft(p: Provider, idx: Int): Boolean {
        if (p.dailyLimit <= 0) return true
        return (p.keyUsed.getOrNull(idx) ?: 0) < p.dailyLimit
    }

    /** True when at least one key still has quota — per-key limits stack. */
    private fun anyQuota(p: Provider): Boolean {
        if (p.dailyLimit <= 0) return true
        for (i in p.keys.indices) if (keyQuotaLeft(p, i)) return true
        return false
    }

    /** The auto chain: the conversation's pair first, then the primary's other
     *  models, then every other enabled keyed provider by strategy. Capped. */
    fun candidates(primary: Provider, model: String, auto: Boolean): List<Candidate> {
        sweep()
        resetDay()
        val out = ArrayList<Candidate>()
        out.add(Candidate(primary, model))
        if (!auto) return out
        if (anyQuota(primary)) {
            for (m in primary.models) {
                if (m == model) continue
                // v1.4.0 routing (finding: the primary loop ignored Allowed):
                // the failover walk over the primary's own models now honours
                // the Allowed set like every other provider's loop does.
                if (primary.allowed.isNotEmpty() && m !in primary.allowed) continue
                if (isDead(Candidate(primary, m))) continue
                if (out.size >= 12) return out
                out.add(Candidate(primary, m))
            }
        }
        val pool = Store.providers.filter {
            it.enabled && it.id != primary.id && it.validKeys().isNotEmpty() &&
                it.models.isNotEmpty() && anyQuota(it)
        }
        val ordered = when (Store.settings.routingStrategy) {
            "thompson" -> pool.map { p ->
                val st = Store.stat(p.id).decayed()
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
                    val st = Store.stat(p.id).decayed()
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
                if (isDead(Candidate(p, m))) continue
                if (out.size >= 12) return out
                out.add(Candidate(p, m))
            }
        }
        return out
    }

    /** v1.4.2: the favourite-combo chain — the user's hand-picked entries in
     *  combo order. No strategy reordering (Priority/Thompson/etc. do not
     *  apply; the user hand-ordered this list). An entry is skipped when its
     *  provider was deleted, is disabled, has no valid keys, has no quota,
     *  or the model is dead; cooled entries stay (streamAuto skips cooled
     *  candidates silently, same as the Auto chain). Allowed does NOT apply
     *  inside the combo — the user hand-picked these from all models. */
    fun comboCandidates(): List<Candidate> {
        sweep()
        resetDay()
        val out = ArrayList<Candidate>()
        for (e in Store.settings.favouriteCombo) {
            val p = Store.providers.firstOrNull { it.id == e.p } ?: continue
            if (!p.enabled) continue
            if (p.validKeys().isEmpty()) continue
            if (!anyQuota(p)) continue
            if (isDead(Candidate(p, e.m))) continue
            out.add(Candidate(p, e.m))
        }
        return out
    }

    /** v1.4.2: add one entry to the combo — no duplicate (provider, model)
     *  pair, hard cap of 12 (the same cap candidates() walks). Returns false
     *  when the entry is a duplicate or the list is full; the caller toasts.
     *  Pure, so the editor and the JVM tests share one rule. */
    fun comboAdd(list: MutableList<ComboEntry>, p: String, m: String, cap: Int = 12): Boolean {
        if (p.isBlank() || m.isBlank()) return false
        if (list.any { it.p == p && it.m == m }) return false
        if (list.size >= cap) return false
        list.add(ComboEntry(p, m))
        return true
    }

    /** v1.4.2: one Test-all result in the combo selector. rateLimited marks
     *  the 429-still-works probe answer; ms is the measured probe time. */
    class ComboResult(val ok: Boolean, val rateLimited: Boolean, val ms: Long)

    /** v1.4.2: the combo selector's display ranking, pure so the JVM tests
     *  pin it. Entries are (key, result-or-null, original index). Order:
     *  (1) Ready models, fastest probe time first; (2) 429-Ready — a fast
     *  rate limit must never outrank a model that actually answered;
     *  (3) untested models in their original order; (4) Failed models. */
    fun comboRank(entries: List<Triple<String, ComboResult?, Int>>): List<String> {
        fun bucket(r: ComboResult?): Int = when {
            r == null -> 2
            r.ok && !r.rateLimited -> 0
            r.ok -> 1
            else -> 3
        }
        return entries.sortedWith(compareBy(
            { bucket(it.second) },
            { r -> if (bucket(r.second) == 0) r.second!!.ms else 0L },
            { it.third }
        )).map { it.first }
    }

    /** v1.4.2: a short cooldown for the combo's slow first-response timeout —
     *  the model answered slowly, it is not busy or broken, so it gets a
     *  brief park instead of the 90 s busy cooldown. */
    fun coolSlow(c: Candidate, ms: Long) {
        modelCool[c.p.id + "|" + c.model] = System.currentTimeMillis() + ms
    }

    /** v1.4.2: the display name for a conversation's model field — sentinels
     *  never reach the UI or an export raw. */
    fun displayModel(id: String): String = when (id) {
        COMBO -> "Favourite combo"
        AUTO -> "Auto"
        else -> id
    }

    /** v1.4.0 routing (findings: primary always candidate 0 / strategy never
     *  picks first): in Auto mode the strategy used to only order the fallback
     *  chain — the opener was always the conversation's provider and its first
     *  allowed model, so thompson / fastest / reliable / balanced never
     *  actually picked the first attempt. Auto now asks the strategy for the
     *  opener too. "priority" keeps the conversation's provider first, so the
     *  default behaviour is unchanged. Returns (provider, model), or null
     *  when nothing is routable. */
    fun pickAuto(primary: Provider): Pair<Provider, String>? {
        sweep()
        resetDay()
        val others = Store.providers.filter {
            it.enabled && it.id != primary.id && it.validKeys().isNotEmpty() &&
                it.models.isNotEmpty() && anyQuota(it)
        }
        val pool = listOf(primary) + others
        val ordered = when (Store.settings.routingStrategy) {
            "thompson" -> pool.map { p ->
                val st = Store.stat(p.id).decayed()
                p to betaDraw(st.successes, st.attempts - st.successes)
            }.sortedByDescending { it.second }.map { it.first }
            "balanced", "fastest", "reliable", "smartest" -> {
                val (wr, ws, wm) = when (Store.settings.routingStrategy) {
                    "fastest" -> Triple(0.35, 0.55, 0.10)
                    "reliable" -> Triple(0.70, 0.15, 0.15)
                    "smartest" -> Triple(0.35, 0.10, 0.55)
                    else -> Triple(0.50, 0.25, 0.25)
                }
                pool.map { p ->
                    val st = Store.stat(p.id).decayed()
                    val rel = if (st.attempts > 0) st.successes.toDouble() / st.attempts else 0.5
                    val spd = if (st.latMs > 0) 1.0 / (1.0 + st.latMs / 4000.0) else 0.5
                    val smart = 1.0 / (1.0 + p.priority)
                    p to wr * rel + ws * spd + wm * smart
                }.sortedByDescending { it.second }.map { it.first }
            }
            else -> listOf(primary) + others.sortedBy { it.priority }
        }
        for (p in ordered) {
            val m = p.models.firstOrNull {
                it.isNotBlank() && (p.allowed.isEmpty() || p.allowed.contains(it)) &&
                    !isDead(Candidate(p, it))
            }
            if (m != null) return p to m
        }
        return null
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

    /** P2-6: a single shared Random instead of Math.random(), so the draw is
     *  testable (tests can inject a seeded rng). Random's seed update is
     *  atomic, so concurrent draws are safe. */
    @Volatile var rng: java.util.Random = java.util.Random()

    private fun gammaErlang(k: Int): Double {
        var sum = 0.0
        for (i in 0 until k) sum += -Math.log(rng.nextDouble().coerceIn(1e-12, 1.0))
        return sum
    }

    /** v1.2.0: the key index for this attempt — the cursor walks the key
     *  list, skipping cooled and quota-exhausted keys. When every key is
     *  parked it returns the cursor slot anyway; the attempt fails and the
     *  candidate moves on. */
    fun pickKey(p: Provider): Int {
        val n = p.keys.size
        if (n == 0) return 0
        val start = (keyCursor[p.id] ?: 0).coerceIn(0, n - 1)
        val now = System.currentTimeMillis()
        for (off in 0 until n) {
            val i = (start + off) % n
            if ((keyCool[p.id + "|" + i] ?: 0L) > now) continue
            if (!keyQuotaLeft(p, i)) continue
            keyCursor[p.id] = i
            return i
        }
        return start
    }

    /** v1.2.0: true when some key of p is neither cooled nor out of quota —
     *  decides whether a failed attempt rotates to the next key or the next
     *  provider. */
    fun keyAvailable(p: Provider): Boolean {
        val now = System.currentTimeMillis()
        for (i in p.keys.indices) {
            if ((keyCool[p.id + "|" + i] ?: 0L) > now) continue
            if (!keyQuotaLeft(p, i)) continue
            return true
        }
        return false
    }

    /** v1.2.0: count one successful request against the key that served it. */
    fun noteUse(c: Candidate, keyIdx: Int) {
        val today = todayUTC()
        c.p.syncKeyUsage()
        c.p.dailyUsed++
        if (keyIdx in 0 until c.p.keys.size) {
            if (c.p.keyDay[keyIdx] != today) {
                c.p.keyDay[keyIdx] = today
                c.p.keyUsed[keyIdx] = 0
            }
            c.p.keyUsed[keyIdx]++
        }
    }

    /** P1-3: expired cooldown entries used to sit in the maps forever. Drop
     *  them before every routing decision so the state stays small. */
    fun sweep(nowMs: Long = System.currentTimeMillis()) {
        for (e in modelCool.entries) if (e.value <= nowMs) modelCool.remove(e.key)
        for (e in providerCool.entries) if (e.value <= nowMs) providerCool.remove(e.key)
        for (e in keyCool.entries) if (e.value <= nowMs) keyCool.remove(e.key)
    }

    fun isCool(c: Candidate): Boolean {
        val now = System.currentTimeMillis()
        if ((providerCool[c.p.id] ?: 0L) > now) return true
        return (modelCool[c.p.id + "|" + c.model] ?: 0L) > now
    }

    /** v1.3.7 item 39: permanent dead-model registry, keyed by provider NAME
     *  (the name the user sees and edits). A model the provider answers
     *  "does not exist" for is not busy — a cooldown would just re-try it
     *  every 90 s and burn ~13 s per message walking the dead chain. Dead
     *  models are skipped by the router until the user refreshes that
     *  provider's model list in the Providers screen. */
    fun isDead(c: Candidate): Boolean =
        Store.settings.deadModels[c.p.name]?.contains(c.model) == true

    fun markDead(c: Candidate) {
        val set = Store.settings.deadModels.getOrPut(c.p.name) { LinkedHashSet() }
        if (set.add(c.model)) {
            Store.log("failover: disabled " + c.p.name + " / " + c.model +
                " (the provider says this model does not exist — removed until the model list is refreshed)")
            Store.save()
        }
    }

    /** A successful model-list fetch wipes the dead list for that provider. */
    fun clearDead(providerName: String) {
        if (Store.settings.deadModels.remove(providerName) != null) Store.save()
    }

    /** Read the failure text and park the failed candidate for a while.
     *  Auth problems cool the whole provider; quota/credit problems cool the
     *  model for longer than a plain busy spike. */
    /** v1.2.0: park the failed attempt. With several keys an auth or quota
     *  failure parks only the offending key (keyIdx >= 0) and the cursor
     *  advances; the provider itself parks only when every key is bad. */
    fun cool(c: Candidate, err: String, keyIdx: Int = -1) {
        val now = System.currentTimeMillis()
        val m = err.lowercase()
        val code = err.substringBefore(" —").trim()
        // v1.3.7 item 39: a permanent "model does not exist" answer parks the
        // model for good instead of a 90 s cooldown.
        if (m.contains("does not exist") || m.contains("answers only") ||
            m.contains("no such model") || m.contains("unknown model")) {
            markDead(c)
            return
        }
        val multi = keyIdx >= 0 && c.p.keys.size > 1
        when {
            code == "401" || code == "403" || m.contains("cloudflare") -> {
                if (multi) {
                    keyCool[c.p.id + "|" + keyIdx] = now + AUTH_COOL_MS
                    keyCursor[c.p.id] = (keyIdx + 1) % c.p.keys.size
                    if (!keyAvailable(c.p)) providerCool[c.p.id] = now + AUTH_COOL_MS
                } else providerCool[c.p.id] = now + AUTH_COOL_MS
            }
            code == "402" || m.contains("daily") || m.contains("month") || m.contains("exhaust") -> {
                if (multi) {
                    keyCool[c.p.id + "|" + keyIdx] = now + DAY_COOL_MS
                    keyCursor[c.p.id] = (keyIdx + 1) % c.p.keys.size
                } else modelCool[c.p.id + "|" + c.model] = now + DAY_COOL_MS
            }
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
        keyCool.clear()
        keyCursor.clear()
    }
}
