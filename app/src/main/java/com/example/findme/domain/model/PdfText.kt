package com.example.findme.domain.model

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** A piece of text of a PDF page: where it starts, how big it is and what it says. Y grows upwards. */
data class PdfText(val x: Double, val y: Double, val size: Double, val width: Double, val text: String) {
    val center: Double get() = x + width / 2
}

/**
 * Reads the text of a PDF and its position, which is what a table needs. It covers the files that office
 * programs export (Flate streams, simple fonts, or fonts with a ToUnicode table). It does not
 * read scans, encrypted files or text inside form objects: those give no text or an [IllegalArgumentException].
 */
object PdfTextReader {
    const val MAX_BYTES = 5_000_000
    private const val MAX_INFLATED = 30_000_000
    private const val MAX_DEPTH = 40

    private data class Name(val value: String)
    private data class Ref(val number: Int)
    private data class Operator(val value: String)
    private class Text(val value: String)
    private class Entry(val value: Any?, val stream: ByteArray? = null)

    fun isPdf(bytes: ByteArray) = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1).contains("%PDF-")

    /** The text of each page, in the order it is drawn. */
    fun read(bytes: ByteArray): List<List<PdfText>> {
        require(isPdf(bytes)) { "El archivo no es un PDF." }
        require(bytes.size <= MAX_BYTES) { "El PDF pesa demasiado. Elige uno de menos de 5 MB." }
        return try {
            Document(bytes).pages()
        } catch (_: DataFormatException) {
            throw IllegalArgumentException("El PDF está dañado y no se pudo leer.")
        }
    }

    /** Splits PDF syntax into numbers, names, strings, arrays, dictionaries and operators. */
    private class Lexer(private val source: String, var position: Int = 0) {
        private object End
        private object CloseArray
        private object CloseDictionary

        val finished get() = position >= source.length

        /** The next value, or null at the end of the text. */
        fun next(): Any? = token(0).let { if (it === End) null else it }

        private fun token(depth: Int): Any? {
            require(depth < MAX_DEPTH) { "El PDF tiene una estructura que Near no admite." }
            skipBlanks()
            if (finished) return End
            return when (val char = source[position]) {
                '/' -> { position++; Name(word().replace(hexName) { it.groupValues[1].toInt(16).toChar().toString() }) }
                '(' -> Text(literal())
                '[' -> { position++; items(CloseArray, depth) }
                ']' -> { position++; CloseArray }
                '<' -> if (source.startsWith("<<", position)) {
                    position += 2
                    val items = items(CloseDictionary, depth)
                    (0 until items.size - 1 step 2).mapNotNull { i -> (items[i] as? Name)?.let { it.value to items[i + 1] } }.toMap()
                } else Text(hexadecimal())
                '>' -> if (source.startsWith(">>", position)) { position += 2; CloseDictionary } else { position++; Operator(">") }
                '{', '}', ')' -> { position++; Operator(char.toString()) }
                else -> word().let { it.toDoubleOrNull() ?: Operator(it) }
            }
        }

        private fun items(close: Any, depth: Int): List<Any?> {
            val items = mutableListOf<Any?>()
            while (true) {
                val item = token(depth + 1)
                if (item === close || item === End) return items
                if (item === CloseArray || item === CloseDictionary) continue
                if (item == Operator("R") && items.size >= 2 && items.last() is Double && items[items.size - 2] is Double) {
                    items.removeAt(items.lastIndex)
                    items += Ref((items.removeAt(items.lastIndex) as Double).toInt())
                } else items += item
            }
        }

        private fun skipBlanks() {
            while (!finished) {
                if (source[position] == '%') while (!finished && source[position] !in "\r\n") position++
                else if (source[position] in BLANKS) position++
                else return
            }
        }

        private fun word(): String {
            val start = position
            while (!finished && source[position] !in BLANKS && source[position] !in "()<>[]{}/%") position++
            return source.substring(start, position)
        }

        private fun literal(): String {
            position++
            var open = 1
            val out = StringBuilder()
            while (!finished) {
                val char = source[position++]
                when (char) {
                    '(' -> { open++; out.append(char) }
                    ')' -> if (--open == 0) return out.toString() else out.append(char)
                    '\\' -> if (!finished) when (val escaped = source[position++]) {
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        '\r' -> if (!finished && source[position] == '\n') position++
                        '\n' -> Unit
                        in '0'..'7' -> {
                            var code = escaped - '0'
                            var digits = 1
                            while (digits < 3 && !finished && source[position] in '0'..'7') { code = code * 8 + (source[position++] - '0'); digits++ }
                            out.append((code and 0xFF).toChar())
                        }
                        else -> out.append(escaped)
                    }
                    else -> out.append(char)
                }
            }
            return out.toString()
        }

        private fun hexadecimal(): String {
            val end = source.indexOf('>', position).let { if (it < 0) source.length else it }
            val digits = source.substring(position + 1, end).filter { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
            position = minOf(end + 1, source.length)
            return digits.chunked(2).joinToString("") { it.padEnd(2, '0').toInt(16).toChar().toString() }
        }

        private companion object {
            const val BLANKS = " \t\r\n\u000C\u0000"
            val hexName = Regex("#([0-9A-Fa-f]{2})")
        }
    }

    /** How the bytes of a font's strings become text, and how wide each one is for a size of 1. */
    private class Font(private val bytesPerCode: Int, private val unicode: Map<Int, String>, private val widths: Map<Int, Double>,
                       private val otherWidth: Double) {
        private fun codes(raw: String) = raw.chunked(bytesPerCode).map { code -> code.fold(0) { value, char -> value * 256 + char.code } }

        fun decode(raw: String) = codes(raw).joinToString("") { code ->
            unicode[code] ?: if (bytesPerCode == 1) String(byteArrayOf(code.toByte()), windows1252) else "\uFFFD"
        }

        fun width(raw: String) = codes(raw).sumOf { widths[it] ?: otherWidth }
    }

    private val unknownFont = Font(1, emptyMap(), emptyMap(), .5)

    private val windows1252 = charset("windows-1252")

    private class Document(private val bytes: ByteArray) {
        private val source = String(bytes, Charsets.ISO_8859_1)
        private val objects = linkedMapOf<Int, Entry>()
        private var inflated = 0

        init {
            require(!Regex("/Encrypt\\s*(\\d+\\s+\\d+\\s+R|<<)").containsMatchIn(source)) {
                "El PDF está protegido. Pide una copia sin contraseña ni restricciones."
            }
            val header = Regex("(\\d{1,9})\\s+\\d+\\s+obj\\b")
            var match = header.find(source)
            while (match != null) {
                val lexer = Lexer(source, match.range.last + 1)
                val value = lexer.next()
                val stream = (value as? Map<*, *>)?.let { stream(it, lexer) }
                objects[match.groupValues[1].toInt()] = Entry(value, stream)
                match = header.find(source, lexer.position)
            }
            objects.values.filter { it.dictionary["Type"] == Name("ObjStm") }.forEach(::unpack)
        }

        private val Entry.dictionary get() = value as? Map<*, *> ?: emptyMap<Any, Any>()

        /** The raw bytes after a dictionary, leaving the lexer behind them so their content is never scanned. */
        private fun stream(dictionary: Map<*, *>, lexer: Lexer): ByteArray? {
            val start = Regex("\\s*stream(\\r\\n|\\n|\\r)").matchAt(source, lexer.position)?.let { it.range.last + 1 } ?: return null
            val declared = (dictionary["Length"] as? Double)?.toInt()?.let { start + it }
                ?.takeIf { it in start..source.length && source.startsWith("endstream", source.skipBlanks(it)) }
            val end = declared ?: source.indexOf("endstream", start).let { if (it < 0) source.length else it }
            lexer.position = end
            return bytes.copyOfRange(start, end)
        }

        private fun String.skipBlanks(from: Int): Int {
            var at = from
            while (at < length && this[at].isWhitespace()) at++
            return at
        }

        private fun unpack(container: Entry) {
            val count = (container.dictionary["N"] as? Double)?.toInt() ?: return
            val first = (container.dictionary["First"] as? Double)?.toInt() ?: return
            val content = content(container) ?: return
            val index = Lexer(content)
            repeat(count) {
                val number = (index.next() as? Double)?.toInt() ?: return
                val offset = (index.next() as? Double)?.toInt() ?: return
                if (first + offset in content.indices) objects.putIfAbsent(number, Entry(Lexer(content, first + offset).next()))
            }
        }

        /** The decoded stream, or null if it uses a compression that text never does (images). */
        private fun content(entry: Entry): String? {
            val raw = entry.stream ?: return null
            val filters = when (val filter = resolve(entry.dictionary["Filter"])) {
                null -> emptyList()
                is List<*> -> filter.map(::resolve)
                else -> listOf(filter)
            }
            if (filters.any { it != Name("FlateDecode") } || filters.size > 1) return null
            return String(if (filters.isEmpty()) raw else inflate(raw), Charsets.ISO_8859_1)
        }

        private fun inflate(raw: ByteArray): ByteArray {
            val inflater = Inflater()
            try {
                inflater.setInput(raw)
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16_384)
                while (!inflater.finished()) {
                    val read = inflater.inflate(buffer)
                    if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                    inflated += read
                    require(inflated <= MAX_INFLATED) { "El PDF es demasiado grande para leerlo." }
                    out.write(buffer, 0, read)
                }
                return out.toByteArray()
            } finally { inflater.end() }
        }

        private fun resolve(value: Any?): Any? {
            var current = value
            repeat(MAX_DEPTH) { current = objects[(current as? Ref ?: return current).number]?.value }
            return null
        }

        private fun dictionary(value: Any?) = resolve(value) as? Map<*, *> ?: emptyMap<Any, Any>()

        fun pages(): List<List<PdfText>> = pageNumbers().mapNotNull { objects[it] }.map { page ->
            val contents = when (val target = resolve(page.dictionary["Contents"])) {
                is List<*> -> target
                else -> listOf(page.dictionary["Contents"])
            }
            val content = contents.mapNotNull { ref -> (ref as? Ref)?.let { objects[it.number] }?.let(::content) }.joinToString("\n")
            val fonts = dictionary(dictionary(inherited(page, "Resources"))["Font"])
                .entries.associate { (name, font) -> name.toString() to font(dictionary(font)) }
            draw(content, fonts)
        }

        private fun inherited(page: Entry, key: String): Any? {
            var node = page.dictionary
            repeat(MAX_DEPTH) {
                node[key]?.let { return it }
                node = dictionary(node["Parent"] ?: return null)
            }
            return null
        }

        /** Follows the page tree, since the file may store its pages in any order. */
        private fun pageNumbers(): List<Int> {
            val found = linkedSetOf<Int>()
            val visited = mutableSetOf<Int>()
            fun visit(ref: Any?) {
                val number = (ref as? Ref)?.number ?: return
                if (!visited.add(number) || visited.size > 2_000) return
                val node = dictionary(ref)
                if (node["Type"] == Name("Page")) found += number
                (resolve(node["Kids"]) as? List<*>)?.forEach(::visit)
            }
            objects.values.filter { it.dictionary["Type"] == Name("Catalog") }.forEach { visit(it.dictionary["Pages"]) }
            return found.toList()
        }

        private fun font(dictionary: Map<*, *>): Font {
            val composite = dictionary["Subtype"] == Name("Type0")
            val table = (dictionary["ToUnicode"] as? Ref)?.let { objects[it.number] }?.let(::content)
            val unicode = table?.let(::unicodeTable).orEmpty()
            if (composite) {
                val inner = dictionary((resolve(dictionary["DescendantFonts"]) as? List<*>)?.firstOrNull())
                return Font(2, unicode, compositeWidths(resolve(inner["W"]) as? List<*>), ((resolve(inner["DW"]) as? Double) ?: 1000.0) / 1000)
            }
            // Type 3 fonts measure in their own units instead of thousandths.
            val unit = ((resolve(dictionary["FontMatrix"]) as? List<*>)?.firstOrNull() as? Double) ?: .001
            val first = (resolve(dictionary["FirstChar"]) as? Double)?.toInt() ?: 0
            val widths = (resolve(dictionary["Widths"]) as? List<*>).orEmpty().mapIndexedNotNull { index, width ->
                (resolve(width) as? Double)?.takeIf { it > 0 }?.let { first + index to it * unit }
            }.toMap()
            return Font(1, unicode, widths, .5)
        }

        /** The list mixes "first [w1 w2 …]" and "first last w". */
        private fun compositeWidths(list: List<*>?): Map<Int, Double> {
            val widths = mutableMapOf<Int, Double>()
            val items = list.orEmpty().map(::resolve)
            var at = 0
            while (at + 1 < items.size) {
                val first = (items[at] as? Double)?.toInt() ?: break
                val next = items[at + 1]
                if (next is List<*>) {
                    next.forEachIndexed { index, width -> (resolve(width) as? Double)?.let { widths[first + index] = it / 1000 } }
                    at += 2
                } else {
                    val last = (next as? Double)?.toInt() ?: break
                    val width = (items.getOrNull(at + 2) as? Double) ?: break
                    for (code in first..minOf(last, 0xFFFF)) widths[code] = width / 1000
                    at += 3
                }
            }
            return widths
        }

        private fun unicodeTable(content: String): Map<Int, String> {
            fun code(text: Any?) = (text as? Text)?.value?.fold(0) { value, char -> value * 256 + char.code }
            fun unicode(text: Any?) = (text as? Text)?.value?.let { String(it.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_16BE) }
            val table = mutableMapOf<Int, String>()
            val lexer = Lexer(content)
            val operands = mutableListOf<Any?>()
            while (true) {
                val token = lexer.next() ?: break
                if (token !is Operator) { operands += token; continue }
                when (token.value) {
                    "endbfchar" -> operands.chunked(2).forEach { pair ->
                        if (pair.size == 2) code(pair[0])?.let { table[it] = unicode(pair[1]).orEmpty() }
                    }
                    "endbfrange" -> operands.chunked(3).forEach { range ->
                        if (range.size < 3) return@forEach
                        val from = code(range[0]) ?: return@forEach
                        val to = minOf(code(range[1]) ?: return@forEach, from + 0xFFFF)
                        val target = range[2]
                        for (value in from..to) table[value] = when (target) {
                            is List<*> -> unicode(target.getOrNull(value - from)).orEmpty()
                            else -> unicode(target).orEmpty().let { if (it.isEmpty()) it else it.dropLast(1) + (it.last() + (value - from)) }
                        }
                    }
                }
                operands.clear()
            }
            return table
        }

        /** Runs the operators that place text; everything else on the page is ignored. */
        private fun draw(content: String, fonts: Map<String, Font>): List<PdfText> {
            val out = mutableListOf<PdfText>()
            val lexer = Lexer(content)
            val operands = mutableListOf<Any?>()
            val saved = ArrayDeque<DoubleArray>()
            var page = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
            var line = page
            var leading = 0.0
            var size = 0.0
            var font = unknownFont
            var moved = true

            fun number(index: Int) = operands.getOrNull(index) as? Double ?: 0.0
            fun matrix() = DoubleArray(6) { number(it) }
            fun move(x: Double, y: Double) { line = multiply(doubleArrayOf(1.0, 0.0, 0.0, 1.0, x, y), line); moved = true }
            fun show(text: String, advance: Double) {
                if (text.isEmpty()) return
                val at = multiply(line, page)
                val width = advance * size * kotlin.math.hypot(at[0], at[1])
                val height = size * kotlin.math.hypot(at[2], at[3])
                val last = out.lastOrNull()
                val gap = if (last == null) 0.0 else at[4] - last.x - last.width
                when {
                    last == null -> out += PdfText(at[4], at[5], height, width, text)
                    // Text that follows without a new position continues the previous piece.
                    !moved -> out[out.lastIndex] = last.copy(text = last.text + text, width = last.width + width)
                    // Some programs place every letter on its own: those that touch are one piece.
                    kotlin.math.abs(at[5] - last.y) < height * .1 && gap > -height * .3 && gap < height * .2 ->
                        out[out.lastIndex] = last.copy(text = last.text + text, width = at[4] + width - last.x)
                    else -> out += PdfText(at[4], at[5], height, width, text)
                }
                moved = false
            }
            fun show(text: Text) = show(font.decode(text.value), font.width(text.value))

            while (true) {
                val token = lexer.next() ?: break
                if (token !is Operator) { operands += token; continue }
                when (token.value) {
                    "q" -> if (saved.size < 1_000) saved.addLast(page)
                    "Q" -> saved.removeLastOrNull()?.let { page = it }
                    "cm" -> page = multiply(matrix(), page)
                    "BT" -> { line = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0); moved = true }
                    "Tm" -> { line = matrix(); moved = true }
                    "Td" -> move(number(0), number(1))
                    "TD" -> { leading = -number(1); move(number(0), number(1)) }
                    "TL" -> leading = number(0)
                    "T*" -> move(0.0, -leading)
                    "Tf" -> { font = fonts[(operands.firstOrNull() as? Name)?.value] ?: unknownFont; size = number(1) }
                    "Tj" -> (operands.lastOrNull() as? Text)?.let(::show)
                    "'", "\"" -> { move(0.0, -leading); (operands.lastOrNull() as? Text)?.let(::show) }
                    "TJ" -> {
                        val parts = (operands.lastOrNull() as? List<*>).orEmpty()
                        show(parts.joinToString("") { part ->
                            when {
                                part is Text -> font.decode(part.value)
                                part is Double && part < -250 -> " " // A gap as wide as a space.
                                else -> ""
                            }
                        }, parts.sumOf { part -> if (part is Text) font.width(part.value) else -((part as? Double) ?: 0.0) / 1000 })
                    }
                    "ID" -> lexer.position = Regex("\\sEI\\s").find(content, lexer.position)?.let { it.range.last } ?: content.length
                }
                operands.clear()
            }
            return out
        }

        private fun multiply(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
            a[0] * b[0] + a[1] * b[2], a[0] * b[1] + a[1] * b[3],
            a[2] * b[0] + a[3] * b[2], a[2] * b[1] + a[3] * b[3],
            a[4] * b[0] + a[5] * b[2] + b[4], a[4] * b[1] + a[5] * b[3] + b[5])
    }
}
