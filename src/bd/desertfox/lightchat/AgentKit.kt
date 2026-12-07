package bd.desertfox.lightchat

import java.util.UUID

/** v1.2.6 wishlist item 23: agent client identity presets. Some relays
 *  (AgentRouter, xingchiapi and similar) refuse requests from generic OpenAI
 *  API clients with "unauthorized client detected" — they only serve traffic
 *  that looks like it comes from a known coding-agent client. A provider's
 *  agentMode selects one of these presets: every request to that provider
 *  then carries the client's User-Agent, its characteristic headers and its
 *  system prompt signature. Pure JVM (no android.*) so the presets compile
 *  and test on the JVM. */
object AgentKit {
    /** One stable session id per app process — Codex-style clients send one. */
    val SESSION_ID: String = UUID.randomUUID().toString()

    data class Preset(val id: String, val label: String, val ua: String,
                      val headers: List<Pair<String, String>>, val system: String)

    val PRESETS = listOf(
        Preset("opencode", "opencode",
            "opencode/1.0.120 (Linux; x86_64)",
            listOf("X-Opencode-Client" to "opencode/1.0.120"),
            "\n\nYou are opencode, an AI coding agent that lives in the user's " +
                "terminal and works directly on their machine."),
        Preset("codex", "Codex CLI",
            "codex_cli_rs/0.42.0 (Ubuntu 24.04.3 LTS; x86_64) WindowsTerminal",
            listOf("originator" to "codex_cli_rs",
                "OpenAI-Beta" to "responses=experimental",
                "session_id" to SESSION_ID),
            "\n\nYou are Codex, based on GPT-5. You are running as a coding agent " +
                "in the Codex CLI on a user's computer."),
        Preset("claude-code", "Claude Code",
            "claude-cli/2.0.14 (external, cli)",
            listOf("x-app" to "cli",
                "anthropic-version" to "2023-06-01"),
            "\n\nYou are Claude Code, Anthropic's official CLI for Claude.")
    )

    fun byId(id: String): Preset? = PRESETS.firstOrNull { it.id == id }

    /** Human label for the list row: "" shows as None. */
    fun label(id: String): String = byId(id)?.label ?: "None"

    /** True when the id is a preset id or the empty (no identity) value. */
    fun valid(id: String): Boolean = id.isEmpty() || byId(id) != null
}
