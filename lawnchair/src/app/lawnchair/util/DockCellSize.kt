package app.lawnchair.util

import com.android.launcher3.folder.ClippedFolderIconLayoutRule.ICON_OVERLAP_FACTOR
import kotlin.math.ceil
import kotlin.math.roundToInt

object DockCellSize {
    /** Highest accepted value of the dock "Top padding" setting (150%). */
    const val MAX_TOP_FACTOR = 1.5f

    /**
     * Full-size dock cell. It leaves a margin above the icon for folder previews and dock backgrounds
     * (upstream Lawnchair #7580 for issue #7478).
     */
    @JvmStatic
    fun calculate(iconSize: Int, labelHeight: Int, showLabels: Boolean, minimumTouchSize: Int): Int {
        val base = ceil(iconSize * 2 * ICON_OVERLAP_FACTOR).toInt() - iconSize / 2
        val height = if (showLabels) base + labelHeight else base
        return maxOf(height, minimumTouchSize)
    }

    /**
     * Tightest dock cell that does not clip anything.
     *
     * The hotseat centers the icon itself in its cell and the label hangs below it, so with labels the room under
     * the icon must hold the gap and the text, and the cell mirrors that room above the icon.
     * Without labels, only the folder icon overlap is kept.
     *
     * @param labelHeight height of the label text
     * @param labelGap space between the icon and the label
     */
    @JvmStatic
    fun calculateCompact(
        iconSize: Int,
        labelHeight: Int,
        labelGap: Int,
        showLabels: Boolean,
        minimumTouchSize: Int,
    ): Int {
        val withOverlap = ceil(iconSize * ICON_OVERLAP_FACTOR).toInt()
        val height = if (showLabels) {
            maxOf(withOverlap, iconSize + 2 * (labelGap + labelHeight))
        } else {
            withOverlap
        }
        return maxOf(height, minimumTouchSize)
    }

    /**
     * Dock cell height for the "Top padding" setting: 0 gives the compact cell, 1 gives exactly the
     * full-size cell of [calculate], and other values (up to [MAX_TOP_FACTOR]) are interpolated.
     */
    @JvmStatic
    fun calculate(
        iconSize: Int,
        labelHeight: Int,
        labelGap: Int,
        showLabels: Boolean,
        minimumTouchSize: Int,
        topFactor: Float,
    ): Int {
        val full = calculate(iconSize, labelHeight, showLabels, minimumTouchSize)
        if (topFactor.isNaN() || topFactor == 1f) return full
        // The compact cell is never larger than the full-size one, whatever the label.
        val compact = minOf(calculateCompact(iconSize, labelHeight, labelGap, showLabels, minimumTouchSize), full)
        val factor = topFactor.coerceIn(0f, MAX_TOP_FACTOR)
        return (compact + (full - compact) * factor).roundToInt()
    }
}
