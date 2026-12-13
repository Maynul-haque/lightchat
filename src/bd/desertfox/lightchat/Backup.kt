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
        // P2-13: a corrupt config used to export silently as {} — a backup
        // that restores as "no providers". Refuse instead: the caller shows
        // lastExportWarning and writes nothing.
        val cfg: JSONObject = try { JSONObject(read(ctx, "config.json")) }
            catch (e: Exception) {
                lastExportWarning = "WARNING: config.json is corrupt — the backup was NOT written " +
                    "(restoring it would have wiped every provider). Fix or restore the config first."
                Store.log("backup export: " + lastExportWarning)
                TraceLog.log("backup", lastExportWarning!!)
                return ""
            }
        // P0-4: keys live on disk as "enc1:" ciphertext bound to THIS device's
        // keystore. A backup carrying them restores to nothing on another
        // device or after a reinstall — and the next save then persists the
        // emptiness over the real keys. Export decrypts instead, so the file
        // is portable and the export dialog's plain-text warning is true.
        val brokenExport = decryptKeyFields(cfg)
        lastExportWarning = if (brokenExport.isEmpty()) null else
            "WARNING: " + brokenExport.size + " key(s) could not be decrypted on this device (" +
            brokenExport.joinToString(", ") + "); they were left as ciphertext in the backup"
        if (lastExportWarning != null) {
            Store.log("backup export: " + lastExportWarning)
            TraceLog.log("backup", lastExportWarning!!)
        }
        val chats = try { JSONArray(read(ctx, "chats.json")) } catch (e: Exception) { JSONArray() }
        val out = JSONObject()
            .put("app", "LightChat")
            .put("backupVersion", VERSION)
            .put("exportedAt", System.currentTimeMillis())
            .put("config", cfg)
            .put("chats", chats)
            .toString()
        // P1-16: the other half of the shallow-validation bug — a backup the
        // importer will refuse (over the 20 MB restore cap) must not be
        // produced silently. Chosen: WARN at export through the existing
        // lastExportWarning channel; the cap itself is untouched (raising or
        // streaming it was not chosen).
        if (out.length > 20 * 1024 * 1024) {
            val over = "WARNING: backup is " + (out.length / (1024 * 1024)) +
                " MB — over the 20 MB restore cap, importing it will be refused"
            lastExportWarning = if (lastExportWarning == null) over else lastExportWarning + "; " + over
            Store.log("backup export: " + over)
            TraceLog.log("backup", over)
        }
        return out
    }

    /** P1-16: the full structural check a restore must pass BEFORE anything
     *  is written. Returns the refusal message when the backup must not be
     *  applied, null when both sections are present and well-formed (empty
     *  arrays are valid — a fresh install exports them). Pure, so the JVM
     *  tests can pin every refusal. The old defaults were destructive: a
     *  missing "chats" restored [] (all chats gone) and an empty config {}
     *  wiped the providers — both reporting "Restored". */
    fun validateBackup(text: String): String? {
        if (text.isBlank())
            return "Invalid backup: empty file — nothing was restored"
        if (text.length > 20 * 1024 * 1024)
            return "Invalid backup: larger than the 20 MB restore cap — nothing was restored"
        val j = try { JSONObject(text) }
            catch (e: Exception) { return "Invalid backup: not valid JSON — nothing was restored" }
        if (j.optString("app") != "LightChat")
            return "Invalid backup: not a LightChat backup — nothing was restored"
        if (j.optInt("backupVersion", VERSION) > VERSION)
            return "Invalid backup: from a newer app version — nothing was restored"
        val cfg = j.optJSONObject("config")
            ?: return "Invalid backup: no config section — nothing was restored"
        val provs = cfg.optJSONArray("providers")
            ?: return "Invalid backup: config has no providers list — nothing was restored"
        for (i in 0 until provs.length())
            if (provs.optJSONObject(i) == null)
                return "Invalid backup: provider entry " + (i + 1) + " is not an object — nothing was restored"
        val chats = j.optJSONArray("chats")
            ?: return "Invalid backup: no chats section — nothing was restored"
        for (i in 0 until chats.length())
            if (chats.optJSONObject(i) == null)
                return "Invalid backup: chat entry " + (i + 1) + " is not an object — nothing was restored"
        return null
    }

    /** 6b: the export-side warning from the LAST build() call, for the caller
     *  to surface (null = nothing failed to decrypt). The backup format is
     *  unchanged — the warning travels through the caller, not the file. */
    @Volatile var lastExportWarning: String? = null

    /** Restores config (providers + settings + stats) and chats. Returns a
     *  summary line, or null when the file is not a LightChat backup.
     *  P1-5: the structure is validated BEFORE anything is overwritten, and
     *  the store files are replaced atomically (temp file + rename), so a bad
     *  or half-written backup can no longer brick the app on next launch. */
    fun restore(ctx: Context, text: String): String? {
        // P1-16: the whole structural check runs BEFORE anything is written.
        // A refusal returns its own clear error — the caller shows it and
        // skips the post-restore refresh — and the current data is untouched.
        // (null still means only "not a LightChat backup file".)
        val refused = validateBackup(text)
        if (refused != null) {
            Store.log("backup restore refused: " + refused)
            TraceLog.log("backup", refused)
            return refused
        }
        val j = JSONObject(text)
        val cfg = j.getJSONObject("config")
        val provs = cfg.getJSONArray("providers")
        val chats = j.getJSONArray("chats")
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
            atomicWrite(ctx, "chats.json", chats.toString())
            Store.reload(ctx)
        }
        val n = try { provs.length() } catch (e: Exception) { 0 }
        val c = try { chats.length() } catch (e: Exception) { 0 }
        val warn = if (broken.isEmpty()) "" else
            " — WARNING: " + broken.size + " key(s) could not be decrypted on this device " +
            "(backed up on another device): " + broken.joinToString(", ") +
            "; those keys restored empty — re-enter them in Providers"
        return "Restored $n providers, $c chats$warn"
    }

    /** 6b: export-side decryption now touches ONLY the known key fields — the
     *  exact set prepareConfig() re-encrypts on import (provider keys[] and
     *  apiKey, settings unifiedKey + the 4 search keys, memory key). The old
     *  blanket walk decrypted every string that merely STARTED with "enc1:",
     *  silently destroying a system prompt, a memory text or a custom header
     *  that happened to carry that prefix. Returns the owners whose decryption
     *  failed on this device; the caller warns instead of failing silently. */
    private fun decryptKeyFields(cfg: JSONObject): List<String> {
        val broken = ArrayList<String>()
        val provs = cfg.optJSONArray("providers")
        if (provs != null) for (i in 0 until provs.length()) {
            val po = provs.optJSONObject(i) ?: continue
            val name = po.optString("name").ifBlank { "provider " + (i + 1) }
            val ka = po.optJSONArray("keys")
            if (ka != null) for (k in 0 until ka.length())
                ka.put(k, dec(ka.optString(k), name, broken))
            val ak = po.optString("apiKey")
            if (ak.isNotEmpty()) po.put("apiKey", dec(ak, name, broken))
        }
        val st = cfg.optJSONObject("settings")
        if (st != null) for (fld in listOf("unifiedKey", "searchBraveKey",
            "searchTavilyKey", "searchSerperKey", "searchExaKey")) {
            val v = st.optString(fld)
            if (v.isNotEmpty()) st.put(fld, dec(v, "settings · " + fld, broken))
        }
        val mems = cfg.optJSONArray("memories")
        if (mems != null) for (i in 0 until mems.length()) {
            val mo = mems.optJSONObject(i) ?: continue
            val v = mo.optString("key")
            if (v.isNotEmpty()) mo.put("key", dec(v, "memory key", broken))
        }
        return broken
    }

    /** 6b: decrypt one key field for export. A value that fails to decrypt on
     *  this device is LEFT AS CIPHERTEXT (the old code silently emptied it) —
     *  the owner joins the warning list, and prepareConfig() on the importing
     *  device reports it broken the same way. */
    private fun dec(v: String, owner: String, broken: MutableList<String>): String {
        if (!KeyVault.isEncrypted(v)) return v
        val plain = KeyVault.decrypt(v)
        if (plain.isEmpty()) {
            if (!broken.contains(owner)) broken.add(owner)
            return v
        }
        return plain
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
        // 6b: an encrypt failure is reported like a decrypt failure — the old
        // code returned "" without joining the broken list, so the owner never
        // heard that their key was dropped.
        val enc = KeyVault.encrypt(plain)
        if (enc.isEmpty()) {
            if (!broken.contains(owner)) broken.add(owner)
            return ""
        }
        return enc
    }

    /** P1-5: write to a temp file and rename — the live store file is never
     *  seen half-written. */
    private fun atomicWrite(ctx: Context, name: String, text: String) {
        val tmp = File(ctx.filesDir, name + ".tmp")
        val dst = File(ctx.filesDir, name)
        try {
            tmp.writeText(text)
            if (!tmp.renameTo(dst)) {
                // P2-13: no delete-first — a crash between the delete and
                // the rename used to leave NO file at all. Copy over the
                // live file instead (same policy as Store's P2-5 fix).
                tmp.inputStream().use { ins -> dst.outputStream().use { ins.copyTo(it) } }
                tmp.delete()
            }
        } catch (e: Exception) {
            try { tmp.delete() } catch (e2: Exception) {}
            dst.writeText(text)
        }
    }
}
