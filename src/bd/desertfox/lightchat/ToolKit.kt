package bd.desertfox.lightchat

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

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
    private val TAG = Pattern.compile("<[^>]+>")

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
    fun runCalls(calls: JSONArray, memo: MutableMap<String, String> = HashMap()): Pair<List<String>, String> {
        val results = ArrayList<String>()
        val labels = ArrayList<String>()
        for (i in 0 until calls.length()) {
            val c = calls.optJSONObject(i) ?: continue
            val fn = c.optJSONObject("function") ?: continue
            val name = fn.optString("name")
            val args = try { JSONObject(fn.optString("arguments")) } catch (e: Exception) { JSONObject() }
            results.add(execOne(name, args, memo))
            val shown = when (name) {
                "web_search" -> args.optString("query")
                "calculator" -> args.optString("expression")
                "read_link" -> args.optString("url")
                else -> ""
            }
            labels.add(name + (if (shown.isNotBlank()) "(" + shown.take(60) + ")" else "()"))
        }
        if (results.isEmpty()) results.add("error: no usable tool call")
        return Pair(results, labels.joinToString(", "))
    }

    /** The messages appended after the history for the next round: the
     *  assistant's tool_calls message, then one tool result per call. */
    fun tailFor(calls: JSONArray, results: List<String>, content: String = ""): JSONArray {
        val t = JSONArray()
        val am = JSONObject().put("role", "assistant").put("tool_calls", calls)
        if (content.isNotBlank()) am.put("content", content)
        t.put(am)
        for (i in 0 until calls.length()) {
            val c = calls.optJSONObject(i) ?: continue
            val fn = c.optJSONObject("function") ?: continue
            t.put(JSONObject().put("role", "tool")
                .put("tool_call_id", c.optString("id", "call_" + (i + 1)))
                .put("name", fn.optString("name"))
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
                    val q = args.optString("query").trim()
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
                                sb.append("[").append(i + 1).append("] ").append(r.title).append("\n")
                                if (r.snippet.isNotEmpty()) sb.append(r.snippet).append("\n")
                                sb.append("URL: ").append(r.url).append("\n")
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
                    val hrs = off / 3_600_000
                    val mins = Math.abs(off) / 60_000 % 60
                    df.format(Date()) + String.format(Locale.US, " (GMT%s%d:%02d)",
                        if (hrs >= 0) "+" else "-", Math.abs(hrs), mins)
                }
                "calculator" -> {
                    val e = args.optString("expression").trim()
                    val v = Calc.eval(e)
                    if (v == null) "error: could not parse the expression"
                    else e + " = " + v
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
            return false
        }
        // IPv6
        if (b.size == 16 && b[10] == 0xff.toByte() && b[11] == 0xff.toByte())
            return isPrivateInet(java.net.Inet4Address.getByAddress(b.copyOfRange(12, 16)))
        if (b[0] == 0xfe.toByte() && (b[1].toInt() and 0xC0) == 0x80) return true // fe80::
        if ((b[0].toInt() and 0xFE) == 0xFC) return true // fc00::/7 unique-local
        if (b[0] == 0xff.toByte()) return true // multicast
        return false
    }

    fun readLink(rawUrl: String): String {
        val u = rawUrl.trim()
        if (u.isEmpty()) return "error: no url"
        if (!(u.startsWith("http://") || u.startsWith("https://")))
            return "error: only http(s) links can be read"
        val host = try { java.net.URI(u).host?.lowercase() ?: "" } catch (e: Exception) { "" }
        if (host.isEmpty()) return "error: invalid url"
        // P1-2: name-level fast path (localhost, .local/.internal mDNS names).
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal"))
            return "error: local addresses cannot be read"
        // P1-2: resolve the host and refuse if ANY resolved address is private.
        // This catches decimal/hex/octal-encoded private IPs too — they all
        // come back as real addresses. The resolved answer is then pinned onto
        // the connection, so a rebinding DNS server cannot swap it in mid-call.
        val addrs = try { java.net.InetAddress.getAllByName(host).toList() }
            catch (e: Exception) { return "error: could not resolve the host" }
        if (addrs.isEmpty()) return "error: could not resolve the host"
        if (addrs.any { isPrivateInet(it) })
            return "error: local addresses cannot be read"
        return try {
            val pinned = object : okhttp3.Dns {
                override fun lookup(h: String): List<java.net.InetAddress> =
                    if (h.equals(host, ignoreCase = true)) addrs else okhttp3.Dns.SYSTEM.lookup(h)
            }
            val client = ChatClient.sharedClient().newBuilder()
                .followRedirects(false) // a redirect must never land on a private host
                .dns(pinned)
                .build()
            val req = okhttp3.Request.Builder().url(u)
                .header("User-Agent", "LightChat/" + BuildInfo.VERSION_NAME)
                .header("Accept", "text/html,application/xhtml+xml,text/plain").get().build()
            val call = client.newCall(req)
            call.timeout().timeout(15000, TimeUnit.MILLISECONDS)
            val r = call.execute()
            r.use { resp ->
                if (resp.code != 200) return "HTTP " + resp.code + " — could not read the page"
                val body = resp.body?.string() ?: return "error: empty page"
                var text = if (body.length > 512 * 1024) body.substring(0, 512 * 1024) else body
                if ((resp.header("Content-Type") ?: "").contains("html")) text = stripHtml(text)
                text = WS.matcher(text.trim()).replaceAll(" ")
                if (text.isEmpty()) return "error: the page has no readable text (it may need JavaScript)"
                if (text.length > LINK_CHARS) text.substring(0, LINK_CHARS) + " […] text truncated" else text
            }
        } catch (e: Exception) {
            "error: could not fetch the page (" + (e.message ?: e.javaClass.simpleName) + ")"
        }
    }

    fun stripHtml(html: String): String {
        var t = TAG.matcher(html).replaceAll(" ")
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
            else String.format(Locale.US, "%.10g", v).trimEnd('0').trimEnd('.')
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
