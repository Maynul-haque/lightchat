package bd.desertfox.lightchat

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** v1.2.10 wishlist item 2: chat export — the markdown builder and the
 *  filename slug, JVM-testable; the PDF writer lives in MainActivity
 *  (android.graphics.pdf, no device-free equivalent on the JVM). */
object ChatExport {
    /** A safe Downloads filename piece: lowercase [a-z0-9-], max 30 chars. */
    fun slug(title: String): String =
        title.trim().lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(30)
            .ifEmpty { "chat" }

    /** The whole chat as a markdown document: title, export stamp, then one
     *  section per non-blank message. Blank assistant placeholders and
     *  transient rows are skipped. */
    fun markdown(c: Conversation, now: Date): String {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val sb = StringBuilder()
        sb.append("# ").append(c.title.ifBlank { "Chat" }).append("\n\n")
        sb.append("_Exported ").append(df.format(now))
        if (c.modelId.isNotBlank()) sb.append(" · model ").append(Router.displayModel(c.modelId))
        sb.append("_\n\n")
        for (m in c.messages) {
            if (m.content.isBlank()) continue
            when (m.role) {
                "user" -> sb.append("## You\n\n")
                "assistant" -> sb.append("## Assistant\n\n")
                else -> sb.append("## Note\n\n")
            }
            sb.append(m.content.trimEnd()).append("\n\n")
        }
        return sb.toString()
    }
}
