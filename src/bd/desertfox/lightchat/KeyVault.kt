package bd.desertfox.lightchat

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** P0-2: provider API keys are encrypted at rest.
 *
 *  On disk (config.json) keys are stored as "enc1:" + base64(iv || ciphertext),
 *  AES-256/GCM with a key held in the Android Keystore, so a leaked config.json
 *  or backup file no longer yields usable API keys. Keys stay plaintext in
 *  memory — every request needs the real key for the Authorization header —
 *  but nothing plaintext is ever serialized again. Legacy plaintext values
 *  load unchanged (decrypt passes them through) and are encrypted on the
 *  next save, so a v1.2.9 config.json migrates on first run.
 *
 *  unifiedKey (the LAN server access key) is protected the same way. */
object KeyVault {
    const val PREFIX = "enc1:"
    private const val KEY_ALIAS = "lightchat.vault"
    private const val IV_LEN = 12

    interface Impl { fun enc(plain: String): String; fun dec(data: String): String }

    @Volatile private var impl: Impl? = null
    @Volatile private var tried = false

    /** Wire the real Keystore vault; called once from Store.load on Android. */
    fun init() {
        if (tried) return
        tried = true
        impl = try { KeystoreVault() } catch (e: Throwable) {
            TraceLog.log("vault", "keystore unavailable: " + e.javaClass.simpleName)
            null
        }
    }

    /** Test hook: swap the vault backend (JVM tests use a fake). */
    fun forceImpl(i: Impl?) { impl = i; tried = true }

    fun encrypt(s: String): String {
        if (s.isBlank() || s.startsWith(PREFIX)) return s
        // P0-2: an encrypt failure must never hand plaintext back to be saved.
        val v = impl
        if (v == null) {
            // No backend wired. Before init()/forceImpl ever ran (pure-JVM
            // tests and scripts) there is no keystore to consult and the
            // legacy passthrough keeps those runs honest; once the vault HAS
            // been tried and is missing, fail closed: the key is dropped
            // rather than written to disk in the clear.
            if (!tried) return s
            TraceLog.log("vault", "no keystore \u2014 refusing to save key in plaintext (P0-2)")
            return ""
        }
        return try { PREFIX + v.enc(s) } catch (e: Throwable) {
            TraceLog.log("vault", "encrypt failed \u2014 key NOT saved in plaintext (P0-2)")
            ""
        }
    }

    fun decrypt(s: String): String {
        if (!s.startsWith(PREFIX)) return s // legacy plaintext or blank
        val v = impl ?: return ""
        return try { v.dec(s.substring(PREFIX.length)) } catch (e: Throwable) {
            TraceLog.log("vault", "decrypt failed — key unreadable on this device")
            ""
        }
    }

    fun isEncrypted(s: String): Boolean = s.startsWith(PREFIX)

    private class KeystoreVault : Impl {
        private fun key(): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            return gen.generateKey()
        }

        override fun enc(plain: String): String {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key())
            val iv = c.iv
            val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
            val out = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, out, 0, iv.size)
            System.arraycopy(ct, 0, out, iv.size, ct.size)
            return android.util.Base64.encodeToString(out, android.util.Base64.NO_WRAP)
        }

        override fun dec(data: String): String {
            val raw = android.util.Base64.decode(data, android.util.Base64.NO_WRAP)
            if (raw.size <= IV_LEN) throw IllegalArgumentException("short blob")
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, IV_LEN))
            return String(c.doFinal(raw, IV_LEN, raw.size - IV_LEN), Charsets.UTF_8)
        }
    }
}
