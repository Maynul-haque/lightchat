package bd.desertfox.lightchat

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** v1.2.4 wishlist item 18: tool calling. Four launch tools — web search,
 *  current date/time, calculator, link reader — are offered to the model;
 *  when it answers with a tool call the app executes it and feeds the result
 *  back. Two transports: native (the OpenAI-compatible "tools" request field)
 *  and prompt (the tool list goes into the system prompt and the model is
 *  asked to answer with one JSON object {"tool": name, "args": {...}} — works
 *  on any provider that ignores "tools"). No android.* imports so the pure
 *  parts compile and test on the JVM. */
object ToolKit {
    const val MAX_ROUNDS = 5
    private const val LINK_CHARS = 6000
    private val WS = Pattern.compile("\\s+")
    // v1.2.8 efficiency: compiled once instead of per read_link call
    private val PRIV_172 = Regex("^172\\.(1[6-9]|2[0-9]|3[01])\\.")

    val KNOWN = listOf("web_search", "now", "calculator", "read_link")

    /** The tools as an OpenAI "tools" array. */
    fun defs(): JSONArray {
        val arr = JSONArray()
        fun def(name: String, desc: String, vararg props: Pair<String, String>) {
            val p = JSONObject()
            val req = JSONArray()
            for ((n, d) in props) {
                p.put(n, JSONObject().put("type", "string").put("description", d))
                req.put(n)
            }
            arr.put(JSONObject().put("type", "function").put("function",
                JSONObject().put("name", name).put("description", desc)
                    .put("parameters", JSONObject().put("type", "object")
                        .put("properties", p).put("required", req))))
        }
        def("web_search", "Search the web. Use it for anything recent, time-sensitive, or that you are not certain about.",
            "query" to "The search query.")
        def("now", "The current date and time in the device's timezone. Use it whenever the current date or time matters.")
        def("calculator", "Evaluate an arithmetic expression (+ - * / % ^, parentheses). Use it instead of doing arithmetic in your head.",
            "expression" to "The expression, e.g. (1250*12)/7")
        def("read_link", "Fetch a web page and return its readable text. Use it when the user gives a link to read or summarize.",
            "url" to "The full http(s) URL.")
        return arr
    }

    /** Prompt-mode system block: the same four tools described in prose. */
    fun promptBlock(): String {
        return ("\n\n[You can use tools. Available: web_search(query) to search the web; now() for the current " +
            "date and time; calculator(expression) for arithmetic (+ - * / % ^ and parentheses); " +
            "read_link(url) to fetch a web page's text. To use one, reply with ONLY a JSON object and " +
            "nothing else: {\"tool\": \"<name>\", \"args\": {<arguments>}}. The app will run it, give you the " +
            "result, and you then answer the user. If no tool is needed, just answer normally with no JSON.]")
    }

    /** Parses a prompt-mode reply as a tool call. Only a reply that starts
     *  with a JSON object naming a known tool counts; anything else is a
     *  normal answer. Returns (name, args) or null. */
    fun parseCall(text: String): Pair<String, JSONObject>? {
        var t = text.trim()
        if (t.startsWith("```")) {
            val nl = t.indexOf('\n')
            if (nl in 1 until t.length - 1) t = t.substring(nl + 1).trim()
        }
        if (!(t.startsWith("{") && t.take(60).contains("\"tool\""))) return null
        val end = t.lastIndexOf('}')
        if (end <= 0) return null
        val j = try { JSONObject(t.substring(0, end + 1)) } catch (e: Exception) { return null }
        val name = j.optString("tool")
        if (!KNOWN.contains(name)) return null
        val args = j.optJSONObject("args") ?: JSONObject()
        return Pair(name, args)
    }

    /** Runs a native tool_calls array (OpenAI format); returns the result
     *  texts, one per call, plus a short human label for the chat note. */
    /** P1-53: at most this many tool calls EXECUTE per round — a hostile or
     *  buggy model emitting 500 calls used to fire 500 upstream fetches
     *  (quota, battery, tail blow-up). Skipped calls still get their own
     *  result slot so results stay aligned 1:1 with the calls. */
    const val MAX_CALLS_PER_ROUND = 8

