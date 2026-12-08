package bd.desertfox.lightchat

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * v1.3.9 item 44: RikkaHub-style PDF text parser — the app's only PDF text
 * path now (the old scan-the-bytes extractor was dropped at the user's call).
 *
 * What it does, in RikkaHub's spirit but much smaller:
 *  - Rebuilds the object table by scanning the file for "N 0 obj" bodies
 *    (xref tables and xref streams are never needed), and expands objects
 *    that live inside /ObjStm compressed object streams.
 *  - Finds /Type/Catalog, walks the /Pages tree and extracts ONE text block
 *    per page in true page order — so RagKit's page selection maps pages
 *    exactly instead of approximating from stream order.
 *  - Interprets the content streams (BT/ET, Td/TD/Tm/T*, Tj/TJ, Tf) and
 *    decodes strings through the page's fonts: simple fonts via WinAnsi/
 *    Latin-1 plus /Differences glyph names, composite (Type0) fonts via
 *    Identity-H / UCS-2 encodings and /ToUnicode CMaps (bfchar/bfrange).
 *    This is what the old extractor could not do: modern PDFs whose strings
 *    are glyph codes produced no readable text at all.
 *
 * Limits (honest): encrypted PDFs are still refused; CJK predefined CMaps
 * beyond UCS-2 are not decoded; reading order follows the content stream
 * with baseline heuristics, not full layout analysis. Returns null when
 * nothing readable is found — the caller then says so.
 */
object DocPdf {
    private const val MAX_INFLATED = 16 * 1024 * 1024
    private const val MAX_PAGES = 3000
    private const val MAX_DEPTH = 32
    private const val MAX_CMAP_RANGE = 65536

    // ---- public entry ----

    /** Per-page text of [bytes], in page-tree order; null when the PDF is
     *  encrypted, has no catalog/page tree, or yields no text at all. */
    fun pages(bytes: ByteArray, cap: Int): List<String>? {
        return try {
            if (indexOf(bytes, ENCRYPT_KW, 0) >= 0) return null
            val s = String(bytes, Charsets.ISO_8859_1)
            val objs = scanObjects(s, bytes)
            if (objs.isEmpty()) return null
            expandObjStm(objs)
            var catNum = -1
            for ((num, o) in objs) if (RE_CAT.containsMatchIn(o.dict)) { catNum = num; break }
            if (catNum < 0) return null
            val pagesNum = refNum(objs[catNum]!!.dict, "Pages") ?: return null
            val out = ArrayList<String>()
            val budget = intArrayOf(cap)
            val fontCache = HashMap<Int, Dec?>()
            walk(objs, pagesNum, null, out, 0, budget, fontCache)
            if (out.isEmpty()) return null
            var total = 0
            for (p in out) total += p.length
            if (total == 0) return null
            out
        } catch (e: Exception) {
            null
        }
    }

    // ---- object table ----

    private class PObj(val num: Int, val dict: String, val raw: ByteArray?)

    private val ENCRYPT_KW = "/Encrypt".toByteArray(Charsets.US_ASCII)
    private val RE_CAT = Regex("/Type\\s*/Catalog([^a-zA-Z]|$)")
    private val RE_PAGE = Regex("/Type\\s*/Page([^a-zA-Z]|$)")
    private val RE_PAGES = Regex("/Type\\s*/Pages([^a-zA-Z]|$)")
    private val RE_OBJ = Regex("(\\d+)\\s+\\d+\\s+obj")
    private val RE_REF = Regex("(\\d+)\\s+\\d+\\s+R")

    private fun scanObjects(s: String, bytes: ByteArray): HashMap<Int, PObj> {
        val objs = HashMap<Int, PObj>()
        var m = RE_OBJ.find(s)
        while (m != null) {
            val num = m.groupValues[1].toIntOrNull() ?: 0
            val bodyStart = m.range.last + 1
            val next = RE_OBJ.find(s, bodyStart)
            val limit = next?.range?.first ?: s.length
            var endObj = s.indexOf("endobj", bodyStart)
            if (endObj < 0 || endObj > limit) endObj = limit
            // "stream" keyword inside the object's own region — skip "endstream".
            var kw = -1
            var p = bodyStart
            while (p < endObj) {
                val i = s.indexOf("stream", p)
                if (i < 0 || i >= endObj) break
                if (i >= 3 && s[i - 3] == 'e' && s[i - 2] == 'n' && s[i - 1] == 'd') {
                    p = i + 6
                    continue
                }
                kw = i
                break
            }
            if (kw >= 0) {
                var dataStart = kw + 6
                if (dataStart + 1 < s.length && s[dataStart] == '\r' && s[dataStart + 1] == '\n') dataStart += 2
                else if (dataStart < s.length && (s[dataStart] == '\n' || s[dataStart] == '\r')) dataStart += 1
                val dataEnd = s.indexOf("endstream", dataStart).let { if (it < 0) endObj else it }
                val raw = if (dataEnd > dataStart) bytes.copyOfRange(dataStart, dataEnd) else null
                objs[num] = PObj(num, s.substring(bodyStart, kw), raw)
            } else {
                objs[num] = PObj(num, s.substring(bodyStart, endObj), null)
            }
            m = next
        }
        return objs
    }

    /** Objects can live compressed inside an /ObjStm; the header gives
     *  (objnum, offset) pairs and /First says where the bodies begin. */
    private fun expandObjStm(objs: HashMap<Int, PObj>) {
        val stm = objs.values.filter { it.raw != null && it.dict.contains("/ObjStm") }
        for (o in stm) {
            val content = inflate(o.raw!!) ?: continue
            val cs = String(content, Charsets.ISO_8859_1)
            val n = Regex("/N\\s+(\\d+)").find(o.dict)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val first = Regex("/First\\s+(\\d+)").find(o.dict)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (n <= 0 || first <= 0 || first > cs.length) continue
            val header = cs.substring(0, first).trim().split(Regex("\\s+"))
            val ints = ArrayList<Int>(n * 2)
            for (h in header) h.toIntOrNull()?.let { ints.add(it) }
            if (ints.size < n * 2) continue
            for (k in 0 until n) {
                val objNum = ints[2 * k]
                val start = first + ints[2 * k + 1]
                val end = if (k + 1 < n) first + ints[2 * k + 3] else cs.length
                if (start < 0 || start >= end || end > cs.length) continue
                objs[objNum] = PObj(objNum, cs.substring(start, end), null)
            }
        }
    }

    // ---- page tree ----

    private fun walk(objs: HashMap<Int, PObj>, num: Int, inheritedRes: String?,
                     out: ArrayList<String>, depth: Int, budget: IntArray,
                     fontCache: HashMap<Int, Dec?>) {
        if (depth > MAX_DEPTH || out.size > MAX_PAGES) return
        val o = objs[num] ?: return
        val d = o.dict
        when {
            RE_PAGES.containsMatchIn(d) -> {
                val res = resText(objs, d, inheritedRes)
                for (k in refList(d, "Kids")) walk(objs, k, res, out, depth + 1, budget, fontCache)
            }
            RE_PAGE.containsMatchIn(d) -> {
                val res = resText(objs, d, inheritedRes)
                out.add(pageText(objs, d, res, budget, fontCache))
            }
        }
    }

    /** The /Resources of a dict: an indirect ref, an inline dict, or the
     *  inherited one from the parent Pages node. */
    private fun resText(objs: HashMap<Int, PObj>, d: String, inherited: String?): String? {
        refNum(d, "Resources")?.let { return objs[it]?.dict }
        inlineDict(d, "Resources")?.let { return it }
        return inherited
    }

    private fun pageText(objs: HashMap<Int, PObj>, d: String, res: String?,
                         budget: IntArray, fontCache: HashMap<Int, Dec?>): String {
        val sb = StringBuilder()
        val fonts = HashMap<String, Dec>()
        if (res != null) {
            val fontText = inlineDict(res, "Font")
                ?: refNum(res, "Font")?.let { objs[it]?.dict }
            if (fontText != null) {
                for (m in Regex("/(\\w+)\\s+(\\d+)\\s+\\d+\\s+R").findAll(fontText)) {
                    val dec = fontDec(objs, m.groupValues[2].toInt(), fontCache)
                    if (dec != null) fonts[m.groupValues[1]] = dec
                }
            }
        }
        for (ref in refList(d, "Contents")) {
            if (budget[0] <= 0) break
            val c = objs[ref] ?: continue
            val raw = c.raw ?: continue
            val content: ByteArray? = if (c.dict.contains("/FlateDecode")) inflate(raw)
            else if (raw.size >= 2 && raw[0] == 'B'.code.toByte() && raw[1] == 'T'.code.toByte()) raw
            else null
            if (content != null) {
                val before = sb.length
                sb.append(interpret(String(content, Charsets.ISO_8859_1), fonts, budget))
                budget[0] -= (sb.length - before)
                if (sb.isNotEmpty() && sb[sb.length - 1] != '\n') sb.append('\n')
            }
        }
        return sb.toString()
    }

    // ---- small dict helpers ----

    private fun refNum(dict: String, key: String): Int? {
        return Regex("/" + key + "\\s+(\\d+)\\s+\\d+\\s+R").find(dict)
            ?.groupValues?.get(1)?.toIntOrNull()
    }

    /** Refs after /key — a single "R" or an array of them. */
    private fun refList(dict: String, key: String): List<Int> {
        val m = Regex("/" + key + "\\b").find(dict) ?: return emptyList()
        var i = m.range.last + 1
        while (i < dict.length && dict[i].isWhitespace()) i++
        if (i < dict.length && dict[i] == '[') {
            var j = dict.indexOf(']', i)
            if (j < 0) j = dict.length
            return RE_REF.findAll(dict.substring(i, j)).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        }
        return listOfNotNull(RE_REF.find(dict.substring(i, minOf(dict.length, i + 24)))
            ?.groupValues?.get(1)?.toIntOrNull())
    }

    /** The inline "<< ... >>" dict following /key, or null. */
    private fun inlineDict(dict: String, key: String): String? {
        val m = Regex("/" + key + "\\b").find(dict) ?: return null
        var i = m.range.last + 1
        while (i < dict.length && dict[i].isWhitespace()) i++
        if (i + 1 >= dict.length || dict[i] != '<' || dict[i + 1] != '<') return null
        val end = matchDict(dict, i)
        return if (end < 0) null else dict.substring(i, end)
    }

    /** Index just past the ">>" matching the "<<" at [start]. */
    private fun matchDict(s: String, start: Int): Int {
        var i = start
        var depth = 0
        while (i < s.length) {
            when (s[i]) {
                '<' -> if (i + 1 < s.length && s[i + 1] == '<') { depth++; i += 2 }
                     else { val e = s.indexOf('>', i + 1); i = if (e < 0) s.length else e + 1 }
                '>' -> if (i + 1 < s.length && s[i + 1] == '>') {
                        depth--; i += 2
                        if (depth == 0) return i
                     } else i++
                else -> i++
            }
        }
        return -1
    }

    // ---- fonts ----

    private abstract class Dec { abstract fun decode(b: ByteArray): String }

    /** Composite (Type0) font: two-byte codes. */
    private class Dec0(val map: Map<Int, String>?, val ucs2: Boolean) : Dec() {
        override fun decode(b: ByteArray): String {
            if (b.size < 2) return ""
            var data = b
            if (b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) data = b.copyOfRange(2, b.size)
            if (ucs2) {
                return if (data.size % 2 == 0) String(data, Charsets.UTF_16BE) else ""
            }
            val map = map ?: return ""
            val sb = StringBuilder()
            var i = 0
            while (i + 1 < data.size) {
                val cid = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
                sb.append(map[cid] ?: "")
                i += 2
            }
            return sb.toString()
        }
    }

    /** Simple font: one byte per glyph. */
    private class Dec1(val diffs: Array<String?>, val toUni: Map<Int, String>?) : Dec() {
        override fun decode(b: ByteArray): String {
            val sb = StringBuilder()
            for (x in b) {
                val c = x.toInt() and 0xFF
                if (toUni != null) { sb.append(toUni[c] ?: ""); continue }
                val g = diffs.getOrNull(c) ?: null
                if (g != null) { GLYPHS[g]?.let { sb.append(it) }; continue }
                when {
                    c in 32..126 -> sb.append(c.toChar())
                    c in 160..255 -> sb.append(c.toChar())
                    c in 9..13 -> sb.append(' ')
                    else -> CP1252[c]?.let { sb.append(it) }
                }
            }
            return sb.toString()
        }
    }

    /** Font decoders are cached per font object for the whole document. */
    private fun fontDec(objs: HashMap<Int, PObj>, num: Int,
                        cache: HashMap<Int, Dec?>): Dec? {
        if (cache.containsKey(num)) return cache[num]
        val dec: Dec? = try { buildDec(objs, num) } catch (e: Exception) { null }
        cache[num] = dec
        return dec
    }

    private fun buildDec(objs: HashMap<Int, PObj>, num: Int): Dec? {
        val o = objs[num] ?: return null
        val d = o.dict
        val toUni = refNum(d, "ToUnicode")?.let { cmapStream(objs, it) }
        if (d.contains("/Type0")) {
            val encName = Regex("/Encoding\\s*/([A-Za-z0-9+\\-]+)").find(d)?.groupValues?.get(1)
            val encRef = refNum(d, "Encoding")
            return when {
                encName != null && encName.startsWith("Identity") -> Dec0(toUni, false)
                encName != null && encName.contains("UCS2") -> Dec0(null, true)
                encRef != null -> Dec0(merge(cmapStream(objs, encRef), toUni), false)
                else -> Dec0(toUni, false)
            }
        }
        // Simple font: base encoding Latin-1 with the WinAnsi specials, plus
        // /Differences glyph-name overrides and an optional 1-byte ToUnicode.
        val diffs = parseDifferences(d)
        return Dec1(diffs, toUni)
    }

    private fun merge(a: Map<Int, String>?, b: Map<Int, String>?): Map<Int, String>? {
        if (a == null) return b
        if (b == null) return a
        val m = HashMap<Int, String>(a)
        m.putAll(b)
        return m
    }

    /** Parse a ToUnicode-style CMap stream into a code → text map. */
    private fun cmapStream(objs: HashMap<Int, PObj>, num: Int): Map<Int, String>? {
        val o = objs[num] ?: return null
        val raw = o.raw ?: return null
        val content = if (o.dict.contains("/FlateDecode")) inflate(raw) ?: return null else raw
        return parseCmap(String(content, Charsets.ISO_8859_1))
    }

    fun parseCmap(text: String): Map<Int, String> {
        val map = HashMap<Int, String>()
        var i = text.indexOf("beginbfchar")
        while (i >= 0) {
            val end = text.indexOf("endbfchar", i)
            val seg = text.substring(i, if (end < 0) text.length else end)
            for (m in Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>").findAll(seg)) {
                val src = hexInt(m.groupValues[1])
                val dst = utf16be(m.groupValues[2])
                if (src != null && dst.isNotEmpty()) map[src] = dst
            }
            i = if (end < 0) -1 else text.indexOf("beginbfchar", end)
        }
        i = text.indexOf("beginbfrange")
        while (i >= 0) {
            val end = text.indexOf("endbfrange", i)
            val seg = text.substring(i, if (end < 0) text.length else end)
            // <lo> <hi> <dstStart>
            for (m in Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>").findAll(seg)) {
                val lo = hexInt(m.groupValues[1]) ?: continue
                val hi = hexInt(m.groupValues[2]) ?: continue
                val dstHex = m.groupValues[3]
                if (hi - lo >= MAX_CMAP_RANGE) continue
                val dstBytes = hexBytes(dstHex) ?: continue
                for (c in lo..hi) {
                    map[c] = utf16beBytes(offsetLast(dstBytes, c - lo))
                }
            }
            // <lo> <hi> [<d1> <d2> ...]
            for (m in Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*\\[([^\\]]*)\\]").findAll(seg)) {
                val lo = hexInt(m.groupValues[1]) ?: continue
                val hi = hexInt(m.groupValues[2]) ?: continue
                if (hi - lo >= MAX_CMAP_RANGE) continue
                val list = Regex("<([0-9A-Fa-f]+)>").findAll(m.groupValues[3]).toList()
                for (k in list.indices) {
                    val dst = utf16be(list[k].groupValues[1])
                    if (dst.isNotEmpty()) map[lo + k] = dst
                }
            }
            i = if (end < 0) -1 else text.indexOf("beginbfrange", end)
        }
        return map
    }

    private fun parseDifferences(d: String): Array<String?> {
        val diffs = arrayOfNulls<String>(256)
        val m = Regex("/Differences\\b").find(d) ?: return diffs
        var i = m.range.last + 1
        while (i < d.length && d[i].isWhitespace()) i++
        if (i >= d.length || d[i] != '[') return diffs
        var j = d.indexOf(']', i)
        if (j < 0) j = d.length
        val seg = d.substring(i + 1, j)
        var code = -1
        for (tok in Regex("(-?\\d+)|/(\\w+)").findAll(seg)) {
            val num = tok.groupValues[1]
            if (num.isNotEmpty()) code = num.toIntOrNull() ?: code
            else {
                val name = tok.groupValues[2]
                if (code in 0..255) diffs[code] = name
                code++
            }
        }
        return diffs
    }

    // ---- content stream interpreter ----

    private class PName(val v: String)

    private fun interpret(s: String, fonts: Map<String, Dec>, budget: IntArray): String {
        val out = StringBuilder()
        val ops = ArrayList<Any?>()
        val tm = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)
        var size = 10f
        var tl = 12f
        var font: Dec? = null
        var lastF = Float.NaN
        var lastE = Float.NaN

        fun newline() {
            if (out.isNotEmpty() && out[out.length - 1] != '\n') out.append('\n')
            lastF = tm[5]
            lastE = tm[4]
        }

        fun show(b: ByteArray?) {
            if (b == null || b.isEmpty() || out.length >= budget[0]) return
            val text = (font ?: FALLBACK).decode(b)
            if (text.isEmpty()) return
            val e = tm[4]; val f = tm[5]
            var t = text
            if (out.isNotEmpty() && out[out.length - 1] == '\n') {
                t = t.trimStart(' ')
                if (t.isEmpty()) return
            } else if (out.isNotEmpty()) {
                when {
                    lastF.isNaN() -> {}
                    Math.abs(f - lastF) > 1.5f -> out.append('\n')
                    e - lastE > size * 0.25f -> if (out[out.length - 1] != ' ') out.append(' ')
                    else -> {}
                }
            }
            if (out.length + t.length > budget[0]) {
                val keep = Math.max(0, budget[0] - out.length)
                if (keep > 0) out.append(t, 0, keep)
                return
            }
            out.append(t)
            lastF = f
            lastE = e + t.length * size * 0.5f
        }

        var i = 0
        val n = s.length
        while (i < n) {
            if (out.length >= budget[0]) break
            val c = s[i]
            when {
                c == '%' -> { while (i < n && s[i] != '\n' && s[i] != '\r') i++ }
                c == '(' -> { val r = literalBytes(s, i); ops.add(r.first); i = r.second }
                c == '<' && i + 1 < n && s[i + 1] == '<' -> { ops.add("<"); i += 2 }
                c == '<' -> { val r = hexBytesAt(s, i); ops.add(r.first); i = r.second }
                c == '>' && i + 1 < n && s[i + 1] == '>' -> { popToMarker(ops, "<"); i += 2 }
                c == '[' -> { ops.add("["); i++ }
                c == ']' -> { ops.add(collectArray(ops)); i++ }
                c == '/' -> {
                    var j = i + 1
                    while (j < n && !isDelim(s[j])) j++
                    ops.add(PName(s.substring(i + 1, j)))
                    i = j
                }
                c == '-' || c == '+' || c == '.' || c in '0'..'9' -> {
                    var j = i
                    while (j < n && (s[j] in '0'..'9' || s[j] == '.' || s[j] == '-' || s[j] == '+')) j++
                    s.substring(i, j).toFloatOrNull()?.let { ops.add(it) }
                    i = j
                }
                c.isLetter() -> {
                    var j = i
                    while (j < n && !isDelim(s[j])) j++
                    val op = s.substring(i, j)
                    i = j
                    when (op) {
                        "BT" -> lastF = Float.NaN
                        "ET" -> newline()
                        "Tf" -> {
                            val sz = numAt(ops, 0); val nm = nameAt(ops, 1)
                            if (sz != null) size = sz
                            if (nm != null) font = fonts[nm]
                        }
                        "Tm" -> {
                            val f = numAt(ops, 0); val e = numAt(ops, 1); val dd = numAt(ops, 2)
                            val cc = numAt(ops, 3); val b = numAt(ops, 4); val a = numAt(ops, 5)
                            if (a != null && b != null && cc != null && dd != null &&
                                e != null && f != null) {
                                tm[0] = a; tm[1] = b; tm[2] = cc; tm[3] = dd; tm[4] = e; tm[5] = f
                            }
                        }
                        "Td" -> {
                            val ty = numAt(ops, 0); val tx = numAt(ops, 1)
                            if (tx != null && ty != null) {
                                tm[4] += tm[0] * tx + tm[2] * ty
                                tm[5] += tm[1] * tx + tm[3] * ty
                            }
                        }
                        "TD" -> {
                            val ty = numAt(ops, 0); val tx = numAt(ops, 1)
                            if (tx != null && ty != null) {
                                tl = -ty
                                tm[4] += tm[0] * tx + tm[2] * ty
                                tm[5] += tm[1] * tx + tm[3] * ty
                            }
                        }
                        "TL" -> { numAt(ops, 0)?.let { tl = it } }
                        "T*" -> { tm[5] -= tl; newline() }
                        "'" -> { val b = strAt(ops, 0); tm[5] -= tl; newline(); show(b) }
                        "\"" -> { val b = strAt(ops, 0); tm[5] -= tl; newline(); show(b) }
                        "Tj" -> show(strAt(ops, 0))
                        "TJ" -> {
                            val arr = arrAt(ops, 0)
                            if (arr != null) {
                                for (el in arr) {
                                    if (out.length >= budget[0]) break
                                    when (el) {
                                        is ByteArray -> show(el)
                                        is Float -> if (Math.abs(el) >= 150f &&
                                            out.isNotEmpty() && out[out.length - 1] != ' ' &&
                                            out[out.length - 1] != '\n') out.append(' ')
                                    }
                                }
                            }
                        }
                        "BI" -> { // inline image: skip its binary blob to the EI operator
                            val e = Regex("(^|[^A-Za-z])EI([^A-Za-z]|$)").find(s, i)?.range?.first ?: n
                            i = e
                            ops.clear()
                        }
                        else -> if (ops.size > 64) ops.clear()
                    }
                }
                else -> i++
            }
        }
        return out.toString()
    }

    // ---- operand-stack helpers ----

    private fun numAt(ops: List<Any?>, fromTop: Int): Float? {
        val idx = ops.size - 1 - fromTop
        if (idx < 0) return null
        return ops[idx] as? Float
    }

    private fun nameAt(ops: List<Any?>, fromTop: Int): String? {
        val idx = ops.size - 1 - fromTop
        if (idx < 0) return null
        return (ops[idx] as? PName)?.v
    }

    private fun strAt(ops: List<Any?>, fromTop: Int): ByteArray? {
        val idx = ops.size - 1 - fromTop
        if (idx < 0) return null
        return ops[idx] as? ByteArray
    }

    private fun arrAt(ops: List<Any?>, fromTop: Int): List<Any?>? {
        val idx = ops.size - 1 - fromTop
        if (idx < 0) return null
        return ops[idx] as? List<Any?>
    }

    private fun popToMarker(ops: ArrayList<Any?>, marker: String) {
        while (ops.isNotEmpty()) {
            if (ops.removeAt(ops.size - 1) == marker) return
        }
    }

    private fun collectArray(ops: ArrayList<Any?>): List<Any?> {
        val out = ArrayList<Any?>()
        while (ops.isNotEmpty()) {
            val v = ops.removeAt(ops.size - 1)
            if (v == "[") return out.reversed()
            out.add(v)
        }
        return out.reversed()
    }

    private fun isDelim(c: Char): Boolean =
        c.isWhitespace() || c == '(' || c == ')' || c == '<' || c == '>' ||
            c == '[' || c == ']' || c == '/' || c == '%'

    /** (...) literal string → raw bytes (font decoding happens later). */
    private fun literalBytes(s: String, start: Int): Pair<ByteArray, Int> {
        val bytes = ArrayList<Int>()
        var i = start + 1
        var depth = 1
        while (i < s.length && depth > 0) {
            val c = s[i]
            when {
                c == '\\' && i + 1 < s.length -> {
                    val nx = s[i + 1]
                    when (nx) {
                        'n' -> { bytes.add('\n'.code); i += 2 }
                        'r' -> { bytes.add('\r'.code); i += 2 }
                        't' -> { bytes.add('\t'.code); i += 2 }
                        'b' -> { bytes.add(8); i += 2 }
                        'f' -> { bytes.add(12); i += 2 }
                        '(' -> { bytes.add('('.code); i += 2 }
                        ')' -> { bytes.add(')'.code); i += 2 }
                        '\\' -> { bytes.add('\\'.code); i += 2 }
                        '\n' -> i += 2
                        '\r' -> i += if (i + 2 < s.length && s[i + 2] == '\n') 3 else 2
                        in '0'..'7' -> {
                            var v = 0; var j = i + 1; var k = 0
                            while (j < s.length && k < 3 && s[j] in '0'..'7') { v = v * 8 + (s[j] - '0'); j++; k++ }
                            bytes.add(v and 0xFF); i = j
                        }
                        else -> { bytes.add(nx.code and 0xFF); i += 2 }
                    }
                }
                c == '(' -> { depth++; bytes.add(c.code); i++ }
                c == ')' -> { depth--; if (depth > 0) bytes.add(c.code); i++ }
                else -> { bytes.add(c.code and 0xFF); i++ }
            }
        }
        val arr = ByteArray(bytes.size)
        for (k in bytes.indices) arr[k] = bytes[k].toByte()
        return Pair(arr, i)
    }

    /** <hex> string → raw bytes. */
    private fun hexBytesAt(s: String, start: Int): Pair<ByteArray, Int> {
        var i = start + 1
        val digits = StringBuilder()
        while (i < s.length && s[i] != '>') {
            if (!s[i].isWhitespace()) digits.append(s[i])
            i++
        }
        if (i >= s.length) return Pair(ByteArray(0), i)
        var hex = digits.toString()
        if (hex.length % 2 == 1) hex += "0"
        return Pair(hexBytes(hex) ?: ByteArray(0), i + 1)
    }

    private fun hexBytes(hex: String): ByteArray? {
        if (hex.isEmpty()) return ByteArray(0)
        val out = ByteArray(hex.length / 2)
        for (k in out.indices) {
            val v = hex.substring(k * 2, k * 2 + 2).toIntOrNull(16) ?: return null
            out[k] = v.toByte()
        }
        return out
    }

    private fun hexInt(hex: String): Int? = hex.toIntOrNull(16)

    /** Hex string → text as UTF-16BE (ToUnicode destination values). */
    private fun utf16be(hex: String): String {
        val b = hexBytes(hex) ?: return ""
        return utf16beBytes(b)
    }

    private fun utf16beBytes(b: ByteArray): String {
        if (b.size < 2) return ""
        return String(b, Charsets.UTF_16BE)
    }

    /** Add [delta] to the last two bytes (a UTF-16 code unit) of [b]. */
    private fun offsetLast(b: ByteArray, delta: Int): ByteArray {
        val out = b.copyOf()
        if (out.size < 2) return out
        var v = ((out[out.size - 2].toInt() and 0xFF) shl 8) or (out[out.size - 1].toInt() and 0xFF)
        v = (v + delta) and 0xFFFF
        out[out.size - 2] = ((v shr 8) and 0xFF).toByte()
        out[out.size - 1] = (v and 0xFF).toByte()
        return out
    }

    // ---- inflate + byte helpers ----

    private fun inflate(raw: ByteArray): ByteArray? {
        return inflateWith(raw, false) ?: inflateWith(raw, true)
    }

    private fun inflateWith(raw: ByteArray, nowrap: Boolean): ByteArray? {
        return try {
            val inf = Inflater(nowrap)
            inf.setInput(raw)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                if (out.size() > MAX_INFLATED) break
            }
            inf.end()
            val res = out.toByteArray()
            if (res.isEmpty()) null else res
        } catch (e: Exception) { null }
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray, from: Int): Int {
        outer@ for (i in from..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    /** /Differences glyph names seen in real PDFs, to Unicode. */
    private val GLYPHS: Map<String, Char> = mapOf(
        "agrave" to 'à', "aacute" to 'á', "acircumflex" to 'â', "atilde" to 'ã',
        "adieresis" to 'ä', "aring" to 'å', "ae" to 'æ', "ccedilla" to 'ç',
        "egrave" to 'è', "eacute" to 'é', "ecircumflex" to 'ê', "edieresis" to 'ë',
        "igrave" to 'ì', "iacute" to 'í', "icircumflex" to 'î', "idieresis" to 'ï',
        "ntilde" to 'ñ', "ograve" to 'ò', "oacute" to 'ó', "ocircumflex" to 'ô',
        "otilde" to 'õ', "odieresis" to 'ö', "oslash" to 'ø', "ugrave" to 'ù',
        "uacute" to 'ú', "ucircumflex" to 'û', "udieresis" to 'ü', "yacute" to 'ý',
        "ydieresis" to 'ÿ', "germandbls" to 'ß', "fi" to '\ufb01', "fl" to '\ufb02',
        "hyphen" to '-', "endash" to '–', "emdash" to '—',
        "quotesingle" to '\'', "quotedbl" to '"', "quoteleft" to '\u2018',
        "quoteright" to '\u2019', "quotedblleft" to '"', "quotedblright" to '"',
        "bullet" to '•', "ellipsis" to '…', "perthousand" to '‰',
        "registered" to '®', "copyright" to '©', "trademark" to '™',
        "degree" to '°', "plusminus" to '±', "multiply" to '×', "divide" to '÷',
        "mu" to 'μ', "Lslash" to 'Ł', "lslash" to 'ł', "OE" to 'Œ', "oe" to 'œ',
        "Scaron" to 'Š', "scaron" to 'š', "Zcaron" to 'Ž', "zcaron" to 'ž',
        "space" to ' ', "minus" to '-', "fraction" to '/'
    )

    /** The WinAnsi (cp1252) specials that Latin-1 does not cover. */
    private val CP1252: Map<Int, Char> = mapOf(
        0x80 to '€', 0x82 to '‚', 0x83 to 'ƒ', 0x84 to '„', 0x85 to '…',
        0x86 to '†', 0x87 to '‡', 0x88 to 'ˆ', 0x89 to '‰', 0x8A to 'Š',
        0x8B to '‹', 0x8C to 'Œ', 0x8E to 'Ž', 0x91 to '\u2018', 0x92 to '\u2019',
        0x93 to '"', 0x94 to '"', 0x95 to '•', 0x96 to '–', 0x97 to '—',
        0x98 to '˜', 0x99 to '™', 0x9A to 'š', 0x9B to '›', 0x9C to 'œ',
        0x9E to 'ž', 0x9F to 'Ÿ'
    )

    /** No usable font info: printable Latin-1, else dropped. */
    private val FALLBACK: Dec = object : Dec() {
        override fun decode(b: ByteArray): String {
            val sb = StringBuilder()
            for (x in b) {
                val c = x.toInt() and 0xFF
                when {
                    c in 32..126 -> sb.append(c.toChar())
                    c in 160..255 -> sb.append(c.toChar())
                    c in 9..13 -> sb.append(' ')
                }
            }
            return sb.toString()
        }
    }
}
