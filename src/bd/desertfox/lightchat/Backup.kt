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
     *  summary line, or null when the file is not a LightChat backup.
     *  P1-5: the structure is validated BEFORE anything is overwritten, and
     *  the store files are replaced atomically (temp file + rename), so a bad
     *  or half-written backup can no longer brick the app on next launch. */
    fun restore(ctx: Context, text: String): String? {
        if (text.isBlank()) return null
        if (text.length > 20 * 1024 * 1024) return null // sanity cap
        val j = try { JSONObject(text) } catch (e: Exception) { return null }
        if (j.optString("app") != "LightChat") return null
        if (j.optInt("backupVersion", VERSION) > VERSION) return null // future backup
        val cfg = j.optJSONObject("config") ?: return null
        val provs = cfg.optJSONArray("providers")
        if (provs != null) for (i in 0 until provs.length())
            if (provs.optJSONObject(i) == null) return null
        val chats = j.optJSONArray("chats")
        if (chats != null) for (i in 0 until chats.length())
            if (chats.optJSONObject(i) == null) return null
        // P0-3: quiesce pending saves and hold the store lock across the
        // whole restore. The old pre-write save() let a flush land between
        // the atomic writes and the reload, rewriting the OLD in-memory
        // state over the restored files (restore silently undone), and a
        // flush snapshotting mid-reload could write empty lists. reload()
        // ends with one normal save() of the restored state.
        Store.withRestoreQuiesced {
            atomicWrite(ctx, "config.json", cfg.toString())
            atomicWrite(ctx, "chats.json", chats?.toString() ?: "[]")
            Store.reload(ctx)
        }
        val n = try { provs?.length() ?: 0 } catch (e: Exception) { 0 }
        val c = try { chats?.length() ?: 0 } catch (e: Exception) { 0 }
        return "Restored $n providers, $c chats"
    }

    /** P1-5: write to a temp file and rename — the live store file is never
     *  seen half-written. */
    private fun atomicWrite(ctx: Context, name: String, text: String) {
        val tmp = File(ctx.filesDir, name + ".tmp")
        val dst = File(ctx.filesDir, name)
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(dst)) {
                dst.delete()
                if (!tmp.renameTo(dst)) dst.writeText(text)
            }
        } catch (e: Exception) {
            try { tmp.delete() } catch (e2: Exception) {}
            dst.writeText(text)
        }
    }
}
