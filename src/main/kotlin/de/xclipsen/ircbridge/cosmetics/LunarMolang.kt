package de.xclipsen.ircbridge.cosmetics

// Adapted from Shizo cf5f06a9; original license: META-INF/licenses/shizo.txt.

import java.util.SplittableRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.truncate

/**
 * The MoLang subset Lunar's pet scripts use (eliotlash/Bedrock semantics): `;` programs,
 * `{}` blocks, if/else, return, assignment, `?:`, `??`, logic, comparisons, math.* in degrees
 * and user `lunar.*` functions. Names resolve to array slots at compile time; there are no
 * loops, strings or host access, and parse size, depth and call depth are bounded.
 */
internal class LunarMolang private constructor(private val functionSources: Map<String, Pair<List<String>, String>>) {
    private val slots = LinkedHashMap<String, Int>()
    private val temps = ArrayList<Int>()
    private val functions = HashMap<String, Function>()
    val slotCount get() = slots.size

    fun slot(key: String): Int = slots.getOrPut(key) {
        require(slots.size < MAX_SLOTS) { "too many MoLang variables" }
        if (key.startsWith("t.")) temps += slots.size
        slots.size
    }

    fun compile(source: String): Program = Parser(source, null).whole()

    /** Per player and cosmetic: persistent v./c./o. values plus the current queries. */
    inner class Frame(seed: Long) {
        val values = DoubleArray(slots.size.coerceAtLeast(1))
        val defined = BooleanArray(values.size)
        val queries = DoubleArray(LunarQueries.NAMES.size)
        val random = SplittableRandom(seed)
        internal var args = EMPTY
        internal var returned = false
        internal var returnValue = 0.0
        internal var hasLast = false
        internal var lastValue = 0.0
        internal var calls = 0

        fun set(key: String, value: Double) {
            val index = slots[key] ?: return
            values[index] = value
            defined[index] = true
        }

        fun run(program: Program): Double {
            for (index in temps) defined[index] = false
            calls = 0
            return program.execute(this)
        }
    }

    abstract class Node { abstract fun eval(f: Frame): Double }

    /**
     * eliotlash semantics: a program's value is its `return`, else its last expression
     * statement, else 0. Each program (a script, a function body or a `{}` block used as a value)
     * has its own statement context; `if` bodies share the enclosing one.
     */
    class Program internal constructor(private val statements: Array<Node>) {
        internal fun execute(f: Frame): Double {
            val returned = f.returned; val returnValue = f.returnValue; val hasLast = f.hasLast; val lastValue = f.lastValue
            f.returned = false
            f.hasLast = false
            runInline(statements, f)
            val result = if (f.returned) f.returnValue else if (f.hasLast) f.lastValue else 0.0
            f.returned = returned; f.returnValue = returnValue; f.hasLast = hasLast; f.lastValue = lastValue
            return if (result.isFinite()) result else 0.0
        }
    }

    private class Function(val arity: Int) { lateinit var body: Program }

