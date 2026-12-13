package bd.desertfox.lightchat

import android.content.Context
import java.io.File

/** v1.0.0: the FreeLLMAPI live catalog feed, synced into a local file.
 *  Feed: https://api.freellmapi.co/v1/latest — the signed monthly snapshot the
 *  desktop router pulls (free tier = monthly). We store the raw feed and parse
 *  it into chat-model rows for the Models tab and the Keys screen. Parsing
 *  itself lives in CatalogCore (pure, JVM-tested). */
object CatalogSync {
    const val FEED_URL = "https://api.freellmapi.co/v1/latest"
    const val AUTO_EVERY_MS = 30L * 24 * 3600 * 1000

    /** v1.2.4 item 17: a process-wide handle on the context so the vision
     *  check below can read the synced catalog without new plumbing. */
    @Volatile private var bootCtx: android.content.Context? = null
    @Volatile private var catCache: CatalogCore.Catalog? = null
    fun boot(c: android.content.Context) { bootCtx = c.applicationContext }

    fun parse(text: String) = CatalogCore.parse(text)

    /** P1-10: the parsed catalog lives here — sync() stores what it parsed
     *  and every lookup lazy-loads the synced file on first use, so the
     *  per-model context window is no longer dead code. Test seam: the JVM
     *  suite installs a fixture catalog directly. */
    internal fun acceptCatalog(c: CatalogCore.Catalog?) { catCache = c }

    /** The catalog to read: the cached one, else a one-time lazy load of the
     *  synced file (null when nothing was synced yet or no context). */
    private fun catalog(): CatalogCore.Catalog? {
        var c = catCache
        if (c == null) {
            val ctx = bootCtx ?: return null
            c = try { load(ctx) } catch (e: Exception) { null }
            catCache = c
        }
        return c
    }

    /** P2-2: the synced catalog's context window for a model id, 0 when the
     *  model is not in the catalog (history then falls back to the 32k cap).
     *  P1-10: lazy-loads the synced catalog and matches ids the way isVision
     *  does (prefix before ':', case-insensitive) so a listed model is
     *  actually found. */
    fun contextWindowOf(modelId: String): Long {
        val c = catalog() ?: return 0L
        val id = modelId.substringBefore(':').lowercase()
        val e = c.entries.firstOrNull { it.modelId.lowercase() == id } ?: return 0L
        return e.contextWindow
    }

    fun file(ctx: Context) = File(ctx.filesDir, "catalog.json")

    fun load(ctx: Context): CatalogCore.Catalog? {
        return try { CatalogCore.parse(file(ctx).readText()) } catch (e: Exception) { null }
    }

    /** P1-6: the catalog is replaced atomically — a half-written feed must
     *  never become the live file the Models tab loads. */
    fun saveRaw(ctx: Context, text: String) {
        try {
            val tmp = File(ctx.filesDir, "catalog.json.tmp")
            tmp.writeText(text)
            // P2-11: a failed rename used to fall back to truncating the
            // live file with writeText — a crash mid-write left a broken or
            // empty catalog the Models tab then loads. The previous file
            // stays until a rename actually succeeds.
            if (!tmp.renameTo(file(ctx))) {
                Store.log("catalog save: rename failed — previous catalog kept")
                try { tmp.delete() } catch (e2: Exception) {}
            }
        } catch (e: Exception) {}
    }

    /** Downloads the feed and saves it raw; returns a summary line for the UI. */
    fun sync(ctx: Context): String {
        return try {
            // P1-6: the shared client instead of a fresh OkHttpClient per sync
            // (a new pool/thread-per-call is exactly what we removed elsewhere).
            val client = ChatClient.sharedClient()
            val req = okhttp3.Request.Builder().url(FEED_URL).build()
            val call = client.newCall(req)
            call.timeout().timeout(90_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
            call.execute().use { resp ->
                if (!resp.isSuccessful) return "Sync failed: HTTP " + resp.code
                // P1-13: the catalog feed now has a cap like every other
                // fetch, applied DURING the read. 4 MB: the real feed is
                // well under 1 MB; anything above it is not a catalog.
                val body = Net.cappedString(resp, 4 * 1024 * 1024)
                    ?: return "Sync failed: response over the 4 MB cap"
                val c = CatalogCore.parse(body) ?: return "Sync failed: unreadable catalog"
                saveRaw(ctx, body)
                catCache = c      // P1-10: the parsed catalog IS the cache now
                "Synced v" + c.version + " — " + c.modelCount + " models, " +
                    c.platformCount + " providers"
            }
        } catch (e: Exception) {
            "Sync failed: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** Monthly auto-sync: at most once every 30 days, background thread. */
    /** P2-11: one sync at a time, and a failed cold-start sync backs off
     *  30 minutes instead of retrying on every cold start. */
    private val syncing = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var lastFailAt = 0L
    private const val RETRY_AFTER_MS = 30 * 60_000L

    fun maybeAuto(ctx: Context) {
        try {
            if (file(ctx).exists() &&
                System.currentTimeMillis() - Store.settings.catalogSyncedAt < AUTO_EVERY_MS) return
            if (System.currentTimeMillis() - lastFailAt < RETRY_AFTER_MS) return
            if (!syncing.compareAndSet(false, true)) return
            Thread {
                try {
                    val msg = sync(ctx)
                    if (!msg.startsWith("Sync failed")) {
                        Store.settings.catalogSyncedAt = System.currentTimeMillis()
                        Store.save()
                    } else lastFailAt = System.currentTimeMillis()
                    Store.log("catalog sync: " + msg)
                } finally { syncing.set(false) }
            }.apply { name = "catalog-sync"; isDaemon = true }.start()
        } catch (e: Exception) {}
    }

    /** Vision capability for a model id: the synced catalog's supportsVision
     *  flag when the model is listed there, else a name heuristic. Drives the
     *  scanned-PDF page-image path (item 17). */
    fun isVision(modelId: String): Boolean {
        val cat = catalog() ?: return heuristic(modelId)
        val id = modelId.substringBefore(':').lowercase()
        for (e in cat.entries) if (e.modelId.lowercase() == id) return e.vision
        return heuristic(modelId)
    }

    private fun heuristic(modelId: String): Boolean {
        val m = modelId.lowercase()
        for (h in VISION_HINTS) if (m.contains(h)) return true
        return false
    }

    private val VISION_HINTS = arrayOf(
        "vision", "vlm", "-vl", "vl-", "4o", "omni", "gpt-4.1", "gpt-4-turbo", "gpt-5",
        "o3", "o4-", "gemini", "claude", "llava", "pixtral", "moondream", "internvl",
        "minicpm-v", "glm-4v", "qwen-vl", "qwen2-vl", "qwen2.5-vl", "qwen3-vl",
        "llama-3.2", "gemma-3", "molmo", "phi-3-vision", "phi-4-multimodal",
        "deepseek-vl", "janus", "idefics", "paligemma", "cogvlm", "fuyu", "kimi-vl",
        "hunyuan-vision", "step-1v", "doubao-1.5-vision", "ernie-4.5-vl")
}
