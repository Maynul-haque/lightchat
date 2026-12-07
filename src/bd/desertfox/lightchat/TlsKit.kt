package bd.desertfox.lightchat

import android.util.Base64
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Calendar
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/** Wishlist item 8 (v1.3.0): self-signed TLS for the LAN server. Generates
 *  one RSA-2048 certificate (CN=LightChat LAN, O=DesertFox) on first use,
 *  keeps it in the app's private dir (the private key AES-encrypted through
 *  KeyVault) so the SHA-256 fingerprint stays stable across restarts and
 *  clients can pin it once, and builds the SSLContext the server socket runs
 *  on. The X.509 structure is hand-rolled DER — the app carries no extra
 *  dependency, in line with the lightweight goal. Android's platform
 *  KeyStore verifies the DER on load, so a malformed build fails fast in
 *  ensure() and the server falls back to plain HTTP. */
object TlsKit {
    private var cache: Material? = null

    class Material(val cert: X509Certificate, val key: java.security.PrivateKey,
                   val fingerprint: String)

    /** Loads (or generates) the cert material; null when TLS is unusable. */
    fun ensure(): Material? {
        cache?.let { return it }
        return try {
            val ctx = Store.appContext() ?: return null
            val dir = File(ctx.filesDir, "lan_tls")
            dir.mkdirs()
            val certF = File(dir, "lan.crt")
            val keyF = File(dir, "lan.key.enc")
            val kp: KeyPair
            val cert: X509Certificate
            if (certF.exists() && keyF.exists()) {
                cert = CertificateFactory.getInstance("X.509").generateCertificate(
                    pemBody(certF.readText()).inputStream()) as X509Certificate
                val pkcs8b64 = KeyVault.decrypt(keyF.readText().trim())
                if (pkcs8b64.isBlank()) { Store.log("tls key unreadable — regenerating"); certF.delete(); keyF.delete(); return ensure() }
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(pkcs8b64, Base64.NO_WRAP)))
                kp = KeyPair(cert.publicKey, priv)
            } else {
                val kpg = KeyPairGenerator.getInstance("RSA")
                kpg.initialize(2048)
                kp = kpg.generateKeyPair()
                cert = selfSign(kp)
                certF.writeText(pem("CERTIFICATE", cert.encoded))
                keyF.writeText(KeyVault.encrypt(Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP)))
                Store.log("tls: generated self-signed cert (10 years)")
            }
            val fp = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                .joinToString(":") { String.format("%02X", it) }
            val m = Material(cert, kp.private, fp)
            cache = m
            m
        } catch (e: Exception) {
            Store.log("tls kit: " + (e.message ?: e.javaClass.simpleName))
            null
        }
    }

    fun sslContext(): SSLContext? {
        val m = cache ?: ensure() ?: return null
        return try {
            val ks = java.security.KeyStore.getInstance("PKCS12")
            ks.load(null, null)
            ks.setKeyEntry("lan", m.key, CharArray(0), arrayOf(m.cert))
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, CharArray(0))
            val c = SSLContext.getInstance("TLS")
            c.init(kmf.keyManagers, null, SecureRandom())
            c
        } catch (e: Exception) {
            Store.log("tls context: " + (e.message ?: e.javaClass.simpleName))
            null
        }
    }

    /** SHA-256 of the cert's DER encoding — shown on the Server screen so a
     *  client can pin it without pulling the PEM off the phone. */
    fun fingerprint(): String = cache?.fingerprint ?: ensure()?.fingerprint ?: ""

    private fun selfSign(kp: KeyPair): X509Certificate {
        val pub = kp.public as java.security.interfaces.RSAPublicKey
        val now = Calendar.getInstance()
        val then = (now.clone() as Calendar).apply { add(Calendar.YEAR, 10) }
        val serial = BigInteger(63, SecureRandom())
        val spki = seq(
            seq(oid("1.2.840.113549.1.1.1"), NULLS),
            bitstring(seq(intOf(pub.modulus), intOf(pub.publicExponent))))
        val tbs = seq(
            tlv(0xA0, intOf(BigInteger.valueOf(2))),      // [0] EXPLICIT version v3
            intOf(serial),
            seq(oid("1.2.840.113549.1.1.11"), NULLS),     // sha256WithRSAEncryption
            name(),
            seq(utc(now), utc(then)),
            name(),
            spki)
        val sig = Signature.getInstance("SHA256withRSA")
            .apply { initSign(kp.private); update(tbs) }.sign()
        val der = seq(tbs, seq(oid("1.2.840.113549.1.1.11"), NULLS), bitstring(sig))
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(der.inputStream()) as X509Certificate
    }

    // ---- DER ----
    private val NULLS = byteArrayOf(0x05, 0x00)
    private fun len(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
        else -> byteArrayOf(0x82.toByte(), (n ushr 8).toByte(), (n and 0xFF).toByte())
    }
    private fun tlv(tag: Int, body: ByteArray): ByteArray =
        byteArrayOf(tag.toByte()) + len(body.size) + body
    private fun seq(vararg parts: ByteArray): ByteArray =
        tlv(0x30, parts.reduce { a, b -> a + b })
    private fun intOf(v: BigInteger): ByteArray = tlv(0x02, v.toByteArray())
    private fun bitstring(b: ByteArray): ByteArray = tlv(0x03, byteArrayOf(0) + b)
    private fun oid(dotted: String): ByteArray {
        val parts = dotted.split(".").map { it.toInt() }
        val out = ArrayList<Byte>()
        out.add(((parts[0] * 40) + parts[1]).toByte())
        for (p in parts.drop(2)) {
            var v = p
            val tmp = ArrayList<Byte>()
            tmp.add((v and 0x7F).toByte()); v = v ushr 7
            while (v > 0) { tmp.add(0, ((v and 0x7F) or 0x80).toByte()); v = v ushr 7 }
            out.addAll(tmp)
        }
        return out.toByteArray()
    }
    private fun name(): ByteArray {
        fun rdn(oidStr: String, value: String) = tlv(0x31, seq(
            tlv(0x06, oid(oidStr)), tlv(0x0C, value.toByteArray(Charsets.UTF_8))))
        return seq(rdn("2.5.4.10", "DesertFox"), rdn("2.5.4.3", "LightChat LAN"))
    }
    private fun utc(c: Calendar): ByteArray {
        val f = java.text.SimpleDateFormat("yyMMddHHmmss", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("GMT")
        return tlv(0x17, f.format(c.time).toByteArray(Charsets.US_ASCII))
    }

    private fun pem(label: String, der: ByteArray): String {
        val b64 = Base64.encodeToString(der, Base64.NO_WRAP)
        return "-----BEGIN " + label + "-----\n" +
            b64.chunked(64).joinToString("\n") + "\n-----END " + label + "-----\n"
    }
    private fun pemBody(pem: String): ByteArray {
        val body = pem.lines().filter { !it.startsWith("-----") }.joinToString("")
        return Base64.decode(body, Base64.NO_WRAP)
    }
}