    private inner class Parser(private val source: String, private val args: List<String>?) {
        private var i = 0
        private var depth = 0
        private var nodes = 0

        /** A complete source: trailing text is an error, never silently ignored. */
        fun whole(): Program = program().also { skip(); require(i == source.length) { "unexpected '${peek()}' in MoLang at $i" } }

        fun program(): Program = Program(statements())

        private fun statements(): Array<Node> {
            require(source.length <= MAX_SOURCE) { "MoLang source too long" }
            val statements = ArrayList<Node>()
            while (true) {
                skip()
                if (i >= source.length || peek() == '}') break
                statements += statement()
                // `if (...) {...}` and bare blocks may be followed directly by the next statement.
                if (!eat(';') && !endsWithBlock()) break
            }
            return statements.toTypedArray()
        }

        private fun statement(): Node {
            if (word("return")) { val value = expression(); return node { f -> f.returnValue = value.eval(f); f.returned = true; 0.0 } }
            if (word("if")) {
                expect('(')
                val condition = expression()
                expect(')')
                val then = inlineBlock()
                val otherwise = if (word("else")) (if (lookWord("if")) arrayOf(statement()) else inlineBlock()) else EMPTY_STATEMENTS
                return node { f -> runInline(if (condition.eval(f) != 0.0) then else otherwise, f); 0.0 }
            }
            val value = expression()
            return node { f -> value.eval(f).also { f.lastValue = it; f.hasLast = true } }
        }

        private fun inlineBlock(): Array<Node> {
            expect('{')
            val inner = nested { statements() }
            expect('}')
            return inner
        }

        /** A `{}` block used as a value runs as its own program. */
        private fun block(): Node {
            expect('{')
            val inner = nested { program() }
            expect('}')
            return node { f -> inner.execute(f) }
        }

        private fun expression(): Node = nested { assignment() }

        private fun assignment(): Node {
            val left = coalesce()
            skip()
            if (peek() == '=' && source.getOrNull(i + 1) != '=') {
                i++
                val value = assignment()
                val slot = (left as? Variable)?.slot ?: return value
                return node { f -> value.eval(f).also { f.values[slot] = it; f.defined[slot] = true } }
            }
            return left
        }

        private fun coalesce(): Node {
            var left = conditional()
            while (op("??")) {
                val first = left
                val right = conditional()
                left = if (first is Variable) node { f -> if (f.defined[first.slot]) f.values[first.slot] else right.eval(f) } else first
            }
            return left
        }

        private fun conditional(): Node {
            val condition = or()
            skip()
            if (peek() != '?' || source.getOrNull(i + 1) == '?') return condition
            i++
            val then = nested { assignment() }
            val otherwise = if (eat(':')) nested { assignment() } else null
            return node { f -> if (condition.eval(f) != 0.0) then.eval(f) else otherwise?.eval(f) ?: 0.0 }
        }

        private fun or(): Node {
            var left = and()
            while (op("||")) { val a = left; val b = and(); left = node { f -> if (a.eval(f) != 0.0 || b.eval(f) != 0.0) 1.0 else 0.0 } }
            return left
        }

        private fun and(): Node {
            var left = equality()
            while (op("&&")) { val a = left; val b = equality(); left = node { f -> if (a.eval(f) != 0.0 && b.eval(f) != 0.0) 1.0 else 0.0 } }
            return left
        }

        private fun equality(): Node {
            var left = comparison()
            while (true) {
                val a = left
                left = when {
                    op("==") -> comparison().let { b -> node { f -> if (a.eval(f) == b.eval(f)) 1.0 else 0.0 } }
                    op("!=") -> comparison().let { b -> node { f -> if (a.eval(f) != b.eval(f)) 1.0 else 0.0 } }
                    else -> return left
                }
            }
        }

        private fun comparison(): Node {
            var left = additive()
            while (true) {
                val a = left
                left = when {
                    op("<=") -> additive().let { b -> node { f -> if (a.eval(f) <= b.eval(f)) 1.0 else 0.0 } }
                    op(">=") -> additive().let { b -> node { f -> if (a.eval(f) >= b.eval(f)) 1.0 else 0.0 } }
                    op("<") -> additive().let { b -> node { f -> if (a.eval(f) < b.eval(f)) 1.0 else 0.0 } }
                    op(">") -> additive().let { b -> node { f -> if (a.eval(f) > b.eval(f)) 1.0 else 0.0 } }
                    else -> return left
                }
            }
        }

        private fun additive(): Node {
            var left = multiplicative()
            while (true) {
                val a = left
                left = when {
                    op("+") -> multiplicative().let { b -> node { f -> a.eval(f) + b.eval(f) } }
                    op("-") -> multiplicative().let { b -> node { f -> a.eval(f) - b.eval(f) } }
                    else -> return left
                }
            }
        }

        private fun multiplicative(): Node {
            var left = unary()
            while (true) {
                val a = left
                left = when {
                    op("*") -> unary().let { b -> node { f -> a.eval(f) * b.eval(f) } }
                    op("/") -> unary().let { b -> node { f -> a.eval(f) / b.eval(f) } }
                    else -> return left
                }
            }
        }

        private fun unary(): Node {
            skip()
            return when {
                eat('!') -> nested { unary() }.let { a -> node { f -> if (a.eval(f) == 0.0) 1.0 else 0.0 } }
                eat('-') -> nested { unary() }.let { a -> node { f -> -a.eval(f) } }
                eat('+') -> nested { unary() }
                else -> primary()
            }
        }

        private fun primary(): Node {
            skip()
            val c = peek() ?: error("unexpected end of MoLang")
            if (c == '(') { i++; val inner = nested { assignment() }; expect(')'); return inner }
            if (c == '{') return block()
            if (c.isDigit() || c == '.') return number()
            val name = identifier()
            skip()
            if (peek() == '(') return call(name)
            return reference(name)
        }

        private fun number(): Node {
            val start = i
            while (peek()?.let { it.isDigit() || it == '.' } == true) i++
            val value = source.substring(start, i).toDoubleOrNull() ?: error("invalid MoLang number")
            if (peek() == 'f' || peek() == 'F') i++
            return node { value }
        }

        private fun reference(name: String): Node {
            val dot = name.indexOf('.')
            if (dot < 0) return Variable(slot("b.${name.lowercase()}"))
            val space = name.substring(0, dot).lowercase()
            val key = name.substring(dot + 1).lowercase()
            return when (space) {
                "q", "query" -> {
                    if (key == "anim_time") return node { f -> f.queries[LunarQueries.ANIM_TIME] }
                    // Like Lunar's MoLang runtime, a query it does not define reads 0.
                    val index = LunarQueries.NAMES.indexOf(key)
                    if (index < 0) node { 0.0 } else node { f -> f.queries[index] }
                }
                "v", "variable" -> Variable(slot("v.$key"))
                "c", "context" -> Variable(slot("c.$key"))
                "t", "temp" -> Variable(slot("t.$key"))
                "o", "option" -> Variable(slot("o.$key"))
                "readout" -> Variable(slot("r.$key"))
                "a", "arg" -> {
                    val index = args?.indexOf(key) ?: -1
                    require(index >= 0) { "unknown argument $key" }
                    node { f -> f.args.getOrElse(index) { 0.0 } }
                }
                "math" -> when (key) { "pi" -> node { PI }; else -> error("unsupported $name") }
                else -> error("unsupported MoLang namespace $space")
            }
        }

        private fun call(name: String): Node {
            expect('(')
            val arguments = ArrayList<Node>()
            skip()
            if (!eat(')')) {
                do { arguments += expression() } while (eat(','))
                expect(')')
            }
            val given = arguments.toTypedArray()
            val lower = name.lowercase()
            if (lower.startsWith("lunar.")) {
                val function = function(lower)
                val a = Array(function.arity) { given.getOrElse(it) { ZERO } }
                return node { f ->
                    require(++f.calls <= MAX_CALLS) { "MoLang call budget exceeded" }
                    val values = DoubleArray(a.size) { a[it].eval(f) }
                    val saved = f.args
                    f.args = values
                    try { function.body.execute(f) } finally { f.args = saved }
                }
            }
            val a = Array(3) { given.getOrElse(it) { ZERO } }
            return when (lower) {
                "math.sin" -> node { f -> sin(a[0].eval(f) * RAD) }
                "math.cos" -> node { f -> cos(a[0].eval(f) * RAD) }
                "math.asin" -> node { f -> asin(a[0].eval(f)) / RAD }
                "math.acos" -> node { f -> acos(a[0].eval(f)) / RAD }
                "math.atan" -> node { f -> atan(a[0].eval(f)) / RAD }
                "math.atan2" -> node { f -> atan2(a[0].eval(f), a[1].eval(f)) / RAD }
                "math.abs" -> node { f -> abs(a[0].eval(f)) }
                "math.ceil" -> node { f -> ceil(a[0].eval(f)) }
                "math.floor" -> node { f -> floor(a[0].eval(f)) }
                "math.round" -> node { f -> Math.round(a[0].eval(f)).toDouble() }
                "math.trunc" -> node { f -> truncate(a[0].eval(f)) }
                "math.sqrt" -> node { f -> sqrt(a[0].eval(f)) }
                "math.exp" -> node { f -> exp(a[0].eval(f)) }
                "math.ln" -> node { f -> ln(a[0].eval(f)) }
                "math.sign" -> node { f -> Math.signum(a[0].eval(f)) }
                "math.min_angle" -> node { f -> wrapDegrees(a[0].eval(f)) }
                "math.hermite_blend" -> node { f -> val t = a[0].eval(f); 3 * t * t - 2 * t * t * t }
                "math.pow" -> node { f -> a[0].eval(f).pow(a[1].eval(f)) }
                "math.mod" -> node { f -> a[0].eval(f) % a[1].eval(f) }
                "math.min" -> node { f -> minOf(a[0].eval(f), a[1].eval(f)) }
                "math.max" -> node { f -> maxOf(a[0].eval(f), a[1].eval(f)) }
                // eliotlash Random: () in [0,1), (max), (a, b) between them, (a, b, seed) seeded.
                "math.random" -> when (given.size) {
                    0 -> node { f -> f.random.nextDouble() }
                    1 -> node { f -> f.random.nextDouble() * a[0].eval(f) }
                    2 -> node { f -> val x = a[0].eval(f); val y = a[1].eval(f); minOf(x, y) + f.random.nextDouble() * (maxOf(x, y) - minOf(x, y)) }
                    else -> node { f -> val x = a[0].eval(f); val y = a[1].eval(f); minOf(x, y) + java.util.Random(a[2].eval(f).toLong()).nextDouble() * (maxOf(x, y) - minOf(x, y)) }
                }
                "math.random_integer" -> node { f -> val lo = a[0].eval(f); Math.round(lo + f.random.nextDouble() * (a[1].eval(f) - lo)).toDouble() }
                "math.clamp" -> node { f -> val v = a[0].eval(f); val lo = a[1].eval(f); val hi = a[2].eval(f); if (v < lo) lo else if (v > hi) hi else v }
                "math.lerp" -> node { f -> val s = a[0].eval(f); s + (a[1].eval(f) - s) * a[2].eval(f) }
                "math.lerprotate" -> node { f -> val s = a[0].eval(f); s + wrapDegrees(a[1].eval(f) - s) * a[2].eval(f) }
                else -> error("unsupported MoLang function $name")
            }
        }

        private fun function(name: String): Function {
            functions[name]?.let { return it }
            val (arguments, body) = functionSources[name] ?: error("unknown MoLang function $name")
            // Register before compiling so recursion resolves; the call budget bounds it at runtime.
            val function = Function(arguments.size).also { functions[name] = it }
            function.body = Parser(body, arguments).whole()
            return function
        }

        private fun identifier(): String {
            val start = i
            while (peek()?.let { it.isLetterOrDigit() || it == '_' || it == '.' } == true) i++
            require(i > start) { "unexpected '${peek()}' in MoLang" }
            return source.substring(start, i)
        }

        private fun <T> nested(parse: () -> T): T {
            require(++depth <= MAX_DEPTH) { "MoLang nested too deeply" }
            try { return parse() } finally { depth-- }
        }

        private fun node(body: (Frame) -> Double): Node {
            require(++nodes <= MAX_NODES) { "MoLang program too large" }
            return object : Node() { override fun eval(f: Frame) = body(f) }
        }

        private fun word(w: String): Boolean {
            if (!lookWord(w)) return false
            i += w.length
            return true
        }
        private fun lookWord(w: String): Boolean {
            skip()
            return source.startsWith(w, i, ignoreCase = true) && source.getOrNull(i + w.length)?.let { it.isLetterOrDigit() || it == '_' || it == '.' } != true
        }
        private fun op(o: String): Boolean {
            skip()
            if (!source.startsWith(o, i)) return false
            // Keep single-char operators from swallowing the start of a longer one.
            val next = source.getOrNull(i + o.length)
            if (o.length == 1 && (next == '=' || (o == "|" || o == "&") && next == o[0])) return false
            if ((o == "<" || o == ">") && next == '=') return false
            i += o.length
            return true
        }
        private fun endsWithBlock(): Boolean {
            var j = i - 1
            while (j >= 0 && source[j].isWhitespace()) j--
            return j >= 0 && source[j] == '}'
        }
        private fun eat(c: Char): Boolean { skip(); if (peek() != c) return false; i++; return true }
        private fun expect(c: Char) = require(eat(c)) { "expected '$c' in MoLang at $i" }
        private fun peek(): Char? = source.getOrNull(i)
        private fun skip() { while (peek()?.isWhitespace() == true) i++ }
    }

    private class Variable(val slot: Int) : Node() { override fun eval(f: Frame) = f.values[slot] }

    companion object {
        private const val MAX_SOURCE = 65_536
        private const val MAX_DEPTH = 64
        private const val MAX_NODES = 60_000
        private const val MAX_SLOTS = 4_096
        private const val MAX_CALLS = 4_096
        private const val RAD = PI / 180.0
        private val EMPTY = DoubleArray(0)
        private val EMPTY_STATEMENTS = emptyArray<Node>()
        private val ZERO = object : Node() { override fun eval(f: Frame) = 0.0 }

        private fun runInline(statements: Array<Node>, f: LunarMolang.Frame) {
            for (statement in statements) { if (f.returned) return; statement.eval(f) }
        }

        private fun wrapDegrees(d: Double): Double { val r = ((d + 180.0) % 360.0 + 360.0) % 360.0 - 180.0; return r }

        fun create(functions: Map<String, Pair<List<String>, String>>) = LunarMolang(functions.mapKeys { it.key.lowercase() })
    }
}
