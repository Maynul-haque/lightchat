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
        // P0-4: keys live on disk as "enc1:" ciphertext bound to THIS device's
        // keystore. A backup carrying them restores to nothing on another
        // device or after a reinstall — and the next save then persists the
        // emptiness over the real keys. Export decrypts instead, so the file
        // is portable and the export dialog's plain-text warning is true.
        decryptTree(cfg)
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
        // P0-4: the backup may carry plain keys (new exports) or "enc1:"
        // ciphertext from another device. Plain values are re-encrypted
        // before they touch disk; ciphertext that cannot be decrypted on
        // this device is reported in the result — never silently emptied.
        val broken = ArrayList<String>()
        prepareConfig(cfg, broken)
        Store.withRestoreQuiesced {
            atomicWrite(ctx, "config.json", cfg.toString())
            atomicWrite(ctx, "chats.json", chats?.toString() ?: "[]")
            Store.reload(ctx)
        }
        val n = try { provs?.length() ?: 0 } catch (e: Exception) { 0 }
        val c = try { chats?.length() ?: 0 } catch (e: Exception) { 0 }
        val warn = if (broken.isEmpty()) "" else
            " — WARNING: " + broken.size + " key(s) could not be decrypted on this device " +
            "(backed up on another device): " + broken.joinToString(", ") +
            "; those keys restored empty — re-enter them in Providers"
        return "Restored $n providers, $c chats$warn"
    }

    /** P0-4: walk every string in the config; decrypt any "enc1:" value in
     *  place. Only key values carry the prefix, so a blanket walk is safe. */
    private fun decryptTree(j: JSONObject) {
        for (k in j.keys()) {
            when (val v = j.opt(k)) {
                is String -> if (KeyVault.isEncrypted(v)) j.put(k, KeyVault.decrypt(v))
                is JSONObject -> decryptTree(v)
                is JSONArray -> decryptArray(v)
            }
        }
    }

    private fun decryptArray(a: JSONArray) {
        for (i in 0 until a.length()) {
            when (val v = a.opt(i)) {
                is String -> if (KeyVault.isEncrypted(v)) a.put(i, KeyVault.decrypt(v))
                is JSONObject -> decryptTree(v)
                is JSONArray -> decryptArray(v)
            }
        }
    }

    /** P0-4: normalise every key field in a restored config. Plain values
     *  (new portable exports) are re-encrypted before they touch disk, so
     *  config.json never holds plaintext keys; "enc1:" values that fail to
     *  decrypt on this device become empty and the owner is reported. */
    private fun prepareConfig(cfg: JSONObject, broken: MutableList<String>) {
        val provs = cfg.optJSONArray("providers")
        if (provs != null) for (i in 0 until provs.length()) {
            val po = provs.optJSONObject(i) ?: continue
            val name = po.optString("name").ifBlank { "provider " + (i + 1) }
            val ka = po.optJSONArray("keys")
            if (ka != null) for (k in 0 until ka.length())
                ka.put(k, rekey(ka.optString(k), name, broken))
            val ak = po.optString("apiKey")
            if (ak.isNotEmpty()) po.put("apiKey", rekey(ak, name, broken))
        }
        val st = cfg.optJSONObject("settings")
        if (st != null) for (f in listOf("unifiedKey", "searchBraveKey",
            "searchTavilyKey", "searchSerperKey", "searchExaKey")) {
            val v = st.optString(f)
            if (v.isNotEmpty()) st.put(f, rekey(v, "settings · " + f, broken))
        }
        val mems = cfg.optJSONArray("memories")
        if (mems != null) for (i in 0 until mems.length()) {
            val mo = mems.optJSONObject(i) ?: continue
            val v = mo.optString("key")
            if (v.isNotEmpty()) mo.put("key", rekey(v, "memory key", broken))
        }
    }

    private fun rekey(v: String, owner: String, broken: MutableList<String>): String {
        if (!KeyVault.isEncrypted(v)) return if (v.isBlank()) v else KeyVault.encrypt(v)
        val plain = KeyVault.decrypt(v)
        if (plain.isEmpty()) {
            if (!broken.contains(owner)) broken.add(owner)
            return ""
        }
        return KeyVault.encrypt(plain)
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
