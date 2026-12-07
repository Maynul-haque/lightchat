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

    fun file(ctx: Context) = File(ctx.filesDir, "catalog.json")

    fun load(ctx: Context): CatalogCore.Catalog? {
        return try { CatalogCore.parse(file(ctx).readText()) } catch (e: Exception) { null }
    }

    fun saveRaw(ctx: Context, text: String) {
        try { file(ctx).writeText(text) } catch (e: Exception) {}
    }

    /** Downloads the feed and saves it raw; returns a summary line for the UI. */
    fun sync(ctx: Context): String {
        return try {
            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(90, java.util.concurrent.TimeUnit.SECONDS).build()
            val req = okhttp3.Request.Builder().url(FEED_URL).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return "Sync failed: HTTP " + resp.code
                val body = resp.body?.string() ?: return "Sync failed: empty response"
                val c = CatalogCore.parse(body) ?: return "Sync failed: unreadable catalog"
                saveRaw(ctx, body)
                "Synced v" + c.version + " — " + c.modelCount + " models, " +
                    c.platformCount + " providers"
            }
        } catch (e: Exception) {
            "Sync failed: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** Monthly auto-sync: at most once every 30 days, background thread. */
    fun maybeAuto(ctx: Context) {
        try {
            if (file(ctx).exists() &&
                System.currentTimeMillis() - Store.settings.catalogSyncedAt < AUTO_EVERY_MS) return
            Thread {
                val msg = sync(ctx)
                if (!msg.startsWith("Sync failed")) {
                    Store.settings.catalogSyncedAt = System.currentTimeMillis()
                    Store.save()
                }
                Store.log("catalog sync: " + msg)
            }.start()
        } catch (e: Exception) {}
    }

    /** Vision capability for a model id: the synced catalog's supportsVision
     *  flag when the model is listed there, else a name heuristic. Drives the
     *  scanned-PDF page-image path (item 17). */
    fun isVision(modelId: String): Boolean {
        val c = bootCtx
        if (c != null) {
            var cat = catCache
            if (cat == null) {
                cat = try { load(c) } catch (e: Exception) { null }
                catCache = cat
            }
            if (cat != null) {
                val id = modelId.substringBefore(':').lowercase()
                for (e in cat.entries) if (e.modelId.lowercase() == id) return e.vision
            }
        }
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