    fun runCalls(calls: JSONArray, memo: MutableMap<String, String> = HashMap()): Pair<List<String>, String> {
        val results = ArrayList<String>()
        val labels = ArrayList<String>()
        var executed = 0
        for (i in 0 until calls.length()) {
            val c = calls.optJSONObject(i)
            val fn = c?.optJSONObject("function")
            // P1-15: a malformed call still gets its slot — results must
            // align 1:1 with the calls so tailFor lands every result under
            // the tool_call_id it belongs to (the old loop shortened the
            // list and every later result drifted one call up).
            if (c == null || fn == null) {
                results.add("error: malformed tool call")
                labels.add("malformed tool call")
                continue
            }
            val name = fn.optString("name")
            val args = try { JSONObject(fn.optString("arguments")) } catch (e: Exception) { JSONObject() }
            // P1-53: past the per-round cap the call gets an error slot
            // instead of executing — one more side effect can leak through.
            if (executed >= MAX_CALLS_PER_ROUND) {
                results.add("error: skipped — this round already ran " + MAX_CALLS_PER_ROUND + " tool calls")
                labels.add(name + " (skipped)")
                continue
            }
            executed++
            results.add(execOne(name, args, memo))
            val shown = when (name) {
                "web_search" -> flattenQuery(args.opt("query"))
                "calculator" -> args.optString("expression")
                "read_link" -> args.optString("url")
                else -> ""
            }
            // P2-D#50: cut60 never splits a surrogate pair.
            labels.add(name + (if (shown.isNotBlank()) "(" + cut60(shown) + ")" else "()"))
        }
        if (results.isEmpty()) results.add("error: no usable tool call")
        // P1-53: the joined label line is capped too. P2-D#50 (ported from
        // the fork): the cap cuts on a code-point boundary — a blind take
        // could split a surrogate pair.
        return Pair(results, capped(labels.joinToString(", "), 4_000))
    }

    /** P2-D#50 (ported from the fork): truncation that never splits a
     *  surrogate pair. */
    internal fun safeTake(s: String, n: Int): String {
        if (n < 0 || s.length <= n) return s
        var cut = n
        if (cut > 0 && Character.isHighSurrogate(s[cut - 1]) &&
            cut < s.length && Character.isLowSurrogate(s[cut])) cut--
        return s.substring(0, cut)
    }

    /** P2-D#50 (ported from the fork): a capped cut that marks where it
     *  stopped. */
    internal fun capped(s: String, cap: Int): String {
        if (cap <= 0 || s.length <= cap) return s
        return safeTake(s, cap) + "\n[truncated at " + cap + " chars]"
    }

    /** P2-D#50 (ported from the fork): a blind take(60) could split a
     *  surrogate pair and end the label on a lone high surrogate (rendered
     *  as "?"). Cut on a code-point boundary instead. */
    internal fun cut60(s: String): String {
        if (s.length <= 60) return s
        var n = 60
        if (s[n - 1].isHighSurrogate()) n -= 1
        return s.substring(0, n)
    }

    /** The messages appended after the history for the next round: the
     *  assistant's tool_calls message, then one tool result per call. */
    /** P1-36 r2 (Muse, Dec 15): a structured query arg is flattened to its
     *  string values instead of being interpolated raw — optString on an
     *  object returns its JSON toString, which used to go into the search
     *  URL verbatim. */
    internal fun flattenQuery(v: Any?): String = when (v) {
        is String -> v.trim()
        is JSONObject -> {
            val sb = StringBuilder()
            v.keys().forEach { k -> if (sb.isNotEmpty()) sb.append(' '); sb.append(v.optString(k)) }
            sb.toString().trim()
        }
        is JSONArray -> {
            val sb = StringBuilder()
            for (i in 0 until v.length()) {
                if (sb.isNotEmpty()) sb.append(' '); sb.append(v.optString(i))
            }
            sb.toString().trim()
        }
        else -> ""
    }

