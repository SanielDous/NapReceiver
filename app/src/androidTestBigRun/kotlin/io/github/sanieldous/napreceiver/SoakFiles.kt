package io.github.sanieldous.napreceiver

/**
 * How the soak judges the open files (e2e/big-run/README.md, "Soak bounds"), checked on made-up
 * counts by [SoakFilesTest]. The counts are compared per full cycle of the script (every kind of
 * outage once), the first with the last:
 * - the lowest count: what each alarm or outage leaves behind raises it;
 * - the highest count: what opens late in the last cycle, or only while the phone is awake, shows
 *   there alone.
 */
object SoakFiles {
    /** One sample: how many rounds of the script were over, all open files, and those that are not graphics. */
    data class Count(val rounds: Int, val open: Int, val withoutGraphics: Int)

    /** The bounds on the growth of the lowest and the highest count, and of the highest without graphics. */
    data class Bounds(val lowest: Int, val highest: Int?, val highestWithoutGraphics: Int?)

    /** With the screen off: measured 1 and 4 (runs 52958083632 and 52958102523). */
    val SCREEN_OFF = Bounds(lowest = 5, highest = 20, highestWithoutGraphics = null)

    /**
     * With the picture in the small window the emulator's graphics files swing: highest per cycle
     * 256, 279, 289 and 274, 270, 264, lowest up to 9 apart (runs 52937805354 and 52958121510). All
     * other files stay between 127 and 131, their highest per cycle 131, 130, 131 (run 52987138882),
     * so they get the narrow bound.
     */
    val SMALL_WINDOW = Bounds(lowest = 20, highest = null, highestWithoutGraphics = 5)

    /** A cycle holds the samples taken after its first round and before the next cycle's first round. */
    fun cycles(counts: List<Count>, rounds: Int, size: Int): List<List<Count>> =
        (0 until rounds / size)
            .map { cycle -> counts.filter { it.rounds in (cycle * size + 1)..((cycle + 1) * size) } }
            .filter { it.isNotEmpty() }

    fun describe(cycles: List<List<Count>>): String =
        "per cycle lowest ${cycles.map { c -> c.minOf { it.open } }}, highest ${cycles.map { c -> c.maxOf { it.open } }}, " +
            "without graphics highest ${cycles.map { c -> c.maxOf { it.withoutGraphics } }}"

    /** The broken bounds in words; none for fewer than two cycles, where nothing can be compared. */
    fun problems(cycles: List<List<Count>>, bounds: Bounds): List<String> {
        if (cycles.size < 2) return emptyList()
        return listOfNotNull(
            broken("lowest per cycle", cycles.map { c -> c.minOf { it.open } }, bounds.lowest),
            bounds.highest?.let { broken("highest per cycle", cycles.map { c -> c.maxOf { it.open } }, it) },
            bounds.highestWithoutGraphics?.let {
                broken("without graphics, highest per cycle", cycles.map { c -> c.maxOf { it.withoutGraphics } }, it)
            },
        )
    }

    private fun broken(what: String, perCycle: List<Int>, bound: Int): String? {
        val growth = perCycle.last() - perCycle.first()
        return "open files grew by $growth from the first full cycle of the script to the last ($what $perCycle, bound $bound)"
            .takeIf { growth > bound }
    }
}
