package bd.desertfox.lightchat

import kotlin.system.exitProcess

/** TestMain112 - R1-B (Dec 16): P1-5 [[memory:]] markers are proposals
 *  that save only on a yes; P1-8 redaction of URL userinfo, cookies,
 *  quoted headers, presigned query params, auth/credential JSON,
 *  escaped-quote values, Bearer ~ tails and bare ghp_/AKIA/xox tokens. */
fun main() {
    var pass = 0
    var fail = 0
    fun ck(name: String, ok: Boolean, note: String = "") {
        if (ok) pass++ else { fail++; println("FAIL $name $note") }
    }
    try {
        // ---- P1-8: each leaked shape is masked, context survives.
        fun masked(name: String, line: String, secret: String) {
            val r = TraceLog.redact(line)
            ck(name, !r.contains(secret), r)
        }
        masked("p1-8 url userinfo",
            "GET https://alice:s3cr3tpass99@api.example.com/v1 failed", "s3cr3tpass99")
        ck("p1-8 url host survives",
            TraceLog.redact("GET https://alice:s3cr3tpass99@api.example.com/v1")
                .contains("api.example.com"))
        ck("p1-8 plain url untouched",
            TraceLog.redact("GET https://api.example.com/v1 ok")
                .contains("https://api.example.com/v1"))
        masked("p1-8 cookie", "Cookie: session=abc123session99; theme=dark", "abc123session99")
        masked("p1-8 cookie second pair",
            "Cookie: theme=dark; session=abc123session99", "abc123session99")
        masked("p1-8 set-cookie",
            "Set-Cookie: sid=zzz999888777; Path=/; HttpOnly", "zzz999888777")
        masked("p1-8 quoted authorization",
            "Authorization: \"tok-abcdef123456\"", "tok-abcdef123456")
        masked("p1-8 single-quoted x-api-key",
            "x-api-key: 'key-abcdef123456'", "key-abcdef123456")
        masked("p1-8 quoted bearer header",
            "Authorization: Bearer \"tok-abcdef123456\"", "tok-abcdef123456")
        masked("p1-8 presigned x-amz",
            "https://b.s3.amazonaws.com/k?X-Amz-Signature=deadbeefcafe1234&x=1",
            "deadbeefcafe1234")
        ck("p1-8 presigned other param survives",
            TraceLog.redact("https://h/k?X-Amz-Signature=deadbeefcafe1234&x=1")
                .contains("&x=1"))
        masked("p1-8 json auth", "{\"auth\":\"authvalue123456\"}", "authvalue123456")
        masked("p1-8 json credential",
            "{\"credential\":\"credvalue123456\"}", "credvalue123456")
        masked("p1-8 json private_key",
            "{\"private_key\":\"privvalue123456\"}", "privvalue123456")
        masked("p1-8 escaped quote tail",
            "{\"api_key\":\"abc\\\"tailsecret99\"}", "tailsecret99")
        masked("p1-8 assign escaped quote tail",
            "api_key=\"abc\\\"tailsecret99\" end", "tailsecret99")
        masked("p1-8 bearer tilde tail",
            "Bearer abcdef123456~tailsecret99 done", "tailsecret99")
        masked("p1-8 ghp token",
            "leaked ghp_1234567890abcdefghij1234 in body", "ghp_1234567890")
        masked("p1-8 github_pat token",
            "leaked github_pat_1234567890abcdefghij1234 in body", "github_pat_1234")
        masked("p1-8 akia token", "key AKIAIOSFODNN7EXAMPLE here", "AKIAIOSFODNN7")
        masked("p1-8 asia token", "key ASIAIOSFODNN7EXAMPLE here", "ASIAIOSFODNN7")
        masked("p1-8 xoxb token", "slack xoxb-1234567890-abcdefghij here", "xoxb-1234567890")
        masked("p1-8 session assign", "session=abc123session99 x", "abc123session99")
        masked("p1-8 auth assign", "auth=authvalue123456 x", "authvalue123456")
        masked("p1-8 credential assign", "credential=credvalue123456 x", "credvalue123456")
        // sanity: prose and short lookalikes are not shredded
        ck("p1-8 hotkey prose survives",
            TraceLog.redact("hotkey=test keyboard ok").contains("hotkey=test"))
        ck("p1-8 cookie prose survives",
            TraceLog.redact("cookie recipe ok").contains("cookie recipe"))
        ck("p1-8 short ghp lookalike survives",
            TraceLog.redact("ghp_short ok").contains("ghp_short"))

        // ---- P1-5: markers propose; only a yes saves, in order, and a
        // no/dismiss does not stop later proposals being asked.
        val asked = ArrayList<String>()
        val saved = ArrayList<String>()
        val answers = ArrayDeque(listOf(false, true, false))
        MemKit.promptSequentially(listOf("fact one", "fact two", "fact three"),
            ask = { mem, answer -> asked.add(mem); answer(answers.removeFirst()) },
            save = { saved.add(it) })
        ck("p1-5 asked all in order",
            asked == listOf("fact one", "fact two", "fact three"), asked.toString())
        ck("p1-5 only yes saved", saved == listOf("fact two"), saved.toString())
        val savedNone = ArrayList<String>()
        MemKit.promptSequentially(listOf("a", "b"),
            ask = { _, answer -> answer(false) }, save = { savedNone.add(it) })
        ck("p1-5 all denied saves none", savedNone.isEmpty())
        // extract() itself persists nothing; saving happens only via the
        // approved save callback.
        Store.memories.clear()
        val ex = MemKit.extract("hi\n[[memory: user likes tea]]\nbye",
            HashSet(), final = true)
        ck("p1-5 extract proposes", ex.second == listOf("user likes tea"), ex.toString())
        ck("p1-5 extract saves nothing", Store.memories.isEmpty())
        ck("p1-5 marker stripped from text", !ex.first.contains("[[memory"))
        MemKit.promptSequentially(ex.second,
            ask = { _, answer -> answer(true) },
            save = { Store.addMemory(it) })
        ck("p1-5 approved proposal saved",
            Store.memories.map { it.text } == listOf("user likes tea"),
            Store.memories.toString())
        Store.memories.clear()

    } catch (e: Throwable) {
        e.printStackTrace()
        fail++
    }
    println("TestMain112 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) exitProcess(1)
}
