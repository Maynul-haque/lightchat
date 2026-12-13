package bd.desertfox.lightchat

import org.json.JSONObject

/** v1.2.10 wishlist item 3: per-model generation parameters the user sets on
 *  a model (Models tab, long-press): temperature and max_tokens. Empty by
 *  default — P1-4 still holds: a parameter is only SENT when the user set it,
 *  because reasoning models reject a non-default temperature with HTTP 400. */
object ModelParams {
    class Params(val temperature: Double?, val maxTokens: Int?) {
        val isEmpty: Boolean get() = temperature == null && maxTokens == null
        fun toJson(): JSONObject {
            val o = JSONObject()
            if (temperature != null) o.put("temperature", temperature)
            if (maxTokens != null) o.put("maxTokens", maxTokens)
            return o
        }
        companion object {
            /** P2-30: same range as the Models dialog (P2-20) — finite, 0..2.
             *  A bad value becomes null (parameter simply not sent). */
            fun sanitize(t: Double?): Double? {
                if (t == null) return null
                if (t.isNaN() || t.isInfinite() || t < 0.0 || t > 2.0) return null
                return t
            }

            fun from(j: JSONObject): Params {
                val raw = if (j.has("temperature")) j.optDouble("temperature") else null
                // P2-30: a NaN/Infinity/out-of-range temperature used to
                // survive load and throw JSONException at send time.
                val t = sanitize(raw)
                if (raw != null && t == null) Store.log("model params: bad temperature dropped")
                val m = if (j.has("maxTokens")) j.optInt("maxTokens").let { if (it > 0) it else null } else null
                return Params(t, m)
            }
        }
    }

    fun key(providerId: String, model: String): String = providerId + ":" + model

    /** Adds the saved parameters onto a request body; nothing is added when
     *  none are set. The Responses API names the token cap differently. */
    fun apply(body: JSONObject, p: Params?, responses: Boolean,
              skipTemperature: Boolean = false) {
        if (p == null || p.isEmpty) return
        // DeepThink: reasoning models reject a non-default temperature (P1-4)
        // — skip it whenever the toggle is on, even if the user set one.
        p.temperature?.let {
            // P2-30: never throw at send — a bad stored temperature is dropped.
            if (!skipTemperature && Params.sanitize(it) != null) body.put("temperature", it)
        }
        p.maxTokens?.let { body.put(if (responses) "max_output_tokens" else "max_tokens", it) }
    }
}
