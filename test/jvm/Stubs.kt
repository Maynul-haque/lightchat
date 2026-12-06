package bd.desertfox.lightchat
object TraceLog {
    fun init(ctx: Any?) {}
    fun log(tag: String, msg: String) {}
    fun installCrashHandler() {}
}
object Attachments { fun buildContent(m: Msg): String = m.content }
object Store {
    val providers = ArrayList<Provider>()
    var settings = Settings("You are a helpful assistant.", "", "")
    fun log(msg: String) {}
    fun provider(id: String): Provider? { for (p in providers) if (p.id == id) return p; return null }
}
