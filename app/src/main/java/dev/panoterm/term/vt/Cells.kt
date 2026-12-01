package dev.panoterm.term.vt

/*
 * Cell content and attribute encoding. A port of xterm.js 6.0.0 common/buffer/Constants.ts,
 * AttributeData.ts and CellData.ts (MIT), bit for bit, so buffers can be compared directly
 * with xterm.js in the differential tests.
 *
 * content: bits 0-20 code point, 21 "combined" (text kept in a side table), 22-23 width.
 * fg:      bits 0-23 color, 24-25 color mode, 26 inverse, 27 bold, 28 underline, 29 blink,
 *          30 invisible, 31 strikethrough.
 * bg:      bits 0-23 color, 24-25 color mode, 26 italic, 27 dim, 28 has-extended, 29 protected,
 *          30 overline.
 */
internal object Content {
    const val CODEPOINT_MASK = 0x1FFFFF
    const val IS_COMBINED_MASK = 0x200000
    const val HAS_CONTENT_MASK = 0x3FFFFF
    const val WIDTH_MASK = 0xC00000
    const val WIDTH_SHIFT = 22
}

internal object Attr {
    const val PCOLOR_MASK = 0xFF
    const val RED_SHIFT = 16
    const val GREEN_SHIFT = 8
    const val CM_MASK = 0x3000000
    const val CM_DEFAULT = 0
    const val CM_P16 = 0x1000000
    const val CM_P256 = 0x2000000
    const val CM_RGB = 0x3000000
    const val RGB_MASK = 0xFFFFFF
}

internal object Fg {
    const val INVERSE = 0x4000000
    const val BOLD = 0x8000000
    const val UNDERLINE = 0x10000000
    const val BLINK = 0x20000000
    const val INVISIBLE = 0x40000000
    const val STRIKETHROUGH = 0x80000000.toInt()
}

internal object Bg {
    const val ITALIC = 0x4000000
    const val DIM = 0x8000000
    const val HAS_EXTENDED = 0x10000000
    const val PROTECTED = 0x20000000
    const val OVERLINE = 0x40000000
}

internal object Ext {
    const val UNDERLINE_STYLE = 0x1C000000
    const val VARIANT_OFFSET = 0xE0000000.toInt()
}

internal object Underline {
    const val NONE = 0
    const val SINGLE = 1
    const val DOUBLE = 2
    const val CURLY = 3
    const val DOTTED = 4
    const val DASHED = 5
}

/** Underline style / color and OSC 8 link id: only stored for cells that have them. */
internal class ExtendedAttrs(private var extRaw: Int = 0, var urlId: Int = 0) {
    var ext: Int
        get() = if (urlId != 0) (extRaw and Ext.UNDERLINE_STYLE.inv()) or (underlineStyle shl 26) else extRaw
        set(v) { extRaw = v }
    var underlineStyle: Int
        get() = if (urlId != 0) Underline.DASHED else (extRaw and Ext.UNDERLINE_STYLE) shr 26
        set(v) { extRaw = (extRaw and Ext.UNDERLINE_STYLE.inv()) or ((v shl 26) and Ext.UNDERLINE_STYLE) }
    var underlineColor: Int
        get() = extRaw and (Attr.CM_MASK or Attr.RGB_MASK)
        set(v) { extRaw = (extRaw and (Attr.CM_MASK or Attr.RGB_MASK).inv()) or (v and (Attr.CM_MASK or Attr.RGB_MASK)) }

    fun clone() = ExtendedAttrs(extRaw, urlId)
    fun isEmpty() = underlineStyle == Underline.NONE && urlId == 0
}

internal open class AttributeData {
    var fg = 0
    var bg = 0
    var extended = ExtendedAttrs()

    open fun clone(): AttributeData = AttributeData().also { it.fg = fg; it.bg = bg; it.extended = extended.clone() }

    fun isInverse() = fg and Fg.INVERSE != 0
    fun isBold() = fg and Fg.BOLD != 0
    fun isUnderline() = (hasExtendedAttrs() && extended.underlineStyle != Underline.NONE) || fg and Fg.UNDERLINE != 0
    fun isBlink() = fg and Fg.BLINK != 0
    fun isInvisible() = fg and Fg.INVISIBLE != 0
    fun isItalic() = bg and Bg.ITALIC != 0
    fun isDim() = bg and Bg.DIM != 0
    fun isStrikethrough() = fg and Fg.STRIKETHROUGH != 0
    fun isProtected() = bg and Bg.PROTECTED != 0
    fun isOverline() = bg and Bg.OVERLINE != 0
    fun hasExtendedAttrs() = bg and Bg.HAS_EXTENDED != 0
    fun updateExtended() {
        bg = if (extended.isEmpty()) bg and Bg.HAS_EXTENDED.inv() else bg or Bg.HAS_EXTENDED
    }
    fun getUnderlineStyle(): Int =
        if (fg and Fg.UNDERLINE != 0) (if (bg and Bg.HAS_EXTENDED != 0) extended.underlineStyle else Underline.SINGLE) else Underline.NONE

    companion object {
        fun fromColorRGB(r: Int, g: Int, b: Int) = ((r and 255) shl Attr.RED_SHIFT) or ((g and 255) shl Attr.GREEN_SHIFT) or (b and 255)
    }
}

/** One cell read out of a line (reused while iterating, like xterm's CellData). */
internal class CellData : AttributeData() {
    var content = 0
    var combinedData = ""

    fun isCombined() = content and Content.IS_COMBINED_MASK != 0
    fun getWidth() = content shr Content.WIDTH_SHIFT
    fun getChars(): String = when {
        content and Content.IS_COMBINED_MASK != 0 -> combinedData
        content and Content.CODEPOINT_MASK != 0 -> String(Character.toChars(content and Content.CODEPOINT_MASK))
        else -> ""
    }
    fun getCode(): Int =
        if (isCombined()) combinedData[combinedData.length - 1].code else content and Content.CODEPOINT_MASK

    override fun clone(): CellData = CellData().also {
        it.content = content; it.fg = fg; it.bg = bg; it.extended = extended; it.combinedData = combinedData
    }

    companion object {
        /** xterm's CellData.fromCharData([0, '', 1, 0]): the empty cell (width 1, no code point). */
        fun nullCell() = CellData().also { it.content = 1 shl Content.WIDTH_SHIFT }
        fun whitespaceCell() = CellData().also { it.content = (1 shl Content.WIDTH_SHIFT) or 32 }
    }
}

internal val DEFAULT_ATTR_DATA = AttributeData()
