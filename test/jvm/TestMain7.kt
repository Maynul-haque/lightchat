package bd.desertfox.lightchat

/** P0-2 tests: keys are encrypted at rest, legacy plaintext still loads,
 *  and the logging surface never sees a raw key. */
fun main() {
    var pass = 0; var fail = 0
    fun ck(name: String, ok: Boolean) {
        if (ok) { pass++ } else { fail++; println("FAIL $name") }
    }
    // Fake vault: base64 of the reversed bytes — symmetric and deterministic.
    val fake = object : KeyVault.Impl {
        override fun enc(plain: String): String =
            java.util.Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8).reversedArray())
        override fun dec(data: String): String =
            String(java.util.Base64.getDecoder().decode(data).reversedArray(), Charsets.UTF_8)
    }
    KeyVault.forceImpl(fake)
    val enc = KeyVault.encrypt("sk-test-123")
    ck("kv-1 prefix", enc.startsWith("enc1:") && !enc.contains("sk-test-123"))
    ck("kv-2 roundtrip", KeyVault.decrypt(enc) == "sk-test-123")
    ck("kv-3 blank passthrough", KeyVault.encrypt("") == "" && KeyVault.encrypt(" ") == " ")
    ck("kv-4 already-encrypted untouched", KeyVault.encrypt(enc) == enc)
    ck("kv-5 legacy plaintext decrypts unchanged", KeyVault.decrypt("sk-legacy") == "sk-legacy")
    KeyVault.forceImpl(null)
    // P0-2: once the vault was wired (init/forceImpl ran) a missing backend
    // must fail closed — no plaintext passthrough on a real device.
    ck("kv-6 no vault after init = fail closed", KeyVault.encrypt("sk-x") == "" && KeyVault.decrypt("sk-y") == "sk-y")
    KeyVault.forceImpl(fake)

    // Provider JSON round trip: never emits plaintext, always restores the key.
    val p = Provider("p1", "Test", "https://api.test.com/v1", "sk-live-999")
    p.keys.add("sk-second-888"); p.syncKeyUsage()
    val j = p.toJson()
    val jtxt = j.toString()
    ck("kv-7 provider json has no plaintext", !jtxt.contains("sk-live-999") && !jtxt.contains("sk-second-888"))
    ck("kv-8 provider json marks encrypted", jtxt.contains("enc1:"))
    val back = Provider.from(j)
    ck("kv-9 provider roundtrip", back.keys[0] == "sk-live-999" && back.keys[1] == "sk-second-888")

    // Legacy config with a plain "apiKey" still loads (migration path).
    val legacy = org.json.JSONObject()
        .put("id", "p2").put("name", "Old").put("baseUrl", "https://old.test/v1")
        .put("apiKey", "sk-plain-legacy")
    val lp = Provider.from(legacy)
    ck("kv-10 legacy plaintext key loads", lp.keys[0] == "sk-plain-legacy")
    ck("kv-11 legacy re-saves encrypted", lp.toJson().toString().contains("enc1:") && !lp.toJson().toString().contains("sk-plain-legacy"))

    // Settings.unifiedKey is protected the same way.
    val s = Settings("sys", "", "")
    s.unifiedKey = "lan-secret-42"
    val stxt = s.toJson().toString()
    ck("kv-12 unifiedKey encrypted", stxt.contains("enc1:") && !stxt.contains("lan-secret-42"))
    ck("kv-13 unifiedKey roundtrip", Settings.from(s.toJson()).unifiedKey == "lan-secret-42")

    println("TestMain7 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
