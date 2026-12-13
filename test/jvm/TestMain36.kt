package bd.desertfox.lightchat

/** Round 2, Group D: P1-6 (LAN TLS cert — DER OID/UTCTime/SAN/EKU fixes make
 *  the generated certificate parse under the JDK's own X.509 parser), P1-7
 *  (x-api-key accepted alongside Authorization), P1-8 (the accept loop exits
 *  when its socket closes — no post-stop CPU spin) and P1-9 (header caps +
 *  request deadline). */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) { if (ok) pass++ else { fail++; println("FAIL $name") } }

    // ---- P1-6: the generated self-signed cert parses and carries SAN + EKU ----
    run {
        val kpg = java.security.KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val cert = try { TlsKit.selfSign(kpg.generateKeyPair()) } catch (e: Exception) {
            ck("P1-6: selfSign throws (root cause not fixed): " + e.message, false)
            return@run
        }
        ck("P1-6: cert parses under the JDK X.509 parser", true)
        val subj = cert.subjectX500Principal.name
        ck("P1-6: subject CN is LightChat LAN", subj.contains("LightChat LAN"))
        val sans = try { cert.subjectAlternativeNames } catch (e: Exception) { null }
        ck("P1-6: SAN present", sans != null && sans.size >= 2)
        ck("P1-6: SAN carries localhost", sans?.any { it.size > 1 && it[1] == "localhost" } == true)
        val eku = try { cert.extendedKeyUsage } catch (e: Exception) { null }
        ck("P1-6: serverAuth EKU present", eku?.contains("1.3.6.1.5.5.7.3.1") == true)
        ck("P1-6: validity window sane (notAfter after now)",
            cert.notAfter.time > System.currentTimeMillis())
        // reparsing the DER a second time must also succeed (well-formed TLV chain)
        var ok2 = false
        try { java.security.cert.CertificateFactory.getInstance("X.509")
            .generateCertificate(cert.encoded.inputStream()); ok2 = true } catch (e: Exception) {}
        ck("P1-6: DER re-parse succeeds", ok2)
    }

    // ---- P1-7: matchKey unchanged, and x-api-key is accepted in headers ----
    run {
        val old = Store.settings.unifiedKey
        Store.settings.unifiedKey = "unittestkey01"
        ck("P1-7: Bearer unified key matches", LanServer.matchKey("Bearer unittestkey01") == "unified")
        ck("P1-7: bare unified key matches", LanServer.matchKey("unittestkey01") == "unified")
        ck("P1-7: wrong key rejected", LanServer.matchKey("Bearer nope") == null)
        ck("P1-7: empty rejected", LanServer.matchKey("") == null)

        fun hdrs(raw: String) = LanServer.readHeaders(
            java.io.ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)),
            System.currentTimeMillis() + 10_000)
        val h1 = hdrs("POST /v1/messages HTTP/1.1\r\nx-api-key: sk-ant-x\r\nContent-Length: 5\r\n\r\n")
        ck("P1-7: x-api-key accepted", h1.auth == "sk-ant-x")
        val h2 = hdrs("POST /v1/messages HTTP/1.1\r\nx-api-key: sk-ant-x\r\nAuthorization: Bearer unittestkey01\r\n\r\n")
        ck("P1-7: Authorization wins over x-api-key", h2.auth == "Bearer unittestkey01")
        val h3 = hdrs("POST /v1/chat/completions HTTP/1.1\r\nAuthorization: unittestkey01\r\n\r\n")
        ck("P1-7: bare Authorization still works", h3.auth == "unittestkey01")
        ck("P1-7: Content-Length parsed", h1.contentLength == 5)
        Store.settings.unifiedKey = old
    }

    // ---- P1-9: header caps and the request deadline ----
    run {
        fun hdrsDead(raw: String, deadline: Long) = LanServer.readHeaders(
            java.io.ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8)), deadline)
        val many = (1..150).joinToString("") { "X-H$it: b\r\n" } + "\r\n"
        var threw = false
        try { hdrsDead(many, System.currentTimeMillis() + 10_000) } catch (e: IllegalStateException) { threw = true }
        ck("P1-9: >100 header lines rejected", threw)
        val fat = (1..90).joinToString("") { "X-Pad$it: " + "x".repeat(360) + "\r\n" } + "\r\n"
        threw = false
        try { hdrsDead(fat, System.currentTimeMillis() + 10_000) } catch (e: IllegalStateException) { threw = true }
        ck("P1-9: >32 KB header block rejected", threw)
        threw = false
        try { hdrsDead("A: b\r\n\r\n", System.currentTimeMillis() - 1) }
        catch (e: IllegalStateException) { threw = true }
        ck("P1-9: expired deadline rejected", threw)
        val normal = hdrsDead("POST /x HTTP/1.1\r\nContent-Length: 3\r\n\r\n",
            System.currentTimeMillis() + 10_000)
        ck("P1-9: normal headers still parse", normal.contentLength == 3)
    }

    // ---- P1-8: accept loop exits when its socket closes (no spin) ----
    run {
        val ss = java.net.ServerSocket(0)
        val th = Thread { LanServer.acceptLoop(ss) }
        th.isDaemon = true
        th.start()
        Thread.sleep(150)
        val c = try { java.net.Socket("127.0.0.1", ss.localPort) } catch (e: Exception) { null }
        c?.close()
        ss.close()
        th.join(3000)
        ck("P1-8: accept loop exits once its socket closes", !th.isAlive)
    }

    println("TestMain36 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
