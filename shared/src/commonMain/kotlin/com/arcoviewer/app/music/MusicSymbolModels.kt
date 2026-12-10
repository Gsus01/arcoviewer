package com.arcoviewer.app.music

import kotlinx.serialization.Serializable

@Serializable
enum class SymbolCategory(
    val displayName: String,
    val previewGlyphs: String,
) {
    BOWING("Cuerda / Arco", "∏  V  ,"),
    FINGERING("Digitaciones", "0  1  2  3  4  5"),
    DYNAMICS("Dinámicas", "pp  p  mp  mf  f  ff  sfz  <  >"),
    EXPRESSION("Alteraciones y expresión", "♯  ♭  ♮  𝄐  >"),
    SLURS("Ligaduras", "⌒  ⌣"),
    ;

    companion object {
        val DEFAULT_ENABLED: Set<SymbolCategory> = entries.toSet()
    }
}

@Serializable
enum class MusicSymbolKind(
    val modelLabel: String,
    val category: SymbolCategory,
    /** SMuFL codepoint in Bravura.otf, or null for geometric vector symbols (slur / hairpins). */
    val smuflGlyph: String?,
    /** Vertical size factor relative to drawn bounding box height when rendering SMuFL glyph. */
    val glyphScaleFactor: Float = 1.0f,
) {
    DOWN_BOW("down_bow", SymbolCategory.BOWING, "\uE610", 1.0f),
    UP_BOW("up_bow", SymbolCategory.BOWING, "\uE612", 1.0f),
    BREATH_MARK("breath_mark", SymbolCategory.BOWING, "\uE4CE", 0.95f),

    FINGER_0("finger_0", SymbolCategory.FINGERING, "\uED10", 1.0f),
    FINGER_1("finger_1", SymbolCategory.FINGERING, "\uED11", 1.0f),
    FINGER_2("finger_2", SymbolCategory.FINGERING, "\uED12", 1.0f),
    FINGER_3("finger_3", SymbolCategory.FINGERING, "\uED13", 1.0f),
    FINGER_4("finger_4", SymbolCategory.FINGERING, "\uED14", 1.0f),
    FINGER_5("finger_5", SymbolCategory.FINGERING, "\uED15", 1.0f),

    DYN_P("dyn_p", SymbolCategory.DYNAMICS, "\uE520", 1.0f),
    DYN_PP("dyn_pp", SymbolCategory.DYNAMICS, "\uE52B", 1.0f),
    DYN_MP("dyn_mp", SymbolCategory.DYNAMICS, "\uE52C", 1.0f),
    DYN_MF("dyn_mf", SymbolCategory.DYNAMICS, "\uE52D", 1.0f),
    DYN_F("dyn_f", SymbolCategory.DYNAMICS, "\uE522", 1.0f),
    DYN_FF("dyn_ff", SymbolCategory.DYNAMICS, "\uE52F", 1.0f),
    DYN_SFZ("dyn_sfz", SymbolCategory.DYNAMICS, "\uE539", 1.0f),
    CRESCENDO("crescendo", SymbolCategory.DYNAMICS, null, 1.0f),
    DIMINUENDO("diminuendo", SymbolCategory.DYNAMICS, null, 1.0f),

    SHARP("sharp", SymbolCategory.EXPRESSION, "\uE262", 1.05f),
    FLAT("flat", SymbolCategory.EXPRESSION, "\uE260", 1.05f),
    NATURAL("natural", SymbolCategory.EXPRESSION, "\uE261", 1.05f),
    FERMATA("fermata", SymbolCategory.EXPRESSION, "\uE4C0", 1.0f),
    ACCENT("accent", SymbolCategory.EXPRESSION, "\uE4A0", 0.95f),

    SLUR("slur", SymbolCategory.SLURS, null, 1.0f),
    ;

    val isGeometricSpan: Boolean
        get() = this == CRESCENDO || this == DIMINUENDO || this == SLUR

    companion object {
        val MODEL_CLASS_ORDER: List<MusicSymbolKind?> = listOf(
            DOWN_BOW,     // 0
            UP_BOW,       // 1
            BREATH_MARK,  // 2
            FINGER_0,     // 3
            FINGER_1,     // 4
            FINGER_2,     // 5
            FINGER_3,     // 6
            FINGER_4,     // 7
            FINGER_5,     // 8
            DYN_P,        // 9
            DYN_PP,       // 10
            DYN_MP,       // 11
            DYN_MF,       // 12
            DYN_F,        // 13
            DYN_FF,       // 14
            DYN_SFZ,      // 15
            CRESCENDO,    // 16
            DIMINUENDO,   // 17
            SHARP,        // 18
            FLAT,         // 19
            NATURAL,      // 20
            FERMATA,      // 21
            ACCENT,       // 22
            null,         // 23 = other_freehand (reject class)
        )
    }
}

/**
 * Recognized musical symbol stored in canonical page coordinates (page width = 1000f).
 */
@Serializable
data class MusicSymbolAnnotation(
    val id: String,
    val kind: MusicSymbolKind,
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
    val colorArgb: Int,
    val strokeWidth: Float = 3.2f,
    // Quadratic Bézier endpoints & control point (used for SLUR).
    val startX: Float = 0f,
    val startY: Float = 0f,
    val controlX: Float = 0f,
    val controlY: Float = 0f,
    val endX: Float = 0f,
    val endY: Float = 0f,
)