    fun tailFor(calls: JSONArray, results: List<String>, content: String = ""): JSONArray {
        val t = JSONArray()
        val am = JSONObject().put("role", "assistant").put("tool_calls", calls)
        if (content.isNotBlank()) am.put("content", content)
        t.put(am)
        for (i in 0 until calls.length()) {
            // P1-15: one tool message per call, in order, malformed calls
            // included — the id falls back to the positional call_N so the
            // result still lands under the right slot.
            val c = calls.optJSONObject(i)
            val fn = c?.optJSONObject("function")
            val id = c?.optString("id")?.takeIf { it.isNotEmpty() } ?: "call_" + (i + 1)
            t.put(JSONObject().put("role", "tool")
                .put("tool_call_id", id)
                .put("name", fn?.optString("name") ?: "")
                .put("content", results.getOrNull(i) ?: "error: missing result"))
        }
        return t
    }

    /** v1.2.6 item 20: appended on the LAST round. The tools are dropped
     *  from that request, so the model must answer from the results it has
     *  instead of looping until the round cap. */
    fun finalNudge(): String {
        return ("\n\n[You have used all your tool rounds. The tool results above are all you " +
            "will get. Answer the user's question now in your own words — do NOT call any " +
            "more tools. If the results are thin, say so briefly and answer with what you have.]")
    }

