package bd.desertfox.lightchat

import org.json.JSONArray
import org.json.JSONObject

/**
 * v1.2.7 item 24: the OpenAI Responses API (/v1/responses). A provider whose
 * agentMode is "codex" speaks this dialect — xingchiapi disabled
 * /v1/chat/completions (400: "本站已停用 /v1/chat/completions 接口，请改用
 * /v1/responses（Responses API），例如 Codex CLI") and only accepts the
 * Responses API that Codex CLI uses. Everything else (opencode,
 * claude-code, no agent mode) stays on /chat/completions.
 *
 * Shape: the chat-completions system message becomes the separate
 * `instructions` field; user/assistant messages become input items whose
 * content is typed blocks (input_text / output_text / input_image); the
 * stream is typed events (response.output_text.delta, response.completed,
 * response.failed) instead of choices deltas.
 */
object ResponsesApi {

    /** True when this provider's chat requests go to /responses. */
    fun uses(p: Provider): Boolean = p.agentMode == "codex"

    private fun inputText(s: String): JSONObject =
        JSONObject().put("type", "input_text").put("text", s)

    private fun outputText(s: String): JSONObject =
        JSONObject().put("type", "output_text").put("text", s)

    /** Chat-completions content (plain string, or the parts array
     *  Attachments.buildContent builds) → Responses content blocks. */
    private fun contentBlocks(c: Any?, assistant: Boolean): JSONArray {
        val out = JSONArray()
        if (c is String) {
            if (c.isNotBlank()) out.put(if (assistant) outputText(c) else inputText(c))
        } else if (c is JSONArray) {
            for (i in 0 until c.length()) {
                val part = c.optJSONObject(i) ?: continue
                when (part.optString("type")) {
                    "text" -> {
                        val s = part.optString("text")
                        if (s.isNotBlank()) out.put(inputText(s))
                    }
                    "image_url" -> {
                        val url = part.optJSONObject("image_url")?.optString("url")
                            ?.takeIf { it.isNotEmpty() } ?: part.optString("image_url")
                        if (url.isNotEmpty())
                            out.put(JSONObject().put("type", "input_image").put("image_url", url))
                    }
                }
            }
        }
        return out
    }

    /** Chat-completions messages (as historyJson builds them, tail included)
     *  → a Responses API request body. */
    fun buildBody(model: String, messages: JSONArray): JSONObject {
        val ins = StringBuilder()
        val input = JSONArray()
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            val role = m.optString("role")
            when {
                role == "system" -> ins.append(m.optString("content"))
                // chat-completions tool results (the tool loop's tail) become
                // plain user input items; a tool_calls assistant shell with no
                // text carries nothing the Responses API can express, so skip.
                role == "tool" -> {
                    val s = m.optString("content")
                    if (s.isNotBlank())
                        input.put(JSONObject().put("role", "user")
                            .put("content", JSONArray().put(inputText("[Tool result] " + s))))
                }
                else -> {
                    val blocks = contentBlocks(m.opt("content"), role == "assistant")
                    if (blocks.length() > 0)
                        input.put(JSONObject().put("role", role).put("content", blocks))
                }
            }
        }
        return JSONObject()
            .put("model", model)
            .put("instructions", ins.toString())
            .put("input", input)
            .put("stream", true)
            .put("store", false)
    }

    /** Text delta from a streaming event, or "" when the event carries none. */
    fun deltaOf(j: JSONObject): String =
        if (j.optString("type") == "response.output_text.delta") j.optString("delta") else ""

    /** Error message from a failure event (response.failed / error), or null
     *  when the event is not a failure. */
    fun failMsg(j: JSONObject): String? = when (j.optString("type")) {
        "response.failed" ->
            j.optJSONObject("response")?.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotEmpty() } ?: "model failed"
        "error" -> j.optString("message").takeIf { it.isNotEmpty() } ?: "error"
        else -> null
    }

    /** Full text of a completed response object (stream tail or the
     *  non-streaming body) — the safety net when no delta ever arrived. */
    fun completedText(j: JSONObject): String {
        val resp = j.optJSONObject("response") ?: j
        val out = StringBuilder()
        val items = resp.optJSONArray("output") ?: return ""
        for (i in 0 until items.length()) {
            val it0 = items.optJSONObject(i) ?: continue
            if (it0.optString("type") != "message") continue
            val parts = it0.optJSONArray("content") ?: continue
            for (k in 0 until parts.length()) {
                val p = parts.optJSONObject(k) ?: continue
                if (p.optString("type") == "output_text") out.append(p.optString("text"))
            }
        }
        return out.toString()
    }
}
