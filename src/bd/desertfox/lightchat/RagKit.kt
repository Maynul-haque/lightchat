package bd.desertfox.lightchat

/** Item 14: retrieval for long documents. A 100+ page PDF's extracted text
 *  blows the context window when it is sent whole, so a long text is split
 *  into chunks and only the chunks that score against the user's question
 *  are sent. Everything stays local: no embeddings, no cloud, no new
 *  library — just word-overlap scoring. When retrieval comes back empty or
 *  the text is short, the caller falls back to the old whole-text path. */
object RagKit {
    /** Texts at or under this size are sent whole, like before. */
    const val WHOLE_TEXT_MAX = 12_000
    const val CHUNK_CHARS = 1_600
    const val MAX_CHUNKS = 4

    /** Split [text] on paragraph-ish boundaries, packing to ~[size] chars. */
    fun chunk(text: String, size: Int = CHUNK_CHARS): List<String> {
        val out = ArrayList<String>()
        var sb = StringBuilder()
        for (para in text.split(Regex("\\n{2,}"))) {
            val p = para.trim()
            if (p.isEmpty()) continue
            // A single paragraph longer than a whole chunk is hard-split.
            if (p.length > size) {
                if (sb.isNotEmpty()) { out.add(sb.toString()); sb = StringBuilder() }
                var i = 0
                while (i < p.length) {
                    out.add(p.substring(i, minOf(p.length, i + size)))
                    i += size
                }
                continue
            }
            if (sb.isNotEmpty() && sb.length + p.length + 2 > size) {
                out.add(sb.toString()); sb = StringBuilder()
            }
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(p)
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    private val STOP = HashSet(listOf(
        "the", "and", "for", "are", "but", "not", "you", "all", "any", "can",
        "her", "was", "one", "our", "out", "day", "get", "has", "him", "his",
        "how", "man", "new", "now", "old", "see", "two", "way", "who", "did",
        "its", "let", "she", "too", "use", "that", "with", "this", "from",
        "what", "when", "will", "your", "which", "they", "have", "about",
        "would", "there", "their", "does", "ki", "keno", "kibhabe", "kothay",
        "ebong", "jonno", "er", "o"))

    /** Question terms: lowercase, letters/digits only, length >= 3, no stopwords. */
    fun terms(q: String): List<String> =
        q.lowercase().replace(Regex("[^\\p{L}\\p{Nd}]+"), " ").split(' ')
            .filter { it.length >= 3 && it !in STOP }

    /** Score every chunk by word overlap with [question]; return the top
     *  [max] chunks in document order. Empty when nothing overlaps. */
    fun retrieve(question: String, chunks: List<String>, max: Int = MAX_CHUNKS): List<String> {
        val terms = terms(question)
        if (terms.isEmpty()) return emptyList()
        val lower = ArrayList<String>(chunks.size)
        for (c in chunks) lower.add(c.lowercase())
        val scores = HashMap<Int, Int>()
        for ((i, c) in lower.withIndex()) {
            var s = 0
            for (t in terms) {
                var n = 0; var at = c.indexOf(t)
                while (at >= 0) { n++; at = c.indexOf(t, at + t.length) }
                if (n > 0) s += n
            }
            if (s > 0) scores[i] = s
        }
        val top = scores.entries.sortedByDescending { it.value }.take(max).map { it.key }.sorted()
        return top.map { chunks[it] }
    }

    /** The block to send for [text] against [question], or null when the
     *  caller should keep the old whole-text behaviour (short text, blank
     *  question, or no chunk matched the question). */
    fun contextFor(question: String, text: String, name: String): String? {
        if (text.length <= WHOLE_TEXT_MAX || question.isBlank()) return null
        val chunks = chunk(text)
        val hits = retrieve(question, chunks)
        if (hits.isEmpty()) return null
        val sb = StringBuilder()
        sb.append("[Attached file: ").append(name).append(" — the document is about ")
            .append(text.length / 1024).append(" KB of text, too long to send whole. The ")
            .append(hits.size).append(" excerpt(s) below are the parts that match the question. ")
            .append("If they miss the point, say so and ask to see other parts.]\n")
        for (h in hits) { sb.append("\n---\n").append(h) }
        return sb.toString()
    }
}
