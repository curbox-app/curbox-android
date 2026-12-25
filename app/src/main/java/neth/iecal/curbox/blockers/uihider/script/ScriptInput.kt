package neth.iecal.curbox.blockers.uihider.script

import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.TimeInterval
import neth.iecal.curbox.utils.activeWindow

/** What the user picks for a [ScriptInput], which also decides the picker the app shows. */
enum class InputKind(val keyword: String) {
    APPS("apps"),
    WORDS("words"),
    SCHEDULE("schedule"),
    TIME("time"),
    NUMBER("number"),
    TOGGLE("toggle"),
    CHOICE("choice"),
    TEXT("text")
}

/**
 * A dynamic variable: the script declares it and the user picks its value in the app, without
 * touching the code. Declared at the top level as `input name = kind("Label", ...)`.
 *
 * Whatever the kind, a picked value is stored as a list of strings, so it survives JSON unchanged:
 *  - apps: package names, words: the words
 *  - schedule: `09:00-17:00` for every day, or `mon 09:00-17:00` for a single day
 *  - time: `22:00`, number: `3`, toggle: `true` or `false`, choice and text: the text
 */
class ScriptInput private constructor(
    val name: String,
    val kind: InputKind,
    val label: String,
    /** What a [InputKind.CHOICE] can be. */
    val options: List<String>,
    val min: Int,
    val max: Int,
    /** For [InputKind.APPS]: the script also runs in the picked apps. */
    val runIn: Boolean,
    /**
     * Says that a longer list, wider schedule, higher number, or switch that is on only ever hides
     * more. Such a change skips the settings change delay.
     */
    val moreIsStricter: Boolean,
    private val declaredDefault: List<String>?
) {

    val default: List<String> = declaredDefault ?: when (kind) {
        InputKind.APPS, InputKind.WORDS -> emptyList()
        InputKind.SCHEDULE -> listOf("00:00-24:00")
        InputKind.TIME -> listOf("00:00")
        InputKind.NUMBER -> listOf(min.coerceAtLeast(0).coerceAtMost(max).toString())
        InputKind.TOGGLE -> listOf("false")
        InputKind.CHOICE -> options.take(1)
        InputKind.TEXT -> listOf("")
    }

    /** What the user picked, or the default when they picked nothing or it no longer fits. */
    fun resolve(picked: List<String>?): List<String> = picked?.takeIf(::isValid) ?: default

    /** True when the script can't do anything useful until the user picks something. */
    fun isMissing(values: List<String>): Boolean = declaredDefault == null &&
        (kind == InputKind.APPS || kind == InputKind.WORDS || kind == InputKind.TEXT) &&
        values.all(String::isBlank)

    /** The value the script sees. A schedule is `true` while the current time is inside it. */
    fun scriptValue(values: List<String>): Any? = when (kind) {
        InputKind.APPS, InputKind.WORDS -> values
        InputKind.SCHEDULE -> parseSchedule(values)?.activeWindow() != null
        InputKind.TIME -> parseMinutes(values.single())?.toDouble()
        InputKind.NUMBER -> values.single().toDouble()
        InputKind.TOGGLE -> values.single() == "true"
        InputKind.CHOICE, InputKind.TEXT -> values.single()
    }

    private fun isValid(values: List<String>): Boolean = when (kind) {
        InputKind.APPS, InputKind.WORDS -> true
        InputKind.SCHEDULE -> parseSchedule(values) != null
        InputKind.TIME -> values.size == 1 && parseMinutes(values[0])?.let { it < MINUTES_PER_DAY } == true
        InputKind.NUMBER -> values.size == 1 && values[0].toIntOrNull()?.let { it in min..max } == true
        InputKind.TOGGLE -> values.size == 1 && (values[0] == "true" || values[0] == "false")
        InputKind.CHOICE -> values.size == 1 && values[0] in options
        InputKind.TEXT -> values.size == 1
    }

    companion object {
        private const val MINUTES_PER_DAY = 24 * 60
        private val DAYS = listOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")
        private val COMMON_ARGS = setOf("default")
        private val EXTRA_ARGS = mapOf(
            InputKind.APPS to setOf("runIn", "moreIsStricter"),
            InputKind.WORDS to setOf("moreIsStricter"),
            InputKind.SCHEDULE to setOf("moreIsStricter"),
            InputKind.NUMBER to setOf("moreIsStricter", "min", "max"),
            InputKind.TOGGLE to setOf("moreIsStricter")
        )

        /** Reads a declaration. The app needs it without running the script, so it takes plain values only. */
        fun from(name: String, kindName: String, call: Expr.Call): ScriptInput {
            val line = call.line
            val kind = InputKind.values().find { it.keyword == kindName } ?: throw ScriptError(
                "unknown input '$kindName', use ${InputKind.values().joinToString(", ") { it.keyword }}", line
            )
            val label = call.args.firstOrNull()?.let(::plainValue) as? String
            if (label.isNullOrBlank()) throw ScriptError("$kindName() needs a label, such as $kindName(\"Label\")", line)

            val options = if (kind == InputKind.CHOICE) call.args.getOrNull(1)?.let(::asStrings).orEmpty() else emptyList()
            if (kind == InputKind.CHOICE && options.isEmpty()) {
                throw ScriptError("choice() needs a list, such as choice(\"Label\", [\"One\", \"Two\"])", line)
            }
            if (call.args.size > (if (kind == InputKind.CHOICE) 2 else 1)) {
                throw ScriptError("$kindName() has too many values", line)
            }
            val allowed = COMMON_ARGS + EXTRA_ARGS[kind].orEmpty()
            call.named.keys.find { it !in allowed }?.let { throw ScriptError("$kindName() has no '$it'", line) }

            val min = call.number("min") ?: 0
            val max = call.number("max") ?: Int.MAX_VALUE
            if (min > max) throw ScriptError("min can't be more than max", line)

            val default = call.named["default"]?.let(::asStrings)
            if (kind == InputKind.TIME && default == null) {
                throw ScriptError("time() needs a default, such as default=\"22:00\"", line)
            }
            return ScriptInput(
                name, kind, label, options, min, max,
                runIn = call.flag("runIn"),
                moreIsStricter = call.flag("moreIsStricter"),
                declaredDefault = default
            ).also {
                if (default != null && !it.isValid(default)) {
                    throw ScriptError("the default of '$name' is not a valid ${kind.keyword} value", line)
                }
            }
        }

        /** Null when any part can't be read. An empty list is a schedule that never starts. */
        fun parseSchedule(values: List<String>): AppTimeConfig? {
            val everyday = mutableListOf<TimeInterval>()
            val daily = mutableMapOf<Int, MutableList<TimeInterval>>()
            for (value in values) {
                val parts = value.trim().split(' ')
                val interval = parseInterval(parts.last()) ?: return null
                when (parts.size) {
                    1 -> everyday += interval
                    2 -> {
                        val day = DAYS.indexOf(parts[0].lowercase())
                        if (day == -1) return null
                        daily.getOrPut(day) { mutableListOf() } += interval
                    }
                    else -> return null
                }
            }
            if (everyday.isNotEmpty() && daily.isNotEmpty()) return null
            return AppTimeConfig(isEveryday = daily.isEmpty(), everydayIntervals = everyday, dailyIntervals = daily)
        }

        fun scheduleValues(config: AppTimeConfig): List<String> {
            fun text(interval: TimeInterval) =
                "${clock(interval.startHour, interval.startMinute)}-${clock(interval.endHour, interval.endMinute)}"
            if (config.isEveryday) return config.everydayIntervals.map(::text)
            return DAYS.indices.flatMap { day ->
                config.dailyIntervals[day].orEmpty().map { "${DAYS[day]} ${text(it)}" }
            }
        }

        fun clock(hour: Int, minute: Int): String = "%02d:%02d".format(java.util.Locale.ROOT, hour, minute)

        /** Minutes after midnight, or null when [clock] is not a time. */
        fun parseMinutes(clock: String): Int? {
            val parts = clock.split(':')
            val hour = parts.getOrNull(0)?.toIntOrNull() ?: return null
            val minute = parts.getOrNull(1)?.toIntOrNull() ?: return null
            if (parts.size != 2 || hour !in 0..24 || minute !in 0..59) return null
            return (hour * 60 + minute).takeIf { it <= MINUTES_PER_DAY }
        }

        private fun parseInterval(text: String): TimeInterval? {
            val parts = text.split('-')
            if (parts.size != 2) return null
            val start = parseMinutes(parts[0])?.takeIf { it < MINUTES_PER_DAY } ?: return null
            val end = parseMinutes(parts[1]) ?: return null
            return TimeInterval(start / 60, start % 60, end / 60, end % 60)
        }

        private fun plainValue(expr: Expr): Any? = when {
            expr is Expr.Literal -> expr.value
            expr is Expr.ListLiteral -> expr.elements.map(::plainValue)
            expr is Expr.Unary && expr.op == TokenType.MINUS -> -Values.asNumber(plainValue(expr.operand), expr.line)
            else -> throw ScriptError("an input can only use plain values, such as \"text\", 5, or a list", expr.line)
        }

        private fun asStrings(expr: Expr): List<String> = when (val value = plainValue(expr)) {
            is List<*> -> value.map(Values::stringify)
            else -> listOf(Values.stringify(value))
        }

        private fun Expr.Call.flag(name: String): Boolean = named[name]?.let { Values.isTruthy(plainValue(it)) } == true

        private fun Expr.Call.number(name: String): Int? = named[name]?.let { Values.asInt(plainValue(it), it.line) }
    }
}

/** The variables a parsed script asks the user for, in the order they are declared. */
fun List<Stmt>.inputs(): List<ScriptInput> = filterIsInstance<Stmt.Input>().map { it.input }
