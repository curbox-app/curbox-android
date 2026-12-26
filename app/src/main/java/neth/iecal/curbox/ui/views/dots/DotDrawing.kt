package neth.iecal.curbox.ui.views.dots

/**
 * Dots that lie anywhere and differ in strength, made by the scripts in tools/dot-art.
 *
 * Each line is a row of dots, a quarter of a dp under the one before. A dot is a letter for the
 * steps it is to the right of the last one, counted from A, and a digit from 1 to 9 for its
 * strength. A plus skips 60 steps. A line with only a minus starts the next group at the top again,
 * and so does the next text.
 */
internal class DotDrawing(vararg texts: String) {
    val xs: FloatArray
    val ys: FloatArray
    val strength: FloatArray
    val group: IntArray
    val count get() = xs.size

    init {
        val xList = ArrayList<Float>()
        val yList = ArrayList<Float>()
        val strengthList = ArrayList<Float>()
        val groupList = ArrayList<Int>()
        var group = 0
        var row = 0
        for (line in texts.joinToString("-\n").lineSequence()) {
            if (line == "-") {
                group++
                row = 0
                continue
            }
            var column = -1
            for (char in line) {
                when (char) {
                    '+' -> column += 60
                    in '1'..'9' -> {
                        xList += column * STEP
                        yList += row * STEP
                        strengthList += (char - '0') / 9f
                        groupList += group
                    }
                    else -> column += char - 'A' + 1
                }
            }
            row++
        }
        xs = xList.toFloatArray()
        ys = yList.toFloatArray()
        strength = strengthList.toFloatArray()
        this.group = groupList.toIntArray()
    }

    private companion object {
        /** The size of a step in dp. */
        const val STEP = 0.25f
    }
}