    private fun execOne(name: String, args: JSONObject, memo: MutableMap<String, String>): String {
        return try {
            when (name) {
                "web_search" -> {
                    val q = flattenQuery(args.opt("query"))
                    if (q.isEmpty()) "error: empty query"
                    else {
                        // v1.2.6 item 20: the same query twice in one turn runs
                        // the search once; repeats get the cached results.
                        val key = "search:" + q.lowercase()
                        val hit = memo[key]
                        if (hit != null) return hit + "\n(cached — same query already searched this turn)"
                        val rs = WebSearch.searchOut(q, WebSearch.cfgFrom(Store.settings)).results
                        if (rs.isEmpty()) "No results found for this query."
                        else {
                            val sb = StringBuilder()
                            for ((i, r) in rs.withIndex()) {
                                // A36 (Muse residual, Dec 15): tool-result
                                // fields are web text — flattened like the
                                // context block, so no result can forge prompt
                                // structure.
                                sb.append("[").append(i + 1).append("] ").append(WebSearch.flatField(r.title)).append("\n")
                                if (r.snippet.isNotEmpty()) sb.append(WebSearch.flatField(r.snippet)).append("\n")
                                sb.append("URL: ").append(WebSearch.flatField(r.url)).append("\n")
                            }
                            val out = sb.toString()
                            memo[key] = out
                            out
                        }
                    }
                }
                "now" -> {
                    val tz = TimeZone.getDefault()
                    val df = SimpleDateFormat("EEEE, d MMMM yyyy, h:mm a", Locale.US)
                    df.timeZone = tz
                    val off = tz.getOffset(System.currentTimeMillis())
                    val hrs = Math.abs(off) / 3_600_000
                    val mins = Math.abs(off) / 60_000 % 60
                    // P2: the sign came from the whole-hours value, so a negative
                    // offset smaller than an hour (GMT-0:30) printed as "+0:30".
                    df.format(Date()) + String.format(Locale.US, " (GMT%s%d:%02d)",
                        if (off >= 0) "+" else "-", hrs, mins)
                }
                "calculator" -> {
                    val e = args.optString("expression").trim()
                    val v = Calc.eval(e)
                    if (v == null) "error: could not parse the expression"
                    // P2-D#47: a huge echoed expression used to push the answer
                    // out of the tool's own size budget — cap the echo, never
                    // the answer.
                    else (if (e.length > 120) e.take(120) + "\u2026" else e) + " = " + v
                }
                "read_link" -> readLink(args.optString("url"))
                else -> "error: unknown tool '" + name + "'"
            }
        } catch (e: Exception) {
            "error: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** Fetches a page's readable text. Local/private hosts are refused. */
    /** P1-2: true when the address is loopback, RFC1918, CGNAT, link-local
     *  or an IPv6 loopback/ULA/link-local/mapped-private address. */
    fun isPrivateInet(a: java.net.InetAddress): Boolean {
        if (a.isLoopbackAddress || a.isLinkLocalAddress || a.isAnyLocalAddress ||
            a.isSiteLocalAddress) return true
        val b = a.address
        if (b.size == 4) {
            if (b[0] == 10.toByte()) return true
            if (b[0] == 172.toByte() && (b[1].toInt() and 0xF0) == 16) return true
            if (b[0] == 192.toByte() && b[1] == 168.toByte()) return true
            if (b[0] == 100.toByte() && (b[1].toInt() and 0xC0) == 64) return true // CGNAT
            if (b[0] == 169.toByte() && b[1] == 254.toByte()) return true
            if (b[0] == 0.toByte()) return true
            // P2-8: multicast 224-239 and reserved 240-255 are not public
            // either — SSRF gates must refuse them like the rest.
            val u0 = b[0].toInt() and 0xFF
            if (u0 >= 224) return true
            return false
        }
        // IPv6
        if (b.size == 16) {
            // P2-8: validate the FULL ::ffff:0:0/96 prefix before trusting
            // the embedded IPv4 — the old check looked only at bytes 10-11,
            // so e.g. ::fffe:102:304 read as a mapped address.
            val zero96 = b[0] == 0.toByte() && b[1] == 0.toByte() && b[2] == 0.toByte() &&
                b[3] == 0.toByte() && b[4] == 0.toByte() && b[5] == 0.toByte() &&
                b[6] == 0.toByte() && b[7] == 0.toByte() && b[8] == 0.toByte() &&
                b[9] == 0.toByte()
            if (zero96 && b[10] == 0xff.toByte() && b[11] == 0xff.toByte())
                return isPrivateInet(java.net.Inet4Address.getByAddress(b.copyOfRange(12, 16)))
            // NAT64 64:ff9b::/96 — well-known prefix, embedded IPv4 at the tail.
            if (b[0] == 0.toByte() && b[1] == 0x64.toByte() && b[2] == 0xff.toByte() &&
                b[3] == 0x9b.toByte() && b[4] == 0.toByte() && b[5] == 0.toByte() &&
                b[6] == 0.toByte() && b[7] == 0.toByte() && b[8] == 0.toByte() &&
                b[9] == 0.toByte() && b[10] == 0.toByte() && b[11] == 0.toByte())
                return isPrivateInet(java.net.Inet4Address.getByAddress(b.copyOfRange(12, 16)))
            // 6to4 2002::/16 — the embedded IPv4 sits at bytes 2-5.
            if (b[0] == 0x20.toByte() && b[1] == 0x02.toByte())
                return isPrivateInet(java.net.Inet4Address.getByAddress(b.copyOfRange(2, 6)))
        }
        if (b[0] == 0xfe.toByte() && (b[1].toInt() and 0xC0) == 0x80) return true // fe80::
        if ((b[0].toInt() and 0xFE) == 0xFC) return true // fc00::/7 unique-local
        if (b[0] == 0xff.toByte()) return true // multicast
        return false
    }

    /** P1-14: how many redirects read_link follows (1 original + 5 hops). */
    const val MAX_REDIRECTS = 5

    /** P1-14, testable: parse, resolve and SSRF-gate ONE hop of a read_link
     *  walk. error != null means the hop is refused for that reason;
     *  otherwise host/addrs are what the connection must be pinned to. The
     *  per-hop re-check is what makes a redirect to a private IP refused
     *  exactly like a direct request (resolve-all + pinning, per hop). */
    class Hop(val error: String?, val host: String, val addrs: List<java.net.InetAddress>)
    fun hopGate(urlStr: String): Hop {
        val u = urlStr.trim()
        if (u.isEmpty()) return Hop("error: no url", "", emptyList())
        // P2-D#22: the scheme check was case-sensitive — "HTTPS://…" is a
        // legal URL and used to be refused here.
        val low = u.lowercase()
        if (!(low.startsWith("http://") || low.startsWith("https://")))
            return Hop("error: only http(s) links can be read", "", emptyList())
        // P2: java.net.URI rejects IDN hosts (https://বাংলা.example.com) —
        // host came back null and the URL was refused as invalid. Fall back
        // to a hand parse and normalize through IDN (punycode).
        val host = try {
            val h = java.net.URI(u).host
            val raw = if (!h.isNullOrEmpty()) h else {
                val rest = u.substringAfter("://")
                val auth = rest.substringBefore('/').substringBefore('?').substringBefore('#')
                    .substringAfterLast("@")
                if (auth.startsWith("[")) auth.substringBefore(']') else auth.substringBefore(':')
            }
            if (raw.isEmpty()) "" else java.net.IDN.toASCII(raw).lowercase()
        } catch (e: Exception) { "" }
        if (host.isEmpty()) return Hop("error: invalid url", "", emptyList())
        // P1-2: name-level fast path (localhost, .local/.internal mDNS names).
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal"))
            return Hop("error: local addresses cannot be read", host, emptyList())
        // P1-2: resolve the host and refuse if ANY resolved address is private.
        // This catches decimal/hex/octal-encoded private IPs too — they all
        // come back as real addresses. The resolved answer is then pinned onto
        // the connection, so a rebinding DNS server cannot swap it in mid-call.
        val addrs = try { java.net.InetAddress.getAllByName(host).toList() }
            catch (e: Exception) { return Hop("error: could not resolve the host", host, emptyList()) }
        if (addrs.isEmpty()) return Hop("error: could not resolve the host", host, emptyList())
        if (addrs.any { isPrivateInet(it) })
            return Hop("error: local addresses cannot be read", host, emptyList())
        return Hop(null, host, addrs)
    }

    /** P1-14, testable: the absolute URL a redirect response points at, or
     *  null when the response is not one of the redirect statuses or the
     *  Location cannot be resolved against the current URL. Relative
     *  locations resolve; HttpUrl only ever produces http(s). */
    fun redirectTarget(current: String, code: Int, location: String?): String? {
        if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) return null
        if (location.isNullOrBlank()) return null
        val base = current.toHttpUrlOrNull() ?: return null
        val next = base.resolve(location.trim()) ?: return null
        return next.toString()
    }

    fun readLink(rawUrl: String): String {
        // P1-14: redirects are followed by hand — each hop re-runs the full
        // SSRF gate (scheme, name fast path, resolve-all, private refusal)
        // and pins DNS to that hop's own addresses, so a redirect to a
        // private IP is refused exactly like a direct request. Max 5 hops.
        var current = rawUrl.trim()
        for (hop in 0..MAX_REDIRECTS) {
            val g = hopGate(current)
            if (g.error != null) return g.error
            try {
                val pinned = object : okhttp3.Dns {
                    override fun lookup(h: String): List<java.net.InetAddress> =
                        if (h.equals(g.host, ignoreCase = true)) g.addrs else okhttp3.Dns.SYSTEM.lookup(h)
                }
                val client = ChatClient.sharedClient().newBuilder()
                    .followRedirects(false) // P1-14: redirects are followed by hand, one gate per hop
                    .dns(pinned)
                    .build()
                val req = okhttp3.Request.Builder().url(current)
                    .header("User-Agent", "LightChat/" + BuildInfo.VERSION_NAME)
                    .header("Accept", "text/html,application/xhtml+xml,text/plain").get().build()
                val call = client.newCall(req)
                call.timeout().timeout(15000, TimeUnit.MILLISECONDS)
                var done: String? = null
                call.execute().use { resp ->
                    val next = redirectTarget(current, resp.code, resp.header("Location"))
                    if (next != null) { current = next } // follow the hop
                    else if (resp.code != 200) done = "HTTP " + resp.code + " — could not read the page"
                    else {
                        // P1-13: capped streaming read — the 512 K cap now
                        // bounds the read itself instead of truncating after
                        // a full load.
                        val body = Net.cappedString(resp, 512 * 1024, truncateToEnd = true)
                            ?: "error: empty page"
                        var text = body
                        if ((resp.header("Content-Type") ?: "").contains("html")) text = stripHtml(text)
                        text = WS.matcher(text.trim()).replaceAll(" ")
                        done = if (text.isEmpty())
                            "error: the page has no readable text (it may need JavaScript)"
                        else if (text.length > LINK_CHARS)
                            text.substring(0, LINK_CHARS) + " […] text truncated"
                        else text
                    }
                }
                if (done != null) return done!!
            } catch (e: Exception) {
                return "error: could not fetch the page (" + (e.message ?: e.javaClass.simpleName) + ")"
            }
        }
        return "error: too many redirects"
    }

    fun stripHtml(html: String): String {
        // R1-C (full recheck P1-6, Dec 16): linear tag scan with the old
        // regex's exact semantics ("<" + 1-or-more non-">" + ">" becomes one
        // space; "<>" and an unterminated "<..." stay literal). The regex
        // was quadratic on a hostile page of repeated "<a" with no ">":
        // every match attempt rescanned to end of input, and a tool timeout
        // interrupt does not stop regex matching. Here each indexOf either
        // consumes through its ">" or fails once and the rest is copied
        // verbatim, so the whole pass is O(n).
        val out = StringBuilder(html.length)
        var i = 0
        while (i < html.length) {
            val c = html[i]
            if (c != '<') { out.append(c); i++; continue }
            val gt = html.indexOf('>', i + 1)
            if (gt < 0) { out.append(html, i, html.length); break }
            if (gt == i + 1) { out.append(c); i++; continue }
            out.append(' ')
            i = gt + 1
        }
        var t = out.toString()
        t = t.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        return t
    }

    /** Recursive-descent arithmetic: + - * / % ^ (and × ÷), parentheses,
     *  unary minus, decimals. Returns null on any parse or zero-division. */
    object Calc {
        fun eval(src: String): String? {
            val s = src.replace("_", "").replace(",", "").filterNot { it.isWhitespace() }
            // P0-5: model-controlled input — a prompt injection emitting
            // thousands of "(" or unary signs drove the recursive parser to
            // StackOverflowError (an Error, not caught by the tool guard).
            // Cap the input and the nesting it can drive; the caller turns
            // null into a tool error string.
            if (s.length > 500) return null
            var depth = 0; var maxDepth = 0
            var run = 0; var maxRun = 0
            for (ch in s) when {
                ch == '(' -> { depth++; if (depth > maxDepth) maxDepth = depth }
                ch == ')' -> if (depth > 0) depth--
                ch == '-' || ch == '+' -> { run++; if (run > maxRun) maxRun = run }
                else -> run = 0
            }
            if (maxDepth > 64 || maxRun > 64) return null
            val p = Parser(s)
            val v = p.parse() ?: return null
            if (!p.atEnd()) return null
            if (v.isNaN() || v.isInfinite()) return null
            return if (v == Math.floor(v) && Math.abs(v) < 1e15) v.toLong().toString()
            else {
                // P1-54: trimming the WHOLE formatted string ate the
                // exponent's zero — 1e20 printed as "1.000000000e+2",
                // wrong by 1e18 and fed to the model. Strip the mantissa
                // only.
                val f = String.format(Locale.US, "%.10g", v)
                val e = f.indexOf('e')
                val mant = if (e < 0) f else f.substring(0, e)
                val exp = if (e < 0) "" else f.substring(e)
                // only a mantissa WITH a decimal point may lose its zeros —
                // "500" and "250000000" must survive untouched.
                (if (mant.contains('.')) mant.trimEnd('0').trimEnd('.') else mant) + exp
            }
        }

        private class Parser(val s: String) {
            var i = 0
            fun atEnd(): Boolean = i >= s.length
            fun parse(): Double? = expr()
            fun expr(): Double? {
                var v = term() ?: return null
                while (i < s.length && (s[i] == '+' || s[i] == '-')) {
                    val op = s[i]; i++
                    val r = term() ?: return null
                    v = if (op == '+') v + r else v - r
                }
                return v
            }
            fun term(): Double? {
                var v = unary() ?: return null
                while (i < s.length && (s[i] == '*' || s[i] == '/' || s[i] == '%' || s[i] == '×' || s[i] == '÷')) {
                    val op = s[i]; i++
                    val r = unary() ?: return null
                    v = when (op) {
                        '*', '×' -> v * r
                        '/', '÷' -> if (r == 0.0) return null else v / r
                        else -> if (r == 0.0) return null else v % r
                    }
                }
                return v
            }
            fun unary(): Double? {
                if (i < s.length && s[i] == '-') { i++; val v = unary() ?: return null; return -v }
                if (i < s.length && s[i] == '+') { i++; return unary() }
                return power()
            }
            fun power(): Double? {
                val base = atom() ?: return null
                if (i < s.length && s[i] == '^') { i++; val e = unary() ?: return null; return Math.pow(base, e) }
                return base
            }
            fun atom(): Double? {
                if (i < s.length && s[i] == '(') {
                    i++
                    val v = expr() ?: return null
                    if (i >= s.length || s[i] != ')') return null
                    i++
                    return v
                }
                val st = i
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                if (i == st) return null
                return s.substring(st, i).toDoubleOrNull()
            }
        }
    }
}
