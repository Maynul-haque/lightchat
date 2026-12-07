package bd.desertfox.lightchat

import org.json.JSONObject
import kotlin.system.exitProcess

/** Wishlist item 8 (v1.3.0): per-client LAN keys + TLS setting persistence
 *  and the request auth matcher. Pure-JVM: KeyVault falls back to plaintext
 *  off-device, which round-trips identically. */
fun main() {
    var n = 0; var ok = 0
    fun check(name: String, cond: Boolean) { n++; if (cond) ok++ else println("FAIL $name") }

    // 1-2. ClientKey round-trips
    run {
        val k = ClientKey("id1", "My laptop", "lc-abcdef123456", 1700000000000L)
        val k2 = ClientKey.from(k.toJson())
        check("ck-roundtrip", k2.id == "id1" && k2.name == "My laptop" &&
            k2.key == "lc-abcdef123456" && k2.enabled)
    }
    run {
        val k3 = ClientKey("id2", "x", "lc-xyz", 1L, false)
        check("ck-disabled", !ClientKey.from(k3.toJson()).enabled)
    }
    // 3-4. Settings keeps clientKeys + serverTls
    run {
        val st = Settings("sys", "", "m")
        st.serverTls = true
        st.clientKeys.add(ClientKey("id1", "My laptop", "lc-abcdef123456", 1700000000000L))
        val st2 = Settings.from(st.toJson())
        check("settings-roundtrip", st2.serverTls && st2.clientKeys.size == 1 &&
            st2.clientKeys[0].key == "lc-abcdef123456" && st2.clientKeys[0].name == "My laptop")
    }
    run {
        val st3 = Settings.from(JSONObject())
        check("settings-default", !st3.serverTls && st3.clientKeys.isEmpty())
    }
    // 5-10. matchKey: unified (bearer + bare), per-client, disabled rejected,
    //       wrong key and blank rejected
    Store.settings.unifiedKey = "lc-unified0000000000000000"
    Store.settings.clientKeys.clear()
    Store.settings.clientKeys.add(ClientKey("c1", "Laptop", "lc-client1111111111111111", 1L))
    Store.settings.clientKeys.add(ClientKey("c2", "Off", "lc-client2222222222222222", 1L, false))
    check("match-unified-bearer", LanServer.matchKey("Bearer lc-unified0000000000000000") == "unified")
    check("match-unified-bare", LanServer.matchKey("lc-unified0000000000000000") == "unified")
    check("match-client", LanServer.matchKey("Bearer lc-client1111111111111111") == "Laptop")
    check("match-disabled-rejected", LanServer.matchKey("lc-client2222222222222222") == null)
    check("match-wrong-null", LanServer.matchKey("Bearer lc-nope") == null)
    check("match-empty-null", LanServer.matchKey("Bearer ") == null)

    println("TestMain15 TOTAL: $ok PASS, ${n - ok} FAIL")
    exitProcess(if (ok == n) 0 else 1)
}
