package bd.desertfox.lightchat

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** v0.9.0: the decoded FreeLLMAPI "LAN server" idea, reimplemented as our
 *  own free feature. While it runs, any OpenAI- or Anthropic-shaped client on
 *  the same Wi-Fi can call this phone as its API endpoint, and every request
 *  is served through the auto-routing chain (all enabled keyed providers,
 *  cooldowns, failover and quota checks included). Plain ServerSocket HTTP,
 *  no extra dependency. It runs while the app process is alive. */
object LanServer {
    var port = 3001
    private var server: ServerSocket? = null
    private val running = AtomicBoolean(false)

    fun isRunning(): Boolean = running.get()

    fun start() {
        if (running.get()) return
        try {
            val ss = ServerSocket(port, 32, InetAddress.getByName("0.0.0.0"))
            server = ss
            running.set(true)
            Thread {
                while (running.get()) {
                    val s = try { ss.accept() } catch (e: Exception) { null } ?: continue
                    Thread { handle(s) }.start()
                }
            }.apply { isDaemon = true; name = "lan-server" }.start()
            Store.log("lan server started on port " + port)
        } catch (e: Exception) {
            running.set(false)
            Store.log("lan server start failed: " + (e.message ?: e.javaClass.simpleName))
        }
    }

    fun stop() {
        running.set(false)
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

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 180_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val first = reader.readLine() ?: return
            val parts = first.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            var path = parts[1].substringBefore("?")
            var contentLength = 0
            var auth = ""
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", true))
                    contentLength = h.substringAfter(":").trim().toIntOrNull() ?: 0
                if (h.startsWith("Authorization:", true))
                    auth = h.substringAfter(":").trim()
            }
            val body = if (contentLength > 0) {
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val r = reader.read(buf, read, contentLength - read)
                    if (r < 0) break
                    read += r
                }
                String(buf, 0, read)
            } else ""
            val uk = Store.settings.unifiedKey
            if (uk.isNotBlank() && path.startsWith("/v1") &&
                auth != "Bearer " + uk && auth != uk) {
                note(path, "unauthorized")
                reply(s, 401, "{\"error\":{\"message\":\"invalid api key\"}}")
                return
            }
            when {
                method == "GET" && path == "/v1/models" -> { note(path, "ok"); reply(s, 200, modelsJson()) }
                method == "POST" && path == "/v1/chat/completions" -> chat(s, body)
                method == "POST" && path == "/v1/messages" -> anthropic(s, body)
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
    private fun chat(s: Socket, body: String) {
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
                    note("/v1/chat/completions", "ok · " + model)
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
            note("/v1/chat/completions", "ok · " + model)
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

    /** Anthropic-shaped message. Non-streaming; the text comes back in the
     *  standard content block. */
    private fun anthropic(s: Socket, body: String) {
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
        val (full, err) = ChatClient.complete(primary, model, system, msgs)
        if (full.isEmpty()) {
            reply(s, 502, "{\"type\":\"error\",\"error\":{\"message\":" + JSONObject.quote(err) + "}}")
            return
        }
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
