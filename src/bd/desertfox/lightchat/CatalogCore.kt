package bd.desertfox.lightchat

import org.json.JSONArray
import org.json.JSONObject

/** v1.0.0: the pure half of the catalog sync — parsing the FreeLLMAPI feed
 *  (https://api.freellmapi.co/v1/latest) into chat-model rows. Kept free of
 *  Android types so the JVM suite can test it against real feed shapes. */
object CatalogCore {
    class Entry(val platform: String, val platformName: String, val modelId: String,
                val contextWindow: Long, val vision: Boolean, val tools: Boolean)

    class Catalog(val version: String, val syncedAt: Long, val platformCount: Int,
                  val modelCount: Int, val entries: List<Entry>)

    /** Tolerant parser over the live feed: keeps text (chat) models only —
     *  embeddings/audio/video/search rows are not served by this app. */
    fun parse(text: String): Catalog? {
        if (text.isBlank()) return null
        val j = try { JSONObject(text) } catch (e: Exception) { return null }
        val pa = j.optJSONArray("platforms") ?: return null
        val ma = j.optJSONArray("models") ?: return null
        val names = HashMap<String, String>()
        for (i in 0 until pa.length()) {
            val p = pa.optJSONObject(i) ?: continue
            names[p.optString("id")] = p.optString("name", p.optString("id"))
        }
        val out = ArrayList<Entry>()
        for (i in 0 until ma.length()) {
            val m = ma.optJSONObject(i) ?: continue
            if (!m.optBoolean("enabled", true)) continue
            val mod = m.optString("modality", "text")
            if (mod.isNotBlank() && mod != "text") continue
            val pid = m.optString("platform")
            if (pid.isBlank()) continue
            out.add(Entry(pid, names[pid] ?: pid, m.optString("modelId"),
                if (m.isNull("contextWindow")) 0L else m.optLong("contextWindow"),
                m.optBoolean("supportsVision", false), m.optBoolean("supportsTools", false)))
        }
        if (out.isEmpty()) return null
        val c = j.optJSONObject("counts")
        return Catalog(j.optString("version"), System.currentTimeMillis(),
            pa.length(), c?.optInt("models", out.size) ?: out.size, out)
    }
}
