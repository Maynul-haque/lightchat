package bd.desertfox.lightchat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object Store {
    private fun applyThemeOnLoad(ctx: Context) {
        try { Ui.applyTheme(settings.theme, ctx) } catch (_: Exception) {}
    }

    val providers = ArrayList<Provider>()
    val chats = ArrayList<Conversation>() // newest first
    val folders = ArrayList<Folder>()
    // Wishlist item 10: persistent memory. Newest last; rides in config.json.
    val memories = ArrayList<MemKit.Entry>()
    // Wishlist item 3: per-model generation parameters ("providerId:model" ->
    // temperature / max_tokens), empty unless the user set them on a model.
    val modelParams = LinkedHashMap<String, ModelParams.Params>()
    var settings = Settings("You are a helpful assistant.", "", "")
    /** v0.9.0: per-provider routing stats, keyed by provider id. */
    val stats = ConcurrentHashMap<String, Stats>()
    /** v1.3.12 screenshot §10.5: rolling per-request event log for the
     *  analytics screen (per-model table, time ranges, failures). */
    val events = ArrayList<UsageEvent>()
    const val EVENT_CAP = 2000

    /** Record one model request. Called from network threads — synchronize. */
    fun logUsage(ts: Long, providerId: String, model: String, ok: Boolean,
                 tokens: Int, latMs: Long, err: String = "") {
        synchronized(events) {
            events.add(UsageEvent(ts, providerId, model, ok, tokens, latMs,
                if (err.length > 120) err.substring(0, 120) else err))
            while (events.size > EVENT_CAP) events.removeAt(0)
        }
    }
    val logLines = ArrayList<String>()

    private var appCtx: Context? = null
    /** Wishlist item 8: read-only app context for TlsKit's cert storage. */
    fun appContext(): Context? = appCtx
    private val saveExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "lc-save").apply { isDaemon = true }
    }
    private val lock = Any()
    // Bug-fix round (single-flight): every flush — debounced, saveNow, or
    // the post-restore cycle — serialises here, so two flushes can never
    // interleave snapshot and write (a stale snapshot overwriting newer
    // data, or dirty flags cleared for data never written). Lock order is
    // ALWAYS flushLock -> lock; withRestoreQuiesced takes the same pair.
    private val flushLock = Any()
    private var saveScheduled = false
    private var lastSaveMs = 0L
    private const val SAVE_DEBOUNCE_MS = 2000L
    private const val LOG_CAP = 200
    private var seeded = false
    private var loaded = false
    // P0-2: set when a file failed to parse; the flush must never overwrite
    // that file IN THE SAME LOAD CYCLE. Bug-fix round Dec 16 (static
    // review): the flags reset at the START of every load()/reload() via
    // resetLoadFailFlags(), so one corrupt read no longer disables that
    // file's persistence for the rest of the process — a clean reload
    // re-enables saving. Production code writes them only in load() and
    // resetLoadFailFlags(); internal var only so the JVM suite can pin the
    // contract.
    @Volatile internal var configLoadFailed = false
    @Volatile internal var chatsLoadFailed = false

    /** Start of a load cycle: both files are trusted again until a parse
     *  fails. load() calls this before parsing; reload() reaches it through
     *  load(). */
    internal fun resetLoadFailFlags() {
        configLoadFailed = false
        chatsLoadFailed = false
    }

    fun load(ctx: Context) {
        applyThemeOnLoad(ctx)
        if (loaded) return
        loaded = true
        // Bug-fix round: every load cycle starts with both files trusted
        // again. Within THIS cycle a failed parse still protects the corrupt
        // file (the flush gate skips it), and a clean reload re-enables
        // persistence — the failure is never permanent.
        resetLoadFailFlags()
        appCtx = ctx.applicationContext
        KeyVault.init() // P0-2: vault must exist before Settings/Provider keys load
        TraceLog.init(ctx)
        TraceLog.log("store", "load start")
        Attachments.init(ctx)
        CatalogSync.boot(ctx)
        val cf = File(ctx.filesDir, "config.json")
        if (cf.exists()) {
            if (loadConfigText(cf.readText())) backupFile(cf)
            else {
                configLoadFailed = true
                Store.log("config.json corrupt — kept as-is, not overwriting")
            }
        }
        val hf = File(ctx.filesDir, "chats.json")
        if (hf.exists()) {
            if (loadChatsText(hf.readText())) backupFile(hf)
            else {
                chatsLoadFailed = true
                Store.log("chats.json corrupt — kept as-is, not overwriting")
            }
        }
        // Cleanup for the pre-0.1.3 reload bug: load() had no one-time guard, so
        // every screen open re-read the files and appended every provider/chat again.
        run {
            val seenIds = HashSet<String>()
            val seenKeys = HashSet<String>()
            val it = providers.iterator()
            while (it.hasNext()) {
                val pr = it.next()
                // v1.2.0: the dedupe key covers every key of the provider, so
                // two accounts on one base URL are no longer collapsed.
                val key = pr.name + "|" + pr.baseUrl + "|" + pr.keys.joinToString(",") + "|" + pr.models.joinToString(",")
                if (!seenIds.add(pr.id) || !seenKeys.add(key)) it.remove()
            }
            val seenChats = HashSet<String>()
            val itc = chats.iterator()
            while (itc.hasNext()) if (!seenChats.add(itc.next().id)) itc.remove()
            val seenFolders = HashSet<String>()
            val itf = folders.iterator()
            while (itf.hasNext()) {
                val f = itf.next()
                if (f.id.isEmpty() || !seenFolders.add(f.id)) itf.remove()
            }
            // Wishlist item 10: dedupe + cap memories (same hygiene as folders).
            val seenMem = HashSet<String>()
            val itm = memories.iterator()
            while (itm.hasNext()) if (!seenMem.add(itm.next().text)) itm.remove()
            while (memories.size > MemKit.MAX_ENTRIES) memories.removeAt(0)
            // Chats pointing at a folder that no longer exists become unfiled.
            val folderIds = folders.map { it.id }.toSet()
            for (c in chats) if (c.folderId.isNotEmpty() && c.folderId !in folderIds) c.folderId = ""
        }
        val la = cfgLogArray()
        synchronized(logLines) {
            logLines.clear()
            for (i in 0 until la.length()) logLines.add(la.optString(i))
        }
        installCrashHandler()
        if (!seeded) {
            seeded = true
            // v1.2.2: fresh installs seed NO providers. On upgrade, drop the
            // old default LLM Router stub (only the seeded placeholder key "x"
            // matches, so a real LLM Router entry the user added survives).
            providers.removeAll {
                it.name == "LLM Router" && it.apiKey == "x" &&
                    it.baseUrl == "http://127.0.0.1:8790/v1"
            }
        }
        TraceLog.log("store", "load done providers=" + providers.size + " chats=" + chats.size)
        save()
    }

    fun save() {
        configDirty = true
        chatsDirty = true
        scheduleSave()
    }

    /** P2-1: chat-only save. Message appends during streaming are the hottest
     *  write path; config.json (providers/folders/stats) is untouched by them,
     *  so only chats.json gets rewritten. Both files still go out on the next
     *  plain save(), and the tmp-file + rename atomicity is unchanged. */
    fun saveChats() {
        chatsDirty = true
        scheduleSave()
    }

    /** Wishlist item 10: memory-only save. Memory writes are rare (a few per
     *  reply at most), so marking config.json dirty and debouncing is enough. */
    fun saveMemory() {
        configDirty = true
        scheduleSave()
    }

    /** Wishlist item 10: add a memory (trim, cap length, dedupe by exact
     *  text). Returns the new entry, or null when it was blank or a duplicate
     *  (a duplicate is touched instead, so the caller stays quiet). */
    fun addMemory(text0: String): MemKit.Entry? {
        val text = text0.trim().take(MemKit.MAX_ENTRY_CHARS)
        if (text.isEmpty()) return null
        val now = System.currentTimeMillis()
        for (m in memories) if (m.text == text) { m.updatedAt = now; saveMemory(); return null }
        if (memories.size >= MemKit.MAX_ENTRIES) memories.removeAt(0)
        val e = MemKit.Entry(UUID.randomUUID().toString(), text, now, now)
        memories.add(e)
        saveMemory()
        return e
    }

    /** Wishlist item 10: edit a memory from MemoryActivity; an empty edit deletes it. */
    fun updateMemory(id: String, text: String) {
        val t = text.trim().take(MemKit.MAX_ENTRY_CHARS)
        val m = memories.firstOrNull { it.id == id } ?: return
        if (t.isEmpty()) { memories.remove(m) } else { m.text = t; m.updatedAt = System.currentTimeMillis() }
        saveMemory()
    }

    /** Wishlist item 3: the saved generation parameters for one model, or
     *  null when none were set (the request then sends nothing extra). */
    fun params(pid: String, model: String): ModelParams.Params? =
        synchronized(modelParams) { modelParams[ModelParams.key(pid, model)] }

    /** Wishlist item 3: save or clear a model's generation parameters; both
     *  null clears. */
    fun setParams(pid: String, model: String, temperature: Double?, maxTokens: Int?) {
        val k = ModelParams.key(pid, model)
        synchronized(modelParams) {
            if (temperature == null && maxTokens == null) modelParams.remove(k)
            else modelParams[k] = ModelParams.Params(temperature, maxTokens)
        }
        saveMemory()   // config-only save; chats.json is untouched by this
    }

    /** Wishlist item 10: delete a memory from MemoryActivity. */
    fun deleteMemory(id: String) {
        memories.removeAll { it.id == id }
        saveMemory()
    }

    private fun scheduleSave() {
        synchronized(lock) {
            if (saveScheduled) return
            val delay = (SAVE_DEBOUNCE_MS - (System.currentTimeMillis() - lastSaveMs)).coerceAtLeast(0L)
            saveScheduled = true
            pendingFlush = saveExecutor.schedule({ flushNow() }, delay, TimeUnit.MILLISECONDS)
        }
    }

    /** P0-3: quiesce pending saves and hold the store lock across a backup
     *  restore or danger-zone wipe. A flush landing between the atomic file
     *  writes and the reload used to rewrite the OLD in-memory state over the
     *  restored files (restore silently undone), and a flush snapshotting
     *  mid-reload could write empty lists. Inside this block no flush runs:
     *  the pending one is cancelled, the dirty flags are cleared, and any
     *  save() called during the block marks flags for the flush that runs
     *  after release (which then writes the restored state). */
    internal fun <T> withRestoreQuiesced(block: () -> T): T {
        // Bug-fix round: take the single-flight gate FIRST, so a flush that
        // is already mid-write (outside the store lock) finishes before the
        // restore/wipe proceeds — the old order let the write land after the
        // restored files and silently undo them. Lock order stays
        // flushLock -> lock everywhere.
        synchronized(flushLock) {
        synchronized(lock) {
            try { pendingFlush?.cancel(false) } catch (e: Exception) {}
            pendingFlush = null
            saveScheduled = false
            configDirty = false
            chatsDirty = false
            return block()
        }
        }
    }

    // Item 10: why the whole-file writes stay. The dirty-flag + debounce +
    // atomic tmp-rename + rotating-backup design here is crash-safe by
    // construction: a reader never sees a partial file and a crash loses at
    // most the debounce window. Per-chat incremental writes would split one
    // file into many, need a migration, and open partial-state windows the
    // atomic rename now excludes — for a chats.json that stays small.
    // Revisit only if a single chat grows to megabytes on disk.
    // P2-1: per-file dirty flags. Default true so the very first save writes
    // both files; afterwards each file is rewritten only when something in it
    // actually changed.
    // internal var only so the JVM suite can pin the single-flight consume;
    // production writers: save/saveChats/saveMemory/saveNow, consume in the
    // flush, and the failed-write restore.
    @Volatile internal var configDirty = true
    @Volatile internal var chatsDirty = true
    /** P0-3: the currently scheduled flush, cancellable for a restore/wipe. */
    @Volatile private var pendingFlush: java.util.concurrent.ScheduledFuture<*>? = null

    /** Bug-fix round: config.json parse, extracted from load() so the JVM
     *  suite can pin both outcomes. Parses the payload into the store lists;
     *  per-entry corruption still skips just that entry. Returns false ONLY
     *  when the whole file is unreadable — the caller then marks
     *  configLoadFailed for this load cycle (and keeps the file on disk). */
    internal fun loadConfigText(text: String): Boolean {
        return try {
            val j = JSONObject(text)

                try { settings = Settings.from(j.optJSONObject("settings") ?: JSONObject()) } catch (e: Exception) {}
                seeded = j.optBoolean("seeded", false)
                val pa = j.optJSONArray("providers")
                // P0-2: one bad provider entry must not kill all providers.
                if (pa != null) for (i in 0 until pa.length()) {
                    try { providers.add(Provider.from(pa.getJSONObject(i))) }
                    catch (e: Exception) { Store.log("skip corrupt provider entry " + i) }
                }
                // v0.6.0: folders (one bad entry must not kill the list).
                // v0.9.0: routing stats.
                val sa = j.optJSONObject("stats")
                if (sa != null) {
                    val keys = sa.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        try { stats[k] = Stats.from(sa.getJSONObject(k)) } catch (e: Exception) {}
                    }
                }
                // v1.3.12 §10.5: the analytics event log (one bad entry skipped).
                val ea = j.optJSONArray("events")
                if (ea != null) for (i in 0 until ea.length()) {
                    try { events.add(UsageEvent.from(ea.getJSONObject(i))) } catch (e: Exception) {}
                }
                val fa = j.optJSONArray("folders")
                if (fa != null) for (i in 0 until fa.length()) {
                    try { folders.add(Folder.from(fa.getJSONObject(i))) }
                    catch (e: Exception) { Store.log("skip corrupt folder entry " + i) }
                }
                // Wishlist item 3: per-model params (one bad entry must not kill the map).
                val mpa = j.optJSONObject("modelParams")
                if (mpa != null) {
                    val it2 = mpa.keys()
                    while (it2.hasNext()) {
                        val k = it2.next()
                        try { modelParams[k] = ModelParams.Params.from(mpa.getJSONObject(k)) }
                        catch (e: Exception) { Store.log("skip corrupt modelParams entry " + k) }
                    }
                }
                // Wishlist item 10: persistent memory (one bad entry must not kill the list).
                val ma = j.optJSONArray("memories")
                if (ma != null) for (i in 0 until ma.length()) {
                    try { memories.add(MemKit.Entry.from(ma.getJSONObject(i))) }
                    catch (e: Exception) { Store.log("skip corrupt memory entry " + i) }
                }
            true
        } catch (e: Exception) { false }
    }

    /** Bug-fix round: chats.json parse, extracted from load() (see
     *  loadConfigText). Returns false only when the whole file is unreadable. */
    internal fun loadChatsText(text: String): Boolean {
        return try {
            val a = JSONArray(text)

                // P0-2: one bad chat entry must not kill all chats.
                for (i in 0 until a.length()) {
                    try { chats.add(Conversation.from(a.getJSONObject(i))) }
                    catch (e: Exception) { Store.log("skip corrupt chat entry " + i) }
                }
            true
        } catch (e: Exception) { false }
    }

    /** Bug-fix round (single-flight): decide which files THIS flush writes
     *  and consume exactly those dirty flags. flushNowLocked calls it in the
     *  same store-lock critical section as its snapshot; self-synchronised
     *  so the JVM suite can exercise the decision directly. */
    internal fun consumeDirtyFlags(cfgReady: Boolean, chatsReady: Boolean): Pair<Boolean, Boolean> {
        synchronized(lock) {
            // P0-2 gate: a file whose load failed this cycle must not be
            // rewritten (its last good bytes stay on disk). The gated file's
            // dirty flag stays MARKED, so the first clean load cycle after
            // recovery persists the current state in full.
            val wc = cfgReady && configDirty && !configLoadFailed
            val wch = chatsReady && chatsDirty && !chatsLoadFailed
            if (wc) configDirty = false
            if (wch) chatsDirty = false
            return wc to wch
        }
    }

    /** Bug-fix round: a write that did not land re-marks its dirty flag so
     *  the next flush rewrites the file. Called only from the flush write
     *  phase (single-flight), so the read-modify-write cannot race a save().
     *  Internal for the JVM suite. */
    internal fun restoreDirtyOnWriteFailure(writeConfig: Boolean, writeChats: Boolean,
                                            cfgDone: Boolean, chatsDone: Boolean) {
        if (writeConfig && !cfgDone) configDirty = true
        if (writeChats && !chatsDone) chatsDirty = true
    }

    /** Keep a copy of the last good file, so a corrupt file can be recovered. */
    private fun backupFile(f: File) {
        try {
            val bak = File(f.parentFile, f.name + ".bak")
            f.copyTo(bak, overwrite = true)
        } catch (e: Exception) {}
    }

    /** Atomic tmp-file + rename write of both files. Call from onPause. */
    /** v1.0.0: drop the in-memory state and re-read the store files — used by
     *  backup restore and the danger-zone wipe. */
    fun reload(ctx: Context) {
        loaded = false
        // Bug-fix round: load() resets the load-failure flags at cycle start,
        // so a clean reload re-enables persistence for a file whose previous
        // load failed. Callers hold withRestoreQuiesced, which quiesces the
        // flush gate around this.
        chats.clear()
        providers.clear()
        folders.clear()
        memories.clear()
        modelParams.clear()
        stats.clear()
        load(ctx)
    }

    fun saveNow() {
        configDirty = true
        chatsDirty = true
        flushNow()
    }

    /** Internal: writes only the files whose P2-1 dirty flag is set. */
    /** P0-2: the save snapshot must mirror EVERY field Msg/Conversation
     *  persist through toJson()/from(): role, content, ts, tokens, srcs, atts,
     *  queued, partial, thinking; id, title, providerId, modelId, createdAt,
     *  updatedAt, folderId, pinned, compSummary, compThrough, compRetryAt,
     *  lastServedModel, messages. The v1.4.6 hand-copy dropped thinking,
     *  partial, compRetryAt and lastServedModel — every save wiped Show-
     *  Thinking text, the duplicate-reply guard, compaction backoff and the
     *  last-reply picker marker until some later save. Memory-only fields
     *  (thinkOpen, thinkSecs) stay out. Extracted so the JVM suite can
     *  round-trip snapshot -> toJson -> from and pin the mirror. */
    internal fun snapshotConversation(c: Conversation): Conversation {
        val cc = Conversation(c.id, c.title, c.providerId, c.modelId,
            c.createdAt, c.updatedAt,
            c.messages.map { m ->
                val mm = Msg(m.role, m.content, m.ts, m.tokens, ArrayList(m.atts))
                mm.srcs.addAll(m.srcs)
                mm.queued = m.queued
                mm.partial = m.partial
                mm.thinking = m.thinking
                mm
            }.toMutableList(),
            c.folderId, c.pinned)
        cc.compSummary = c.compSummary
        cc.compThrough = c.compThrough
        cc.compRetryAt = c.compRetryAt
        cc.lastServedModel = c.lastServedModel
        return cc
    }

    private fun flushNow() {
        synchronized(flushLock) { flushNowLocked() }
    }

    private fun flushNowLocked() {
        val ctx: Context
        var cfgText: String? = null
        var chatsText: String? = null
        // Set by the snapshot's critical section (consumeDirtyFlags): which
        // files THIS flush owns writing.
        var writeConfig = false
        var writeChats = false
        // P0-3: snapshot everything under the lock first. UI-thread mutations
        // never take this lock, so serialising the live lists could throw
        // ConcurrentModificationException on the save thread. The snapshot
        // (lists + messages + attachments) is fully detached from live data.
        // v0.5.1: the snapshot/serialise is wrapped so a failure here can
        // never kill the app — an uncaught exception on the save thread
        // reaches the default handler and the process is killed, which
        // looks exactly like a launch crash ~2 s after opening the app.
        synchronized(lock) {
            saveScheduled = false
            lastSaveMs = System.currentTimeMillis()
            ctx = appCtx ?: return
            try {
                val provSnap = ArrayList(providers)
                val folderSnap = ArrayList(folders)
                val memSnap = ArrayList(memories)
                // v1.3.1: a stream thread can add/remove a row mid-iteration
                // and kill the whole save with ConcurrentModificationException
                // (seen on device). The mutation is momentary, so retry the
                // snapshot a few times instead of losing the save cycle.
                var chatSnap: List<Conversation>? = null
                for (snapTry in 0 until 3) {
                    try {
                        chatSnap = chats.map { c ->
                            // P0-2: the snapshot must carry EVERY persisted
                            // field — snapshotConversation() holds the mirror
                            // list and the JVM suite round-trips it.
                            snapshotConversation(c)
                        }
                        break
                    } catch (e: ConcurrentModificationException) {
                        try { Thread.sleep(25) } catch (ie: Exception) {}
                    }
                }
                val snap = chatSnap ?: throw IllegalStateException("chat snapshot retry exhausted")
                cfgText = if (configLoadFailed) null else {
                    val cj = JSONObject()
                    cj.put("providers", JSONArray(provSnap.map { it.toJson() }))
                    cj.put("folders", JSONArray(folderSnap.map { it.toJson() }))
                    cj.put("memories", JSONArray(memSnap.map { it.toJson() }))
                    cj.put("settings", settings.toJson())
                // Wishlist item 3: per-model generation parameters.
                run {
                    val mp = JSONObject()
                    synchronized(modelParams) { for ((k, v) in modelParams) mp.put(k, v.toJson()) }
                    cj.put("modelParams", mp)
                }
                    val sj = JSONObject()
                    for ((k, v) in stats) sj.put(k, v.toJson())
                    cj.put("stats", sj)
                    synchronized(events) {
                        cj.put("events", JSONArray(events.takeLast(EVENT_CAP).map { it.toJson() }))
                    }
                    cj.put("seeded", seeded)
                    synchronized(logLines) { cj.put("log", JSONArray(logLines)) }
                    cj.toString()
                }
                chatsText = if (chatsLoadFailed) null else
                    JSONArray(snap.map { it.toJson() }).toString()
                // Bug-fix round (single-flight): the dirty flags are consumed
                // in the SAME critical section as the snapshot. A save() that
                // lands after this re-marks the flag for the NEXT flush; the
                // write phase runs outside the store lock but inside the
                // single-flight gate, so no second flush can interleave and
                // clear a flag for data it never captured.
                val wcw = consumeDirtyFlags(cfgText != null, chatsText != null)
                writeConfig = wcw.first
                writeChats = wcw.second
            } catch (e: Exception) {
                TraceLog.log("save", "saveNow FAILED: " + e.javaClass.simpleName +
                    ": " + (e.message ?: ""))
                return
            }
        }
        // P2-1: the flags were consumed with the snapshot above, so a failed
        // serialise never cleared them (full rewrite next time).
        var cfgDone = false
        var chatsDone = false
        try {
            // P0-2: never overwrite a file whose load failed.
            if (writeConfig) { atomicWrite(File(ctx.filesDir, "config.json"), cfgText!!); cfgDone = true }
            if (writeChats) { atomicWrite(File(ctx.filesDir, "chats.json"), chatsText!!); chatsDone = true }
            TraceLog.log("save", "saveNow done cfg=" + writeConfig + " chats=" + writeChats)
        } catch (e: Exception) {
            // Bug-fix round: a write that did not land must not leave its
            // data marked saved — re-mark the file(s) that never hit disk so
            // the next flush rewrites them.
            restoreDirtyOnWriteFailure(writeConfig, writeChats, cfgDone, chatsDone)
        }
    }

    private fun atomicWrite(f: File, text: String) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    private fun cfgLogArray(): JSONArray {
        return try {
            val f = File(appCtx!!.filesDir, "config.json")
            if (f.exists()) JSONObject(f.readText()).optJSONArray("log") ?: JSONArray() else JSONArray()
        } catch (e: Exception) { JSONArray() }
    }

    private fun ts(): String = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())

    /** Append one diagnostic line. Persisted (debounced) with the config. */
    fun log(msg: String) {
        val line = ts() + " " + msg
        synchronized(logLines) {
            logLines.add(line)
            while (logLines.size > LOG_CAP) logLines.removeAt(0)
        }
        save()
    }

    /** Immediate file write for the crash handler (the process is dying). */
    fun logNow(msg: String) {
        val ctx = appCtx ?: return
        try {
            File(ctx.filesDir, "crash.log").appendText("\n==== " + ts() + " ====\n" + msg)
        } catch (e: Exception) {}
        synchronized(logLines) {
            logLines.add(ts() + " CRASH — full trace in crash.log")
            while (logLines.size > LOG_CAP) logLines.removeAt(0)
        }
    }

    fun crashLog(): String {
        val ctx = appCtx ?: return ""
        return try {
            val f = File(ctx.filesDir, "crash.log")
            if (f.exists()) {
                val t = f.readText()
                if (t.length > 8000) t.substring(t.length - 8000) else t
            } else ""
        } catch (e: Exception) { "" }
    }

    fun clearCrashLog() {
        val ctx = appCtx ?: return
        try { File(ctx.filesDir, "crash.log").delete() } catch (e: Exception) {}
    }

    /** v0.5.1: delegates to TraceLog — idempotent, and installed FIRST in
     *  MainActivity.onCreate, before Store.load, so a crash during load is
     *  recorded in debug.log + crash.log. Kept here so every Activity that
     *  calls Store.load() still gets the handler. */
    fun installCrashHandler() {
        TraceLog.installCrashHandler()
    }

    /** Stats entry for a provider, created on first use (thread-safe: the
     *  LAN server records from its own threads). */
    fun stat(id: String): Stats = stats.getOrPut(id) { Stats() }

    fun provider(id: String): Provider? {
        for (p in providers) if (p.id == id) return p
        return null
    }

    fun defaultProvider(): Provider? {
        settings.defaultProviderId.let { if (it.isNotEmpty()) provider(it)?.let { p -> return p } }
        return providers.firstOrNull { it.enabled }
    }

    /** Resolved provider for a conversation: its own, else the app default. */
    fun effectiveProvider(c: Conversation): Provider? = provider(c.providerId) ?: defaultProvider()

    fun newConversation(folderId: String = ""): Conversation {
        val dp = defaultProvider()
        val c = Conversation(UUID.randomUUID().toString(), "", dp?.id ?: "", settings.defaultModel,
            System.currentTimeMillis(), System.currentTimeMillis())
        c.folderId = folderId
        chats.add(0, c)
        save()
        return c
    }

    fun touch(c: Conversation) {
        c.updatedAt = System.currentTimeMillis()
        // keep newest first
        chats.remove(c)
        chats.add(0, c)
    }
}
