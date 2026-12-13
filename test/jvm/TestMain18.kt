package bd.desertfox.lightchat

/** Agent Instructions run (fork, Dec 2026): P0-1 the four search API keys are
 *  encrypted at rest (and legacy plaintext migrates), P0-2 KeyVault fails
 *  closed instead of saving plaintext, P0-3 a LAN TLS failure leaves the
 *  server stopped with a visible error instead of a silent HTTP fallback. */

fun main() {
    var n = 0; var ok = 0
    fun check(name: String, cond: Boolean) { n++; if (cond) ok++ else println("FAIL $name") }

    val fake = object : KeyVault.Impl {
        override fun enc(plain: String): String =
            java.util.Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8).reversedArray())
        override fun dec(data: String): String =
            String(java.util.Base64.getDecoder().decode(data).reversedArray(), Charsets.UTF_8)
    }
    KeyVault.forceImpl(fake)

    // P0-1: every search key is encrypted in Settings.toJson(), never plaintext.
    val s = Settings.from(org.json.JSONObject()
        .put("searchBraveKey", "brave-key-1").put("searchTavilyKey", "tavily-key-2")
        .put("searchSerperKey", "serper-key-3").put("searchExaKey", "exa-key-4")
        .put("unifiedKey", "lc-unified-9"))
    val j = s.toJson()
    val txt = j.toString()
    check("p0-1a brave encrypted", j.getString("searchBraveKey").startsWith("enc1:"))
    check("p0-1b no plaintext in json", !txt.contains("brave-key-1") &&
        !txt.contains("tavily-key-2") && !txt.contains("serper-key-3") && !txt.contains("exa-key-4"))
    check("p0-1c unified also encrypted", j.getString("unifiedKey").startsWith("enc1:"))
    val back = Settings.from(j)
    check("p0-1d roundtrip all four", back.searchBraveKey == "brave-key-1" &&
        back.searchTavilyKey == "tavily-key-2" && back.searchSerperKey == "serper-key-3" &&
        back.searchExaKey == "exa-key-4")
    check("p0-1e unified roundtrip", back.unifiedKey == "lc-unified-9")

    // P0-1 migration: a legacy plaintext config loads, next save encrypts it.
    val mig = Settings.from(org.json.JSONObject().put("searchTavilyKey", "plain-tavily-legacy"))
    check("p0-1f legacy plaintext loads", mig.searchTavilyKey == "plain-tavily-legacy")
    val resaved = mig.toJson()
    check("p0-1g legacy re-encrypted on save", resaved.getString("searchTavilyKey").startsWith("enc1:") &&
        !resaved.toString().contains("plain-tavily-legacy"))

    // P0-2: an encrypt failure must NOT return the plaintext.
    val boom = object : KeyVault.Impl {
        override fun enc(plain: String): String = throw IllegalStateException("boom")
        override fun dec(data: String): String = throw IllegalStateException("boom")
    }
    KeyVault.forceImpl(boom)
    check("p0-2a encrypt failure returns no plaintext", KeyVault.encrypt("sk-secret-z") == "")
    val broken = Settings.from(org.json.JSONObject().put("searchSerperKey", "sk-will-fail"))
    check("p0-2b save after failure has no plaintext", !broken.toJson().toString().contains("sk-will-fail"))
    KeyVault.forceImpl(null)
    check("p0-2c no vault after init = fail closed", KeyVault.encrypt("sk-no-vault") == "")
    KeyVault.forceImpl(fake)

    // P0-3: TLS failure leaves the server stopped, error visible on the screen.
    // P1-6: TLS bring-up is now OFF the caller's thread (the RSA keygen must
    // never run on the UI thread), so these asserts wait — bounded — for the
    // async outcome instead of racing it.
    LanServer.port = 39413
    Store.settings.unifiedKey = "lc-test-key-for-start"
    Store.settings.serverTls = true
    LanServer.start()
    var waited = 0
    while (LanServer.tlsStarting && waited < 5000) { Thread.sleep(50); waited += 50 }
    check("p0-3a tls failure -> server NOT running", !LanServer.isRunning())
    check("p0-3b tls failure -> visible error", LanServer.lastError?.contains("TLS") == true)
    Store.settings.serverTls = false
    LanServer.start()
    waited = 0
    while (!LanServer.isRunning() && waited < 5000) { Thread.sleep(50); waited += 50 }
    check("p0-3c plain HTTP still starts when TLS off", LanServer.isRunning())
    check("p0-3d success clears the error", LanServer.lastError == null)
    LanServer.stop()
    Store.settings.serverTls = false
    Store.settings.unifiedKey = ""

    println("TestMain18 TOTAL: $ok PASS, ${n - ok} FAIL")
    if (n - ok > 0) kotlin.system.exitProcess(1)
}
