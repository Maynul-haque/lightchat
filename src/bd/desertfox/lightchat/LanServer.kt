package bd.desertfox.lightchat

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.InetAddress
import java.security.MessageDigest
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** v0.9.0: the decoded FreeLLMAPI "LAN server" idea, reimplemented as our
 *  own free feature. While it runs, any OpenAI- or Anthropic-shaped client on
 *  the same Wi-Fi can call this phone as its API endpoint, and every request
 *  is served through the auto-routing chain (all enabled keyed providers,
 *  cooldowns, failover and quota checks included). Raw ServerSocket, no extra
 *  dependency. Wishlist item 8 (v1.3.0): HTTPS with a self-signed cert
 *  (TlsKit), per-client access keys and a real Anthropic SSE stream. It runs
 *  while the app process is alive. */
object LanServer {
    var port = 3001
    private var server: ServerSocket? = null
    private val running = AtomicBoolean(false)
    /** Wishlist item 8: true while the live listener is TLS (the setting can
     *  say on while a fallback started plain HTTP). */
    private var activeTls = false
    fun activeTls(): Boolean = activeTls

    /** P0-3: why the last start() refused to run (TLS failure); shown on the
     *  Server screen. Null when the last start succeeded. */
    @Volatile var lastError: String? = null

    /** P0-4: at most 8 worker threads and 16 queued connections; a reject
     *  closes the socket instead of growing without bound. */
    private val pool = ThreadPoolExecutor(4, 8, 30L, TimeUnit.SECONDS,
        ArrayBlockingQueue(16), { r -> Thread(r, "lan-pool").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy())

    fun isRunning(): Boolean = running.get()

    fun start() {
        if (running.get()) return
        // P0-4: the server must never run without an access key. Generate a
        // random one on first enable (never logged); the Server screen shows it.
        if (Store.settings.unifiedKey.isBlank()) {
            Store.settings.unifiedKey =
                "lc-" + UUID.randomUUID().toString().replace("-", "").substring(0, 24)
            Store.save()
            Store.log("lan server access key generated")
        }
        try {
            val addr = InetAddress.getByName("0.0.0.0")
            // Wishlist item 8: HTTPS (self-signed) when enabled.
            // P0-3: a failed TLS socket must NOT silently become a plain HTTP
            // listener — the server stays stopped and the Server screen shows
            // the error. Any future fallback needs an explicit user choice.
            if (Store.settings.serverTls) {
                val tlsSock = try {
                    TlsKit.sslContext()?.serverSocketFactory
                        ?.createServerSocket(port, 32, addr)?.also { activeTls = true }
                } catch (e: Exception) {
                    Store.log("tls socket failed: " + (e.message ?: e.javaClass.simpleName))
                    null
                }
                if (tlsSock == null) {
                    lastError = "TLS failed \u2014 server stopped (HTTPS is on)"
                    Store.log("lan server NOT started: TLS failed, no plain-HTTP fallback (P0-3)")
                    return
                }
                server = tlsSock
            } else {
                activeTls = false
                server = ServerSocket(port, 32, addr)
            }
            val ss = server ?: return
            lastError = null
            running.set(true)
            Thread {
                while (running.get()) {
                    val s = try { ss.accept() } catch (e: Exception) { null } ?: continue
                    try { pool.execute { handle(s) } }
                    catch (e: RejectedExecutionException) {
                        note(s.inetAddress?.hostAddress ?: "?", "busy — connection dropped")
                        try { s.close() } catch (e2: Exception) {}
                    }
                }
            }.apply { isDaemon = true; name = "lan-server" }.start()
            Store.log("lan server started on port " + port + if (activeTls) " (https)" else " (http)")
        } catch (e: Exception) {
            running.set(false)
            Store.log("lan server start failed: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    fun stop() {
        running.set(false)
        activeTls = false
        try { server?.close() } catch (e: Exception) {}
        server = null
        Store.log("lan server stopped")
    }

    /** First non-loopback IPv4 address, for the Settings display line. */
    fun lanIp(): String {
        return try {
            java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())
                .flatMap { java.util.Collections.list(it.inetAddresses) }
                .firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress }
                ?.hostAddress ?: "127.0.0.1"
        } catch (e: Exception) { "127.0.0.1" }
    }

    /** Last few requests served, newest first — the Server screen shows these. */
    private val recent = ArrayList<String>()
    fun recent(): List<String> = synchronized(recent) { ArrayList(recent) }
    fun note(what: String, outcome: String) {
        val line = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date()) + "  " + what + "  " + outcome
        synchronized(recent) {
            recent.add(0, line)
            while (recent.size > 8) recent.removeAt(recent.size - 1)
        }
    }

