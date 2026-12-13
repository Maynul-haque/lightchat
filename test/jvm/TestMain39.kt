package bd.desertfox.lightchat

/** Phase 2 Group G (UI/activities): the JVM-testable parts of P1-17..30.
 *  P1-24/P1-29: the new capped stream/bytes readers. P1-26: uniquifySaveTarget.
 *  P1-30: builtWith is a WeakHashMap. (P1-17/18/21/22/23/25/27 are Android-UI
 *  paths, verified by code inspection in the commit.) */
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.nio.file.Files

fun main() {
    var pass = 0; var fail = 0
    fun check(name: String, cond: Boolean, note: String = "") {
        if (cond) pass++ else fail++
        println((if (cond) "PASS " else "FAIL ") + name + (if (note.isNotBlank()) "  $note" else ""))
    }

    // ---------- P1-24/P1-29: Net.cappedStream / Net.cappedBytes ----------
    check("24a small text read identically",
        Net.cappedStream("hello".byteInputStream(), 1024) == "hello")
    check("24b over-cap stream refused (no truncation)",
        Net.cappedStream("abcdef".byteInputStream(), 3) == null)
    check("24c over-cap stream truncates when asked",
        Net.cappedStream("abcdef".byteInputStream(), 3, truncateToEnd = true) == "abc")
    check("24d empty stream reads as empty string",
        Net.cappedStream("".byteInputStream(), 1024) == "")
    val big = ByteArray(1024 * 1024 + 5) { 'x'.code.toByte() }
    val t0 = System.currentTimeMillis()
    check("24e 1 MB+5 stream aborted at a 1 MB cap",
        Net.cappedBytes(big.inputStream(), 1024 * 1024) == null,
        "took " + (System.currentTimeMillis() - t0) + " ms")
    val trunc = Net.cappedBytes(big.inputStream(), 1024 * 1024, truncateToEnd = true)
    check("24f truncated byte read is exactly the cap",
        trunc != null && trunc.size == 1024 * 1024)
    check("24g binary bytes survive round-trip",
        Net.cappedBytes(byteArrayOf(0, 1, 2, 255.toByte()).inputStream(), 16)
            ?.contentEquals(byteArrayOf(0, 1, 2, 255.toByte())) == true)

    // ---------- P1-26: saves never overwrite ----------
    val dir = Files.createTempDirectory("lc-save").toFile()
    check("26a fresh name returned as-is",
        uniquifySaveTarget(dir, "reply", "md").name == "reply.md")
    Files.write(java.io.File(dir, "reply.md").toPath(), byteArrayOf())
    check("26b existing name gets -2",
        uniquifySaveTarget(dir, "reply", "md").name == "reply-2.md")
    Files.write(java.io.File(dir, "reply-2.md").toPath(), byteArrayOf())
    check("26c -2 taken gets -3",
        uniquifySaveTarget(dir, "reply", "md").name == "reply-3.md")
    Files.write(java.io.File(dir, "notes.txt").toPath(), byteArrayOf())
    check("26d a different stem is unaffected",
        uniquifySaveTarget(dir, "notes", "md").name == "notes.md")

    // ---------- P1-30: builtWith no longer retains Activities ----------
    check("30a builtWith is a WeakHashMap",
        Ui::class.java.declaredFields.first { it.name == "builtWith" }
            .type == java.util.WeakHashMap::class.java)

    println("TestMain39 TOTAL: $pass PASS, $fail FAIL")
    if (fail > 0) kotlin.system.exitProcess(1)
}
