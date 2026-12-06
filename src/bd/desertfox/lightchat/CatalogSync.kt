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
}
