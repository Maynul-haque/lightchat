package bd.desertfox.lightchat

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/** A single web-search hit: title, snippet and source URL. */
class WebResult(val title: String, val snippet: String, val url: String)

/**
 * Batch C — manual web search (DuckDuckGo, free, no API key, no new
 * dependency). Runs on the caller's worker thread; never on the UI thread.
 *
 * DuckDuckGo's lightweight HTML endpoints are scraped with plain string /
 * regex extraction — no HTML parser library. Both known markups are handled:
 * html.duckduckgo.com/html/ (`result__a` / `result__snippet`) and
 * lite.duckduckgo.com/lite/ (`result-link` / `result-snippet`).
 *
 * Honest limitation: DuckDuckGo serves a bot-challenge ("anomaly") page to
 * some datacenter IPs, so from some networks the search returns nothing.
 * That is never fatal — the caller keeps the chat going without results
 * and says so (see MainActivity.startStream). On a normal phone connection
 * the endpoints return real results.
 */
object WebSearch {
    /** P1-1: the doc promise and the code now agree — 5 results max. */
    private const val MAX_RESULTS = 5
    private const val MAX_CHARS = 6000
    private const val TIMEOUT_MS = 10000L

    private val A_TAG = Pattern.compile(
        "<a[^>]+class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL)
    private val A_TAG_LITE = Pattern.compile(
        "<a[^>]+class=\"result-link\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL)
    private val SNIP = Pattern.compile(
        "<a[^>]+class=\"result__snippet\"[^>]*>(.*?)</a>", Pattern.DOTALL)
    private val SNIP_LITE = Pattern.compile(
        "<td[^>]+class=\"result-snippet\"[^>]*>(.*?)</td>", Pattern.DOTALL)
    private val TAG = Pattern.compile("<[^>]+>")
    private val WS = Pattern.compile("\\s+")

    /** Why a search produced nothing: "blocked" (bot challenge), "network"
     *  (no connectivity / DNS / timeout) or "none" (a clean empty result page).
     *  P1-1: the caller must be able to tell the user which one happened
     *  instead of quietly answering without results. */
    data class Outcome(val results: List<WebResult>, val fail: String?)

    /** P1-1: identical queries within 10 minutes are served from memory. */
    private val cache = HashMap<String, Pair<Long, List<WebResult>>>()
    private const val CACHE_MS = 10 * 60 * 1000L

    private fun cacheGet(q: String): List<WebResult>? = synchronized(cache) {
        val hit = cache[q] ?: return null
        if (System.currentTimeMillis() - hit.first > CACHE_MS) { cache.remove(q); return null }
        return hit.second
    }
    private fun cachePut(q: String, r: List<WebResult>) = synchronized(cache) {
        if (cache.size > 32) cache.clear()
        cache[q] = System.currentTimeMillis() to r
    }

    /** Search DuckDuckGo for [query]. Never throws for ordinary failure;
     *  [Outcome.fail] says why nothing came back. */
    fun searchOut(query: String): Outcome {
        val q = query.trim()
        if (q.isEmpty()) return Outcome(emptyList(), "none")
        cacheGet(q)?.let {
            TraceLog.log("search", "cache hit results=" + it.size)
            return Outcome(it, null)
        }
        TraceLog.log("search", "start query=" + q.take(80))
        val encoded = try { URLEncoder.encode(q, "UTF-8") }
            catch (e: Exception) { return Outcome(emptyList(), "none") }
        val endpoints = arrayOf(
            "https://html.duckduckgo.com/html/?q=" + encoded,
            "https://lite.duckduckgo.com/lite/?q=" + encoded
        )
        var kind = "network"
        for (url in endpoints) {
            try {
                val html = fetch(url) ?: continue
                // P1-1: DuckDuckGo serves a bot-challenge page to flagged IPs —
                // a 200 with no results is not the same as "no matches".
                val results = parse(html)
                if (results.isEmpty()) {
                    val lower = html.lowercase()
                    if (lower.contains("anomaly") || lower.contains("challenge") ||
                        lower.contains("captcha") || lower.contains("unusual traffic")) {
                        kind = "blocked"
                        TraceLog.log("search", "bot challenge from " + url.substring(8, 28))
                        continue
                    }
                }
                if (results.isNotEmpty()) {
                    TraceLog.log("search", "done results=" + results.size + " via " + url.substring(8, 28))
                    cachePut(q, results)
                    return Outcome(results, null)
                }
                kind = "none"
                TraceLog.log("search", "no results from " + url.substring(8, 28))
            } catch (e: Exception) {
                kind = "network"
                TraceLog.log("search", "fail " + url.substring(8, 28) + ": " + e.javaClass.simpleName)
            }
        }
        TraceLog.log("search", "fail — " + kind)
        return Outcome(emptyList(), kind)
    }

    /** Compat wrapper for existing callers and tests. */
    fun search(query: String): List<WebResult> = searchOut(query).results


    private fun fetch(url: String): String? {
        val req = okhttp3.Request.Builder()
            .url(url)
            .header("User-Agent", "LightChat/" + BuildInfo.VERSION_NAME)
            .header("Accept", "text/html")
            .get()
            .build()
        val call = ChatClient.sharedClient().newCall(req)
        call.timeout().timeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        val r = call.execute()
        r.use { resp ->
            if (resp.code != 200) {
                TraceLog.log("search", "HTTP " + resp.code + " from " + url.substring(8, 28))
                return null
            }
            val bytes = resp.body?.bytes() ?: return null
            if (bytes.size > 512 * 1024) return null
            return String(bytes, Charsets.UTF_8)
        }
    }

    /** Extract results from DuckDuckGo HTML (either endpoint's markup). */
    fun parse(html: String): List<WebResult> {
        val out = ArrayList<WebResult>()
        var total = 0
        val links = ArrayList<Pair<String, String>>()
        var m = A_TAG.matcher(html)
        while (m.find()) links.add(Pair(cleanUrl(m.group(1)), cleanText(m.group(2))))
        if (links.isEmpty()) {
            m = A_TAG_LITE.matcher(html)
            while (m.find()) links.add(Pair(cleanUrl(m.group(1)), cleanText(m.group(2))))
        }
        val snippets = ArrayList<String>()
        var s = SNIP.matcher(html)
        while (s.find()) snippets.add(cleanText(s.group(1)))
        if (snippets.isEmpty()) {
            s = SNIP_LITE.matcher(html)
            while (s.find()) snippets.add(cleanText(s.group(1)))
        }
        // P1-1: dedup by normalised URL (scheme/host-insensitive, no query),
        // then enforce the context cap on the deduped list.
        val seen = HashSet<String>()
        for (i in links.indices) {
            if (out.size >= MAX_RESULTS) break
            val title = links[i].second
            val url = links[i].first
            if (title.isEmpty() || url.isEmpty()) continue
            val norm = url.lowercase()
                .replaceFirst("^https?://".toRegex(), "")
                .trimEnd('/')
                .substringBefore('?')
                .trimEnd('/')
            if (!seen.add(norm)) continue
            var snippet = if (i < snippets.size) snippets[i] else ""
            if (snippet.length > 400) snippet = snippet.substring(0, 400)
            val len = title.length + snippet.length + url.length + 8
            if (total + len > MAX_CHARS) break
            total += len
            out.add(WebResult(title, snippet, url))
        }
        return out
    }

    /** DuckDuckGo wraps result links as //duckduckgo.com/l/?uddg=<urlencoded>.
     *  Unwrap to the real URL so sources are readable and tappable. */
    fun cleanUrl(raw: String): String {
        var u = raw.trim()
        if (u.startsWith("//")) u = "https:" + u
        val marker = "uddg="
        val idx = u.indexOf(marker)
        if (u.contains("duckduckgo.com/l/") && idx >= 0) {
            val enc = u.substring(idx + marker.length)
            val end = enc.indexOf('&').let { if (it < 0) enc.length else it }
            return try {
                java.net.URLDecoder.decode(enc.substring(0, end), "UTF-8")
            } catch (e: Exception) { u }
        }
        return u
    }

    private fun cleanText(raw: String): String {
        var t = TAG.matcher(raw).replaceAll("")
        t = t.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        t = WS.matcher(t.trim()).replaceAll(" ")
        return t
    }

    /** The context block appended to the system prompt for a search message,
     *  so the model summarises the answer from the results and cites them. */
    fun contextBlock(query: String, results: List<WebResult>): String {
        val sb = StringBuilder()
        sb.append("\n\n[Web search results for \"").append(query.take(120)).append("\" — ")
        sb.append("use these results and give a thorough, detailed answer in complete sentences. ")
        sb.append("Cite sources inline with bracketed numbers like [1] or [2] that match the numbered results below; ")
        sb.append("never paste raw URLs in the answer text. ")
        sb.append("If the results do not cover the question, say so plainly.]\n")
        for ((i, r) in results.withIndex()) {
            sb.append("[").append(i + 1).append("] ").append(r.title).append("\n")
            if (r.snippet.isNotEmpty()) sb.append("    ").append(r.snippet).append("\n")
            sb.append("    URL: ").append(r.url).append("\n")
        }
        return sb.toString()
    }
}
