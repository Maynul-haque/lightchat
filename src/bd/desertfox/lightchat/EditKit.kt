package bd.desertfox.lightchat

/** Item 11: edit → regenerate. Editing a sent user message drops it and
 *  everything after it from the conversation and puts the text back in the
 *  input box; sending then re-runs the stream from that point. The pure
 *  part lives here so the JVM suite can pin the truncation and the
 *  attachment-keeping behaviour. */
object EditKit {
    /** Remove [m] and everything after it from [messages]; return the
     *  (content, attachments) to re-send, or null when the message is not
     *  in [messages]. */
    fun truncateForEdit(messages: MutableList<Msg>, m: Msg): Pair<String, List<Att>>? {
        val idx = messages.indexOf(m)
        if (idx < 0) return null
        val atts = ArrayList(m.atts)
        while (messages.size > idx) messages.removeAt(idx)
        return m.content to atts
    }
}