    /** P0-4: per-IP sliding-window limiter — 120 requests per minute, then 429. */
    private val hits = HashMap<String, Pair<Long, Int>>()
    private fun rateLimited(ip: String): Boolean {
        val now = System.currentTimeMillis()
        synchronized(hits) {
            if (hits.size > 512) hits.clear() // hard memory bound
            val w = hits[ip]
            if (w == null || now - w.first > 60_000) { hits[ip] = now to 1; return false }
            val c = w.second + 1
            hits[ip] = w.first to c
            return c > 120
        }
    }

    /** Reads one CRLF/LF line straight off the raw stream — no BufferedReader,
     *  so nothing past the header block is ever consumed. */
    private fun readLineRaw(inp: InputStream): String? {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val b = inp.read()
            if (b < 0) return if (out.size() == 0) null else out.toString("UTF-8")
            if (b == 10) break
            if (b != 13) out.write(b)
            if (out.size() > 16_384) throw IllegalStateException("header line too large")
        }
        return out.toString("UTF-8")
    }

    /** P0-4: the body is bytes on the wire — read exactly Content-Length bytes
     *  and decode UTF-8 once. The old CharArray read truncated Bengali and any
     *  multi-byte text. */
    private fun readBody(inp: InputStream, len: Int): String {
        val raw = ByteArray(len)
        var read = 0
        while (read < len) {
            val r = inp.read(raw, read, len - read)
            if (r < 0) break
            read += r
        }
        return String(raw, 0, read, Charsets.UTF_8)
    }

    /** Wishlist item 8: the auth check. Accepts the unified key or any
     *  enabled per-client key, as "Bearer <key>" or the bare key; compares in
     *  constant time. Returns the key's display name for the request log, or
     *  null when nothing matches. */
    fun matchKey(auth: String): String? {
        val raw = auth.removePrefix("Bearer ").trim()
        if (raw.isEmpty()) return null
        val uk = Store.settings.unifiedKey
        if (uk.isNotEmpty() && MessageDigest.isEqual(raw.toByteArray(), uk.toByteArray()))
            return "unified"
        // ServerActivity edits this list on the UI thread while worker
        // threads read it — iterate a snapshot so a concurrent edit can't
        // throw mid-loop.
        val keys = try { Store.settings.clientKeys.toList() } catch (e: Exception) { emptyList() }
        for (k in keys) {
            if (!k.enabled || k.key.isBlank()) continue
            if (MessageDigest.isEqual(raw.toByteArray(), k.key.toByteArray()))
                return k.name.ifBlank { k.id }
        }
        return null
    }

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 180_000
            val ip = s.inetAddress?.hostAddress ?: "?"
            if (rateLimited(ip)) {
                note(ip, "rate limited")
                reply(s, 429, "{\"error\":{\"message\":\"too many requests\"}}")
                return
            }
            val inp = s.getInputStream()
            val first = readLineRaw(inp) ?: return
            val parts = first.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            var path = parts[1].substringBefore("?")
            var contentLength = -1
            var auth = ""
            var expectContinue = false
            while (true) {
                val h = readLineRaw(inp) ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", true))
                    contentLength = h.substringAfter(":").trim().toIntOrNull() ?: -1
                if (h.startsWith("Authorization:", true))
                    auth = h.substringAfter(":").trim()
                if (h.startsWith("Expect:", true) && h.contains("100-continue", true))
                    expectContinue = true
            }
            // P0-4: body caps — 1 MB for chat completions, 256 KB for Anthropic.
            val maxBody = when {
                path.startsWith("/v1/chat") -> 1_048_576
                path.startsWith("/v1/messages") -> 262_144
                else -> 65_536
            }
            if (contentLength > maxBody) {
                note(path, "body too large")
                reply(s, 413, "{\"error\":{\"message\":\"request body too large\"}}")
                return
            }
            if (contentLength <= 0 && method == "POST") {
                note(path, "no content length")
                reply(s, 411, "{\"error\":{\"message\":\"Content-Length required\"}}")
                return
            }
            if (expectContinue && contentLength in 1..maxBody) {
                s.getOutputStream().write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
                s.getOutputStream().flush()
            }
            val body = if (contentLength > 0) readBody(inp, contentLength) else ""
            // P0-4: /v1 is auth-required, always. A blank key is never a free pass.
            // Wishlist item 8: the unified key or any enabled per-client key
            // works; the request log shows which key served the call.
            val uk = Store.settings.unifiedKey
            if (path.startsWith("/v1")) {
                if (uk.isBlank() && Store.settings.clientKeys.isEmpty()) {
                    note(path, "no access key")
                    reply(s, 503, "{\"error\":{\"message\":\"server access key not set\"}}")
                    return
                }
            }
            val who = matchKey(auth)
            if (path.startsWith("/v1") && who == null) {
                note(path, "unauthorized")
                reply(s, 401, "{\"error\":{\"message\":\"invalid api key\"}}")
                return
            }
            when {
                method == "GET" && path == "/v1/models" -> { note(path, "ok"); reply(s, 200, modelsJson()) }
                method == "POST" && path == "/v1/chat/completions" -> chat(s, body, who ?: "")
                method == "POST" && path == "/v1/messages" -> anthropic(s, body, who ?: "")
                method == "GET" && path == "/" ->
                    reply(s, 200, "{\"service\":\"LightChat LAN server\",\"endpoints\":[\"/v1/models\",\"/v1/chat/completions\",\"/v1/messages\"]}")
                else -> reply(s, 404, "{\"error\":{\"message\":\"not found\"}}")
            }
        } catch (e: Exception) {
            Store.log("lan handle: " + (e.message ?: e.javaClass.simpleName))
        } finally {
            try { s.close() } catch (e: Exception) {}
        }
    }

    /** OpenAI-shaped chat completion. model "providerId/model" pins the chain
     *  start; anything else routes from the default provider. */
    private fun chat(s: Socket, body: String, who: String) {
        val j = try { JSONObject(body) } catch (e: Exception) {
            reply(s, 400, "{\"error\":{\"message\":\"bad json\"}}"); return
        }
        val primary = pickPrimary(j.optString("model"))
            ?: run { reply(s, 500, "{\"error\":{\"message\":\"no provider configured\"}}"); return }
        val model = pickModel(j.optString("model"), primary)
        val msgs = openAiMessages(j)
        val system = systemOf(j)
        if (j.optBoolean("stream", false)) {
            val out = s.getOutputStream()
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n" +
                "Cache-Control: no-cache\r\nConnection: close\r\n\r\n").toByteArray())
            out.flush()
            val id = "chatcmpl-" + UUID.randomUUID().toString().substring(0, 8)
            val flag = StopFlag()
            ChatClient.streamAuto(primary, model, Store.settings.autoFailover, system, msgs, flag,
                onDelta = { d ->
                    val chunk = JSONObject()
                        .put("id", id).put("object", "chat.completion.chunk")
                        .put("choices", JSONArray().put(
                            JSONObject().put("delta", JSONObject().put("content", d))))
                    try { out.write(("data: " + chunk + "\n\n").toByteArray()); out.flush() }
                    catch (e: Exception) { flag.stop.set(true) }
                },
                onSwitch = {},
                onDone = { _, _ ->
                    note("/v1/chat/completions", "ok · " + model + " · " + who)
                    try { out.write("data: [DONE]\n\n".toByteArray()); out.flush() } catch (e: Exception) {}
                },
                onError = { m, _ ->
                    note("/v1/chat/completions", "fail · " + m.take(60))
                    try {
                        out.write(("data: " + JSONObject().put("error", m) + "\n\n").toByteArray())
                        out.write("data: [DONE]\n\n".toByteArray()); out.flush()
                    } catch (e: Exception) {}
                })
        } else {
            val (full, err) = ChatClient.complete(primary, model, system, msgs)
            if (full.isEmpty()) {
                note("/v1/chat/completions", "fail · " + err.take(60))
                reply(s, 502, "{\"error\":{\"message\":" + JSONObject.quote(err) + "}}")
                return
            }
            note("/v1/chat/completions", "ok · " + model + " · " + who)
            val out = JSONObject()
                .put("id", "chatcmpl-" + UUID.randomUUID().toString().substring(0, 8))
                .put("object", "chat.completion")
                .put("model", j.optString("model"))
                .put("choices", JSONArray().put(JSONObject()
                    .put("message", JSONObject().put("role", "assistant").put("content", full))
                    .put("finish_reason", "stop")))
                .put("usage", JSONObject()
                    .put("prompt_tokens", msgs.sumOf { it.content.length / 4 })
                    .put("completion_tokens", full.length / 4))
            reply(s, 200, out.toString())
        }
    }

    /** Anthropic-shaped message. Wishlist item 8: stream=true gets a real
     *  Anthropic SSE stream (message_start → content_block_delta… →
     *  message_stop) fed straight from the routed provider's stream;
     *  stream=false keeps the full-content response in one shot. */
    private fun anthropic(s: Socket, body: String, who: String) {
        val j = try { JSONObject(body) } catch (e: Exception) {
            reply(s, 400, "{\"type\":\"error\",\"error\":{\"message\":\"bad json\"}}"); return
        }
        val primary = pickPrimary(j.optString("model"))
            ?: run { reply(s, 500, "{\"type\":\"error\",\"error\":{\"message\":\"no provider configured\"}}"); return }
        val model = pickModel(j.optString("model"), primary)
        val msgs = ArrayList<Msg>()
        val ja = j.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until ja.length()) {
            val m = ja.getJSONObject(i)
            msgs.add(Msg(m.optString("role", "user"), textOf(m), 0L))
        }
        val system = j.optString("system", Store.settings.systemPrompt)
        if (j.optBoolean("stream", false)) {
            val out = s.getOutputStream()
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n" +
                "Cache-Control: no-cache\r\nConnection: close\r\n\r\n").toByteArray())
            out.flush()
            val id = "msg_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
            val flag = StopFlag()
            var chars = 0L
            fun send(event: String, data: JSONObject) {
                try {
                    out.write(("event: " + event + "\ndata: " + data + "\n\n").toByteArray())
                    out.flush()
                } catch (e: Exception) { flag.stop.set(true) }
            }
            send("message_start", JSONObject()
                .put("type", "message_start")
                .put("message", JSONObject()
                    .put("id", id).put("type", "message").put("role", "assistant")
                    .put("model", j.optString("model"))
                    .put("content", JSONArray())
                    .put("usage", JSONObject()
                        .put("input_tokens", msgs.sumOf { it.content.length / 4 })
                        .put("output_tokens", 0))))
            send("content_block_start", JSONObject()
                .put("type", "content_block_start").put("index", 0)
                .put("content_block", JSONObject().put("type", "text").put("text", "")))
            ChatClient.streamAuto(primary, model, Store.settings.autoFailover, system, msgs, flag,
                onDelta = { d ->
                    chars += d.length
                    send("content_block_delta", JSONObject()
                        .put("type", "content_block_delta").put("index", 0)
                        .put("delta", JSONObject().put("type", "text_delta").put("text", d)))
                },
                onSwitch = {},
                onDone = { _, _ ->
                    note("/v1/messages", "ok · " + model + " · " + who)
                    send("content_block_stop", JSONObject()
                        .put("type", "content_block_stop").put("index", 0))
                    send("message_delta", JSONObject()
                        .put("type", "message_delta")
                        .put("delta", JSONObject().put("stop_reason", "end_turn"))
                        .put("usage", JSONObject().put("output_tokens", chars / 4)))
                    send("message_stop", JSONObject().put("type", "message_stop"))
                },
                onError = { m, _ ->
                    note("/v1/messages", "fail · " + m.take(60))
                    send("error", JSONObject().put("type", "error")
                        .put("error", JSONObject().put("type", "api_error").put("message", m)))
                    send("message_stop", JSONObject().put("type", "message_stop"))
                })
            return
        }
        val (full, err) = ChatClient.complete(primary, model, system, msgs)
        if (full.isEmpty()) {
            note("/v1/messages", "fail · " + err.take(60))
            reply(s, 502, "{\"type\":\"error\",\"error\":{\"message\":" + JSONObject.quote(err) + "}}")
            return
        }
        note("/v1/messages", "ok · " + model + " · " + who)
        val out = JSONObject()
            .put("id", "msg_" + UUID.randomUUID().toString().substring(0, 8))
            .put("type", "message")
            .put("role", "assistant")
            .put("model", j.optString("model"))
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", full)))
            .put("stop_reason", "end_turn")
            .put("usage", JSONObject()
                .put("input_tokens", msgs.sumOf { it.content.length / 4 })
                .put("output_tokens", full.length / 4))
        reply(s, 200, out.toString())
    }

    private fun pickPrimary(model: String): Provider? {
        val slash = model.indexOf('/')
        if (slash > 0) Store.provider(model.substring(0, slash))?.let { return it }
        return Store.defaultProvider()
    }

    private fun pickModel(model: String, primary: Provider): String {
        val slash = model.indexOf('/')
        if (slash > 0 && Store.provider(model.substring(0, slash)) != null)
            return model.substring(slash + 1)
        return if (model.isNotEmpty()) model else primary.models.firstOrNull() ?: ""
    }

    private fun systemOf(j: JSONObject): String {
        val msgs = j.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until msgs.length()) {
            val m = msgs.getJSONObject(i)
            if (m.optString("role") == "system") return textOf(m)
        }
        return Store.settings.systemPrompt
    }

    private fun openAiMessages(j: JSONObject): List<Msg> {
        val msgs = ArrayList<Msg>()
        val ja = j.optJSONArray("messages") ?: JSONArray()
        for (i in 0 until ja.length()) {
            val m = ja.getJSONObject(i)
            val role = m.optString("role", "user")
            if (role == "system") continue
            msgs.add(Msg(role, textOf(m), 0L))
        }
        return msgs
    }

    /** content is a string or the OpenAI parts array; only text is kept. */
    private fun textOf(m: JSONObject): String {
        val c = m.opt("content") ?: return ""
        if (c is JSONArray) {
            val sb = StringBuilder()
            for (k in 0 until c.length()) sb.append(c.optJSONObject(k)?.optString("text") ?: "")
            return sb.toString()
        }
        return c.toString()
    }

    private fun modelsJson(): String {
        val data = JSONArray()
        for (p in Store.providers) {
            if (!p.enabled || p.models.isEmpty()) continue
            for (m in p.models)
                data.put(JSONObject().put("id", p.id + "/" + m)
                    .put("object", "model").put("owned_by", p.name))
        }
        return JSONObject().put("object", "list").put("data", data).toString()
    }

    private fun reply(s: Socket, code: Int, body: String) {
        val b = body.toByteArray()
        val head = "HTTP/1.1 $code ${if (code == 200) "OK" else "Error"}\r\n" +
            "Content-Type: application/json\r\nContent-Length: ${b.size}\r\n" +
            "Connection: close\r\n\r\n"
        s.getOutputStream().write(head.toByteArray() + b)
        s.getOutputStream().flush()
    }
}
