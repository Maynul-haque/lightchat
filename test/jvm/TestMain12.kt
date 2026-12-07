package bd.desertfox.lightchat

/** Wishlist item 10: persistent memory — MemKit extract/memoryBlock. */
fun main() {
    var n = 0; var ok = 0
    fun check(name: String, cond: Boolean) { n++; if (cond) ok++ else println("FAIL $name") }

    // 1. a simple marker is stripped and returned
    run {
        val seen = HashSet<String>()
        val (t, fresh) = MemKit.extract("Hi!\n[[memory: user likes short replies]]\nBye", seen)
        check("simple-strip", t == "Hi!\n\nBye")
        check("simple-fresh", fresh == listOf("user likes short replies"))
    }
    // 2. marker split across chunks (extract re-run on the accumulated text)
    run {
        val seen = HashSet<String>()
        val (t1, _) = MemKit.extract("Sure. [[mem", seen)
        val (t2, f2) = MemKit.extract("Sure. [[memory: user's name is Fox]] done", seen)
        check("split-hidden-tail", t1 == "Sure. ")
        check("split-complete", t2 == "Sure.  done" && f2 == listOf("user's name is Fox"))
    }
    // 3. once seen, never returned again, but still stripped
    run {
        val seen = HashSet<String>()
        val (_, f1) = MemKit.extract("[[memory: a]] x", seen)
        val (t2, f2) = MemKit.extract("[[memory: a]] x", seen)
        check("seen-stripped", t2 == " x" && f2.isEmpty() && f1 == listOf("a"))
    }
    // 4. per-reply cap of MAX_PER_REPLY
    run {
        val seen = HashSet<String>()
        val raw = (1..6).joinToString(" ") { "[[memory: m$it]]" }
        val (_, fresh) = MemKit.extract(raw, seen)
        check("cap", fresh.size == MemKit.MAX_PER_REPLY && seen.size == MemKit.MAX_PER_REPLY)
        check("cap-stripped", !MemKit.extract(raw, seen).first.contains("[[memory"))
    }
    // 5. markers inside fenced code blocks survive untouched
    run {
        val seen = HashSet<String>()
        val raw = "text\n```\n[[memory: in fence]]\n```\n[[memory: outside]]\n"
        val (t, fresh) = MemKit.extract(raw, seen)
        check("fence-survives", t.contains("[[memory: in fence]]"))
        check("fence-outside-saved", fresh == listOf("outside") && !t.contains("[[memory: outside]]"))
    }
    // 6. empty marker text is dropped, whitespace trimmed
    run {
        val seen = HashSet<String>()
        val (t, fresh) = MemKit.extract("[[memory:   ]] and [[memory:  spaced  ]]", seen)
        check("empty-dropped", fresh == listOf("spaced") && t == " and ")
    }
    // 7. plain "[[" text that never becomes a marker stays visible
    run {
        val seen = HashSet<String>()
        val (t, fresh) = MemKit.extract("array index [[i]] is fine", seen)
        check("not-a-marker", t == "array index [[i]] is fine" && fresh.isEmpty())
    }
    // 8. no markers: text passes through byte-identical
    run {
        val seen = HashSet<String>()
        val raw = "just a reply\nwith lines\n"
        check("passthrough", MemKit.extract(raw, seen).first == raw && MemKit.extract(raw, seen).second.isEmpty())
    }
    // 9. memoryBlock: empty list → empty string; entries listed newest first, capped
    run {
        check("block-empty", MemKit.memoryBlock(emptyList()) == "")
        val es = (1..5).map { MemKit.Entry("id$it", "fact $it", it.toLong(), it.toLong()) }
        val b = MemKit.memoryBlock(es)
        check("block-newest-first", b.indexOf("fact 5") < b.indexOf("fact 1"))
        check("block-has-instructions", b.contains("[[memory:"))
        val big = (1..500).map { MemKit.Entry("id$it", "fact $it x".repeat(5), it.toLong(), it.toLong()) }
        check("block-capped", MemKit.memoryBlock(big).length < MemKit.INJECT_CHARS + 800 &&
            MemKit.memoryBlock(big).contains("older memories omitted"))
    }
    // 10. entry JSON round-trip
    run {
        val e = MemKit.Entry("abc", "likes tea", 5L, 9L)
        val e2 = MemKit.Entry.from(e.toJson())
        check("json-roundtrip", e2.id == "abc" && e2.text == "likes tea" && e2.createdAt == 5L && e2.updatedAt == 9L)
    }
    println("TestMain12 TOTAL: $ok PASS, ${n - ok} FAIL")
    if (ok != n) throw RuntimeException("test failures")
}
