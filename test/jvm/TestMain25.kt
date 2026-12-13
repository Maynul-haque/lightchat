package bd.desertfox.lightchat

import org.json.JSONArray
import org.json.JSONObject
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress

/** DeepThink (v1.3.16 task): reasoning pieces stream into thinking, never the
 *  answer; no reasoning field means an empty card; thinking never rides back
 *  as history; the toggle drives the request fields and the temperature skip. */
object TestMain25 {
    var pass = 0
    var fail = 0
    fun check(ok: Boolean, label: String) {
        if (ok) pass++ else fail++
        println((if (ok) "  ok  " else "FAIL  ") + label)
    }

    /** One SSE fixture served on a local port; records the request bodies. */
    class SseServer(val events: List<String>, val path: String) {
        val bodies = ArrayList<String>()
        lateinit var server: HttpServer
        var port = 0
        fun start() {
            server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            port = server.address.port
            val srv = this
            server.createContext(path) { ex ->
                synchronized(srv.bodies) {
                    srv.bodies.add(String(ex.requestBody.readAllBytes()))
                }
                val body = (events.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n")
                    .toByteArray(Charsets.UTF_8)
                ex.responseHeaders.add("Content-Type", "text/event-stream")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()
        }
        fun stop() { server.stop(0) }
    }

    fun runStream(sv: SseServer, deepThink: Boolean, agentMode: String = "",
                  history: List<Msg> = listOf(Msg("user", "hi", 1L))): Triple<String, String, String> {
        val p = Provider("tp", "TestProv", "http://127.0.0.1:" + sv.port + "/v1",
            "test-key", agentMode = agentMode)
        val flag = StopFlag()
        val ans = StringBuilder()
        val think = StringBuilder()
        var done: Pair<String, Int>? = null
        var err = ""
        ChatClient.streamChat(p, "test-model", "", history, flag,
            onDelta = { ans.append(it) },
            deepThink = deepThink,
            onThinking = { think.append(it) },
            onDone = { full, t -> done = full to t },
            onError = { m, _ -> err = m })
        check(err.isEmpty(), "no error (got: $err)")
        check(done != null, "stream completed")
        return Triple(think.toString(), ans.toString(), done?.first ?: "")
    }

    fun run() {
        // (a) chat-completions SSE: reasoning_content first, then reasoning —
        // accumulate into thinking, NEVER into the answer.
        val chatEv = listOf(
            "{\"choices\":[{\"delta\":{\"reasoning_content\":\"Let me think. \"}}]}",
            "{\"choices\":[{\"delta\":{\"reasoning\":\"Carefully. \"}}]}",
            "{\"choices\":[{\"delta\":{\"content\":\"Hello\"}}]}",
            "{\"choices\":[{\"delta\":{\"content\":\"!\"}}]}")
        SseServer(chatEv, "/v1/chat/completions").let { sv ->
            sv.start()
            val (think, ans, _) = runStream(sv, deepThink = true)
            check(think == "Let me think. Carefully. ", "chat SSE thinking accumulated: '$think'")
            check(ans == "Hello!", "chat SSE answer untouched by thinking: '$ans'")
            val b = synchronized(sv.bodies) { sv.bodies.first() }
            check(JSONObject(b).optString("reasoning_effort") == "medium",
                "chat request carried reasoning_effort=medium")
            check(!b.contains("\"temperature\""), "DeepThink skips temperature")
            sv.stop()
        }

        // (a2) same stream with the toggle OFF: no reasoning field is sent and
        // no thinking is surfaced — today's behaviour, byte for byte.
        SseServer(chatEv, "/v1/chat/completions").let { sv ->
            sv.start()
            val (think, ans, _) = runStream(sv, deepThink = false)
            check(think.isEmpty(), "toggle OFF: no thinking surfaced")
            check(ans == "Hello!", "toggle OFF: answer streams as before")
            val b = synchronized(sv.bodies) { sv.bodies.first() }
            check(!b.contains("reasoning_effort"), "toggle OFF: no reasoning_effort in the request")
            sv.stop()
        }

        // (b) Responses API SSE: summary delta + part-added accumulate.
        val respEv = listOf(
            "{\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"Step one. \"}",
            "{\"type\":\"response.reasoning_summary_part.added\",\"part\":{\"type\":\"summary_text\",\"text\":\"Step two. \"}}",
            "{\"type\":\"response.output_text.delta\",\"delta\":\"Answer!\"}",
            "{\"type\":\"response.completed\",\"response\":{\"usage\":{\"total_tokens\":42}}}")
        SseServer(respEv, "/v1/responses").let { sv ->
            sv.start()
            val (think, ans, _) = runStream(sv, deepThink = true, agentMode = "codex")
            check(think == "Step one. Step two. ", "Responses SSE thinking accumulated: '$think'")
            check(ans == "Answer!", "Responses SSE answer untouched: '$ans'")
            val b = synchronized(sv.bodies) { sv.bodies.first() }
            val r = b.let { JSONObject(it).optJSONObject("reasoning") }
            check(r != null && r!!.optString("effort") == "medium" && r.optString("summary") == "auto",
                "Responses request carried reasoning {effort, summary}")
            sv.stop()
        }

        // (c) no reasoning field anywhere: empty thinking, normal answer.
        SseServer(listOf(
            "{\"choices\":[{\"delta\":{\"content\":\"Plain\"}}]}",
            "{\"choices\":[{\"delta\":{\"content\":\" answer\"}}]}"),
            "/v1/chat/completions").let { sv ->
            sv.start()
            val (think, ans, _) = runStream(sv, deepThink = true)
            check(think.isEmpty(), "no reasoning field: thinking stays empty")
            check(ans == "Plain answer", "no reasoning field: answer normal")
            sv.stop()
        }

        // (d) Msg JSON round-trip with thinking; old JSON without it loads "".
        val m1 = Msg("assistant", "the answer", 7L)
        m1.thinking = "the thinking"
        val back = Msg.from(m1.toJson())
        check(back.thinking == "the thinking" && back.content == "the answer",
            "Msg round-trip keeps thinking")
        val old = Msg.from(JSONObject("{\"role\":\"assistant\",\"content\":\"a\",\"ts\":1}"))
        check(old.thinking == "", "old JSON without thinking loads as empty")

        // (e) historyJson never sends thinking back as history.
        val h = listOf(Msg("user", "question", 1L), m1)
        val hj = ChatClient.historyJson("", h).toString()
        check(!hj.contains("the thinking"), "historyJson excludes thinking")
        check(hj.contains("the answer"), "historyJson still sends content")

        // (f) ModelParams skips temperature when DeepThink is on.
        val p7 = ModelParams.Params(0.7, 100)
        val b1 = JSONObject(); ModelParams.apply(b1, p7, false, skipTemperature = true)
        check(!b1.has("temperature") && b1.optInt("max_tokens") == 100,
            "skipTemperature drops only temperature")
        val b2 = JSONObject(); ModelParams.apply(b2, p7, false, skipTemperature = false)
        check(b2.optDouble("temperature") == 0.7, "skipTemperature=false keeps temperature")

        // (g) the 400 classifier.
        check(Thinking.looksUnsupported("Unknown field: reasoning_effort"), "classifier: unknown field")
        check(Thinking.looksUnsupported("{\"error\":\"reasoning is not supported\"}"), "classifier: not supported")
        check(!Thinking.looksUnsupported("rate limit exceeded"), "classifier: plain 400 stays an error")
        check(Thinking.pieceFromDelta(
            JSONObject("{\"delta\":{\"reasoning\":{\"deep\":true}}}")).isEmpty(),
            "reasoning-as-JSON-object ignored (string values only)")

        // (h) ResponsesApi.reasoningDeltaOf / summaryText units.
        check(ResponsesApi.reasoningDeltaOf(
            JSONObject("{\"type\":\"response.output_text.delta\",\"delta\":\"x\"}")).isEmpty(),
            "reasoningDeltaOf: answer event is not thinking")
        check(ResponsesApi.reasoningDeltaOf(
            JSONObject("{\"type\":\"response.reasoning_summary_text.delta\",\"delta\":\"t\"}")) == "t",
            "reasoningDeltaOf: summary delta text")
        check(ResponsesApi.summaryText(JSONObject("{\"output\":[" +
            "{\"type\":\"reasoning\",\"summary\":[{\"type\":\"summary_text\",\"text\":\"S\"}]}," +
            "{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"A\"}]}]}")) == "S",
            "summaryText reads reasoning output items only")

        println("TestMain25: $pass passed, $fail failed")
        // Item 5: a FAILing suite must fail CI, not just print it.
        if (fail > 0) kotlin.system.exitProcess(1)
    }

    @JvmStatic
    fun main(args: Array<String>) { run() }
}
