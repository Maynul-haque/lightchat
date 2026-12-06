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
    val stats = java.util.concurrent.ConcurrentHashMap<String, Stats>()
    fun log(msg: String) {}
    fun stat(id: String): Stats = stats.getOrPut(id) { Stats() }
    fun provider(id: String): Provider? { for (p in providers) if (p.id == id) return p; return null }
    fun defaultProvider(): Provider? {
        settings.defaultProviderId.let { if (it.isNotEmpty()) provider(it)?.let { p -> return p } }
        return providers.firstOrNull { it.enabled }
    }
}
