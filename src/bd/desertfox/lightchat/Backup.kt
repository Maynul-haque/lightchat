package bd.desertfox.lightchat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** v1.0.0: full backup in one JSON file — providers, settings, stats, chats.
 *  Export writes a single document; restore replaces the store files and
 *  reloads, so the phone can be set up from a backup in one tap. */
object Backup {
    const val VERSION = 1

    private fun read(ctx: Context, name: String): String =
        try { File(ctx.filesDir, name).readText() } catch (e: Exception) { "" }

    private fun write(ctx: Context, name: String, text: String) {
        File(ctx.filesDir, name).writeText(text)
    }

    fun build(ctx: Context): String {
        val cfg = try { JSONObject(read(ctx, "config.json")) } catch (e: Exception) { JSONObject() }
        val chats = try { JSONArray(read(ctx, "chats.json")) } catch (e: Exception) { JSONArray() }
        return JSONObject()
            .put("app", "LightChat")
            .put("backupVersion", VERSION)
            .put("exportedAt", System.currentTimeMillis())
            .put("config", cfg)
            .put("chats", chats)
            .toString()
    }

    /** Restores config (providers + settings + stats) and chats. Returns a
     *  summary line, or null when the file is not a LightChat backup. */
    fun restore(ctx: Context, text: String): String? {
        if (text.isBlank()) return null
        val j = try { JSONObject(text) } catch (e: Exception) { return null }
        if (j.optString("app") != "LightChat") return null
        val cfg = j.optJSONObject("config") ?: return null
        Store.saveNow()
        write(ctx, "config.json", cfg.toString())
        val chats = j.optJSONArray("chats")
        if (chats != null) write(ctx, "chats.json", chats.toString())
        else write(ctx, "chats.json", "[]")
        Store.reload(ctx)
        Store.saveNow()
        val n = try { cfg.optJSONArray("providers")?.length() ?: 0 } catch (e: Exception) { 0 }
        val c = try { chats?.length() ?: 0 } catch (e: Exception) { 0 }
        return "Restored $n providers, $c chats"
    }
}
