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
        for (p in Store.providers) {
            p.syncKeyUsage()
            val rolled = p.dailyDay != today
            // Bug-fix round Dec 16 (runtime report): the provider counter and
            // the per-key counters could DESYNC — a migrated config, a missed
            // day roll or an oversized counter left keyUsed[] pinned to a
            // stale day, and keyQuotaLeft() then blocked every key for the
            // rest of the day ("no quota" for a provider that had done
            // nothing). Each counter now rolls on its OWN day, and negative
            // or oversized counters normalise back to sane values.
            if (rolled) {
                p.dailyDay = today
                p.dailyUsed = 0
            } else if (p.dailyUsed < 0 || p.dailyUsed > 1_000_000) {
                p.dailyUsed = 0
            }
            for (i in p.keyDay.indices) {
                if (p.keyDay[i] != today) {
                    p.keyDay[i] = today
                    if (i < p.keyUsed.size) p.keyUsed[i] = 0
                }
            }
            for (i in p.keyUsed.indices) {
                if (p.keyUsed[i] < 0 || p.keyUsed[i] > 1_000_000) p.keyUsed[i] = 0
            }
        }
    }

    /** v1.2.0: per-key quota — key i still has room under the daily limit. */
    fun keyQuotaLeft(p: Provider, idx: Int): Boolean {
        if (p.dailyLimit <= 0) return true
        // Bug-fix round Dec 16: a key whose counter is missing (index past
        // the array) or pinned to a stale day reads as USED 0, never as
        // exhausted — a stale day must never block a key until its counter
        // rolls over.
        if (idx < 0 || idx >= p.keyUsed.size) return true
        if (idx >= p.keyDay.size || p.keyDay[idx] != todayUTC()) return true
        return p.keyUsed[idx] < p.dailyLimit
    }

    /** True when at least one key still has quota — per-key limits stack.
     *  Bug-fix round Dec 16: blank key slots never count as capacity (their
     *  used count is 0, but they cannot serve a request), so a provider
     *  whose real keys are exhausted no longer reads as available. */
    private fun anyQuota(p: Provider): Boolean {
        if (p.dailyLimit <= 0) return true
        for (i in p.keys.indices) {
            if (p.keys[i].isBlank()) continue
            if (keyQuotaLeft(p, i)) return true
        }
        return false
    }

    /** The auto chain: the conversation's pair first, then every other
     *  visible model ordered by the ONE auto strategy — Test-all results
     *  (v1.4.3 wishlist 64): Ready fastest first, 429-Ready next, untested
     *  in catalog order, Failed last. Capped, like the old chain. */
    fun candidates(primary: Provider, model: String, auto: Boolean): List<Candidate> {
        sweep()
        resetDay()
        val out = ArrayList<Candidate>()
        out.add(Candidate(primary, model))
        if (!auto) return out
        val rest = ArrayList<Candidate>()
        if (anyQuota(primary)) {
            for (m in primary.models) {
                if (m == model) continue
                // v1.4.0 routing (finding: the primary loop ignored Allowed):
                // the failover walk over the primary's own models honours
                // the Allowed set like every other provider's loop does.
                if (primary.allowed.isNotEmpty() && m !in primary.allowed) continue
                if (isDead(Candidate(primary, m))) continue
                rest.add(Candidate(primary, m))
            }
        }
        val pool = Store.providers.filter {
            it.enabled && it.id != primary.id && it.validKeys().isNotEmpty() &&
                it.models.isNotEmpty() && anyQuota(it)
        }
        for (p in pool) {
            for (m in p.models) {
                if (p.allowed.isNotEmpty() && m !in p.allowed) continue
                if (isDead(Candidate(p, m))) continue
                rest.add(Candidate(p, m))
            }
        }
        // v1.4.3: the single strategy — Test-all results decide the order.
        val res = Store.settings.comboResults
        val triples = rest.mapIndexed { i, c ->
            val k = c.p.id + "|" + c.model
            Triple(k, res[k], i)
        }
        for (k in comboRank(triples)) {
            val c = rest.firstOrNull { it.p.id + "|" + it.model == k } ?: continue
            if (out.size >= 12) break
            out.add(c)
        }
        return out
    }

    /** v1.4.3 wishlist 65: the ACTIVE combo's chain — its entries in the
     *  user's hand-picked order. No strategy reordering (the user hand-
     *  ordered this list). An entry is skipped when its provider was
     *  deleted, is disabled, has no valid keys, has no quota, or the model
     *  is dead; cooled entries stay. Allowed does NOT apply inside a combo
     *  — the user hand-picked these models. */
    fun comboCandidates(): List<Candidate> {
        sweep()
        resetDay()
        val combo = activeCombo() ?: return emptyList()
        val out = ArrayList<Candidate>()
        for (e in combo.entries) {
            val p = Store.providers.firstOrNull { it.id == e.p } ?: continue
            if (!p.enabled) continue
            if (p.validKeys().isEmpty()) continue
            if (!anyQuota(p)) continue
            if (isDead(Candidate(p, e.m))) continue
            out.add(Candidate(p, e.m))
        }
        return out
    }

    /** v1.4.3 wishlist 67: add one entry to a combo — no duplicate
     *  (provider, model) pair, no length cap. Returns false when the entry
     *  is a duplicate or blank; the caller toasts. Pure, so the editor and
     *  the JVM tests share one rule. */
    fun comboAdd(list: MutableList<ComboEntry>, p: String, m: String): Boolean {
        if (p.isBlank() || m.isBlank()) return false
        if (list.any { it.p == p && it.m == m }) return false
        list.add(ComboEntry(p, m))
        return true
    }

    /** v1.4.5: the editor's drag-and-drop drop target — move the entry at
     *  [from] so it lands at [to], adjusting for the removal shift (when
     *  moving down, the destination shrinks by one after the removal). Pure,
     *  so the editor row and the JVM tests share one rule. */
    fun comboMove(list: MutableList<ComboEntry>, from: Int, to: Int): Boolean {
        if (from < 0 || from >= list.size || to < 0 || to >= list.size || from == to) return false
        val moved = list.removeAt(from)
        // The moved entry takes the drop target's slot and everything
        // between shifts by one, whichever direction the drag went.
        list.add(to, moved)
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

    /** v1.4.3 wishlist 62: a provider's visible models — its Allowed set,
     *  when non-empty, keeps only those ids (catalog order); an empty set
     *  shows the whole catalog. Pure, so the combo picker and the JVM tests
     *  share one rule. */
    fun comboVisibleModels(models: List<String>, allowed: Set<String>): List<String> =
        if (allowed.isEmpty()) models else models.filter { allowed.contains(it) }

    /** v1.4.3: the "providerId|model" keys a Test-all run can still address —
     *  the given providers' visible models (Allowed-filtered). Stale result
     *  entries are pruned to this set when a run finishes. Pure. */
    fun comboLiveKeys(providers: List<Triple<String, List<String>, Set<String>>>): Set<String> {
        val out = HashSet<String>()
        for ((pid, models, allowed) in providers)
            for (m in comboVisibleModels(models, allowed)) out.add(pid + "|" + m)
        return out
    }

    /** v1.4.3 wishlist 66: the combo the picker's combo row routes through —
     *  the one activeComboId names, else the first combo, else null. */
    fun activeCombo(): Combo? =
        Store.settings.combos.firstOrNull { it.id == Store.settings.activeComboId }
            ?: Store.settings.combos.firstOrNull()

    /** v1.4.2: a short cooldown for the combo's slow first-response timeout —
     *  the model answered slowly, it is not busy or broken, so it gets a
     *  brief park instead of the 90 s busy cooldown. */
    fun coolSlow(c: Candidate, ms: Long) {
        modelCool[c.p.id + "|" + c.model] = System.currentTimeMillis() + ms
    }

    /** v1.4.2: the display name for a conversation's model field — sentinels
     *  never reach the UI or an export raw. v1.4.3: COMBO shows the active
     *  combo's own name (wishlist 66: it renames too). */
    fun displayModel(id: String): String = when (id) {
        COMBO -> activeCombo()?.name ?: "Favourite combo"
        AUTO -> "Auto"
        else -> id
    }

    /** v1.4.0 routing: in Auto mode the strategy picks the opener too, not
     *  just the fallback chain. v1.4.3 wishlist 64: the ONE strategy — the
     *  best Test-all result across every visible model opens (Ready fastest
     *  first, 429-Ready next, untested in catalog order, Failed last); with
     *  no results yet the catalog order (the conversation's provider first)
     *  still opens. Returns (provider, model), or null when nothing is
     *  routable. */
    fun pickAuto(primary: Provider): Pair<Provider, String>? {
        sweep()
        resetDay()
        val others = Store.providers.filter {
            it.enabled && it.id != primary.id && it.validKeys().isNotEmpty() &&
                it.models.isNotEmpty() && anyQuota(it)
        }
        val pool = listOf(primary) + others
        val pairs = ArrayList<Pair<Provider, String>>()
        for (p in pool) {
            for (m in p.models) {
                if (m.isBlank()) continue
                if (p.allowed.isNotEmpty() && m !in p.allowed) continue
                if (isDead(Candidate(p, m))) continue
                pairs.add(p to m)
            }
        }
        val res = Store.settings.comboResults
        val triples = pairs.mapIndexed { i, pm ->
            val k = pm.first.id + "|" + pm.second
            Triple(k, res[k], i)
        }
        val best = comboRank(triples).firstOrNull() ?: return null
        return pairs.firstOrNull { it.first.id + "|" + it.second == best }
    }

    /** P2-6: a single shared Random instead of Math.random(), so a draw is
     *  testable (tests inject a seeded rng). v1.4.3: the Thompson sampler is
     *  gone (the ONE auto strategy is Test-all results); the field stays for
     *  the seeded tests. */
    @Volatile var rng: java.util.Random = java.util.Random()

    /** v1.2.0: the key index for this attempt — the cursor walks the key
     *  list, skipping cooled, quota-exhausted and BLANK keys (a blank slot
     *  used to be picked and the request went out with a junk key).
     *  Bug-fix round Dec 16: returns -1 when every key is parked, exhausted
     *  or blank; the caller then skips the candidate with a clear reason
     *  instead of burning an attempt on a guaranteed auth failure. */
    fun pickKey(p: Provider): Int {
        val n = p.keys.size
        if (n == 0) return 0
        val start = (keyCursor[p.id] ?: 0).coerceIn(0, n - 1)
        val now = System.currentTimeMillis()
        for (off in 0 until n) {
            val i = (start + off) % n
            if (p.keys[i].isBlank()) continue
            if ((keyCool[p.id + "|" + i] ?: 0L) > now) continue
            if (!keyQuotaLeft(p, i)) continue
            keyCursor[p.id] = i
            return i
        }
        return -1
    }

    /** v1.2.0: true when some key of p is neither cooled nor out of quota —
     *  decides whether a failed attempt rotates to the next key or the next
     *  provider. */
    fun keyAvailable(p: Provider): Boolean {
        val now = System.currentTimeMillis()
        for (i in p.keys.indices) {
            if (p.keys[i].isBlank()) continue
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

    /** Bug-fix round Dec 16 (runtime report): the walk used to end with one
     *  generic "every provider is busy or out of free quota" line no matter
     *  WHY every candidate was skipped — a cooldown, a dead model, no usable
     *  key or a concrete provider error all read the same. The walk now
     *  tallies skip reasons and the last real failure; this pure helper
     *  turns them into a specific message. Pure, so the JVM tests pin it. */
    fun finalRunError(combo: Boolean, total: Int, cooled: Int, dead: Int,
                      noKey: Int, lastFail: String?, lastFailCand: String): String {
        val reasons = ArrayList<String>()
        if (cooled > 0) reasons.add(cooled.toString() + " cooling down")
        if (dead > 0) reasons.add(dead.toString() + " dead models")
        if (noKey > 0) reasons.add(noKey.toString() + " without a usable key")
        val head = when {
            combo -> "Favourite combo: no entry could serve this message"
            total <= 1 -> "The selected model could not serve this message"
            else -> "Auto: every candidate failed (" + total + " tried)"
        }
        var s = head
        if (reasons.isNotEmpty()) s += " — " + reasons.joinToString(", ")
        if (!lastFail.isNullOrBlank())
            s += ". Last error — " + lastFailCand + ": " + lastFail
        else
            s += if (combo) ". Wait a moment or edit the combo in Routing."
                 else ". Wait a moment or pick another model."
        return s
    }
}
