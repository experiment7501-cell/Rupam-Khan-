package com.jarvis.assistant.data

import java.text.Normalizer

/**
 * Unicode compatibility & Instagram fancy-font normalizer shared by the Auto-Reply
 * sender sanitizer and ContactResolver.
 *
 * Pipeline order (strictly normalize FIRST, strip SECOND):
 * 1. Transliterate non-NFKD stylized letters (Unicode small-caps, boxed/squared/circled/
 *    parenthesized letters, and common Instagram fancy-font homoglyphs) to plain ASCII.
 * 2. Run `Normalizer.normalize(..., Normalizer.Form.NFKD)` so Mathematical Alphanumeric
 *    Symbols (e.g. `𝐏𝐑𝐚𝐯𝐚𝐭`, `𝓟𝓻𝓪𝓿𝓪𝓽`, `𝙿𝚁𝚊𝚟𝚊𝚝`), fullwidth letters, and precomposed
 *    accented Latin letters decompose cleanly to standard ASCII letters.
 * 3. Strip non-Indic combining diacritical marks (`\p{M}`) and invisible format chars
 *    without splitting words, while preserving native Indic/Bengali vowel matras (`\u0900-\u09FF`).
 * 4. Strip decorative symbols, emojis, punctuation (`[^\p{L}\p{N}\s'-]`), and decorative
 *    CJK/Kana wing characters (`彡`, `ツ`, `メ`) ONLY AFTER normalization.
 */
object UnicodeFancyFontNormalizer {

    // Non-NFKD Instagram small-caps, dotless Latin, and common stylized fancy-font homoglyphs
    // (explicitly excludes Indic/Bengali \u0900-\u09FF).
    private val NON_NFKD_FANCY_CHAR_MAP: Map<Int, Char> = mapOf(
        // Unicode Small Caps (used heavily by Instagram bio/name font generators)
        0x1D00 to 'a', // ᴀ
        0x0299 to 'b', // ʙ
        0x1D04 to 'c', // ᴄ
        0x1D05 to 'd', // ᴅ
        0x1D07 to 'e', // ᴇ
        0xA730 to 'f', // ꜰ
        0x0262 to 'g', // ɢ
        0x029C to 'h', // ʜ
        0x026A to 'i', // ɪ
        0x1D0A to 'j', // ᴊ
        0x1D0B to 'k', // ᴋ
        0x029F to 'l', // ʟ
        0x1D0D to 'm', // ᴍ
        0x0274 to 'n', // ɴ
        0x1D0F to 'o', // ᴏ
        0x1D18 to 'p', // ᴘ
        0x01EB to 'q', // ǫ
        0xA7AF to 'q', // ꞯ
        0x0280 to 'r', // ʀ
        0xA731 to 's', // ꜱ
        0x1D1B to 't', // ᴛ
        0x1D1C to 'u', // ᴜ
        0x1D20 to 'v', // ᴠ
        0x1D21 to 'w', // ᴡ
        0x028F to 'y', // ʏ
        0x1D22 to 'z', // ᴢ

        // Latin Extended / IPA stylized letters not decomposed by NFKD
        0x0131 to 'i', // ı (dotless i)
        0x0237 to 'j', // ȷ (dotless j)
        0x017F to 's', // ſ (long s)
        0x0110 to 'D', // Đ
        0x0111 to 'd', // đ
        0x0141 to 'L', // Ł
        0x0142 to 'l', // ł
        0x00D8 to 'O', // Ø
        0x00F8 to 'o', // ø
        0x0166 to 'T', // Ŧ
        0x0167 to 't', // ŧ
        0x0192 to 'f', // ƒ
        0x0251 to 'a', // ɑ
        0x0253 to 'b', // ɓ
        0x0257 to 'd', // ɗ
        0x025B to 'e', // ɛ
        0x0260 to 'g', // ɠ
        0x0261 to 'g', // ɡ
        0x0266 to 'h', // ɦ
        0x0268 to 'i', // ɨ
        0x026D to 'l', // ɭ
        0x0271 to 'm', // ɱ
        0x0272 to 'n', // ɲ
        0x0273 to 'n', // ɳ
        0x0275 to 'o', // ɵ
        0x027D to 'r', // ɽ
        0x027E to 'r', // ɾ
        0x0282 to 's', // ʂ
        0x0288 to 't', // ʈ
        0x028B to 'v', // ʋ
        0x0290 to 'z', // ʐ
        0x0291 to 'z', // ʑ
        0x029D to 'j', // ʝ
        0x02A0 to 'q', // ʠ
        0x2113 to 'l', // ℓ

        // Common Cyrillic / Greek lookalikes mixed into Instagram fancy fonts
        0x0410 to 'A', // А
        0x0430 to 'a', // а
        0x0412 to 'B', // В
        0x0432 to 'b', // в
        0x0421 to 'C', // С
        0x0441 to 'c', // с
        0x0415 to 'E', // Е
        0x0435 to 'e', // е
        0x0454 to 'e', // є
        0x041D to 'H', // Н
        0x043D to 'h', // н
        0x04BB to 'h', // һ
        0x0406 to 'I', // І
        0x0456 to 'i', // і
        0x0408 to 'J', // Ј
        0x0458 to 'j', // ј
        0x041A to 'K', // К
        0x043A to 'k', // к
        0x041C to 'M', // М
        0x043C to 'm', // м
        0x041E to 'O', // О
        0x043E to 'o', // о
        0x0420 to 'P', // Р
        0x0440 to 'p', // р
        0x0405 to 'S', // Ѕ
        0x0455 to 's', // ѕ
        0x0422 to 'T', // Т
        0x0442 to 't', // т
        0x0474 to 'V', // Ѵ (Izhitsa)
        0x0475 to 'v', // ѵ (izhitsa)
        0x0425 to 'X', // Х
        0x0445 to 'x', // х
        0x0423 to 'Y', // У
        0x0443 to 'y', // у
        0x04AF to 'y', // ү
        0x044F to 'r', // я (used as stylized 'r' in fancy fonts)
        0x043F to 'n', // п
        0x0451 to 'e', // ё
        0x051D to 'w', // ԝ

        0x0391 to 'A', // Α
        0x03B1 to 'a', // α
        0x0392 to 'B', // Β
        0x03B2 to 'b', // β
        0x03F2 to 'c', // ϲ
        0x0395 to 'E', // Ε
        0x03B5 to 'e', // ε
        0x0397 to 'H', // Η
        0x03B7 to 'n', // η
        0x0399 to 'I', // Ι
        0x03B9 to 'i', // ι
        0x039A to 'K', // Κ
        0x03BA to 'k', // κ
        0x039C to 'M', // Μ
        0x039D to 'N', // Ν
        0x03BD to 'v', // ν (Greek nu frequently used as stylized 'v')
        0x039F to 'O', // Ο
        0x03BF to 'o', // ο
        0x03C3 to 'o', // σ
        0x03A1 to 'P', // Ρ
        0x03C1 to 'p', // ρ
        0x03A4 to 'T', // Τ
        0x03C4 to 't', // τ
        0x03A5 to 'Y', // Υ
        0x03C5 to 'u', // υ
        0x03A7 to 'X', // Χ
        0x03C7 to 'x', // χ
        0x03B3 to 'y', // γ
        0x03C9 to 'w'  // ω
    )

    // Decorative CJK/Kana characters that belong to Unicode \p{L} (Lo) but are used
    // as ornamental borders/wings around Instagram display names (e.g. `★彡[Rahul]彡★`).
    private val DECORATIVE_WING_CODEPOINTS: Set<Int> = setOf(
        0x5F61, // 彡
        0x30C4, // ツ
        0x30E1, // メ
        0x30B7, // シ
        0x30C3, // ッ
        0x3005, // 々
        0x30FC, // ー
        0x4E47, // 乇
        0x4E42  // 乂
    )

    /**
     * Step 1: Maps non-NFKD Instagram fancy fonts (small-caps, boxed/squared/circled/
     * parenthesized letters, stylized homoglyphs) to standard ASCII and runs
     * `Normalizer.Form.NFKD` so Mathematical Alphanumeric / compatibility letters
     * convert cleanly to standard letters before any symbol stripping happens.
     */
    @JvmStatic
    fun normalizeCompatibilityAndFancyFonts(raw: String): String {
        if (raw.isEmpty()) return ""

        val transliterated = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            val charCount = Character.charCount(cp)

            // Regional Indicator Symbols (U+1F1E6..U+1F1FF):
            // 2-symbol sequences are country flags (e.g. 🇮🇳, 🇺🇸) and must NOT become letters.
            // Runs of 3+ consecutive Regional Indicators are boxed fancy-font words (e.g. 🇵🇷🇦🇻🇦🇹).
            if (cp in 0x1F1E6..0x1F1FF) {
                var runEnd = i
                var runCount = 0
                while (runEnd < raw.length) {
                    val nextCp = raw.codePointAt(runEnd)
                    if (nextCp in 0x1F1E6..0x1F1FF) {
                        runEnd += Character.charCount(nextCp)
                        runCount++
                    } else {
                        break
                    }
                }
                if (runCount >= 3) {
                    var j = i
                    while (j < runEnd) {
                        val rcp = raw.codePointAt(j)
                        transliterated.append(('A'.code + (rcp - 0x1F1E6)).toChar())
                        j += Character.charCount(rcp)
                    }
                } else {
                    // Country flag emoji -> treat as decorative separator
                    transliterated.append(' ')
                }
                i = runEnd
                continue
            }

            val mapped: Char? = when {
                cp in 0x1F130..0x1F149 -> ('A'.code + (cp - 0x1F130)).toChar() // 🄰..🅉 Squared
                cp in 0x1F150..0x1F169 -> ('A'.code + (cp - 0x1F150)).toChar() // 🅐..🅩 Negative Circled
                cp in 0x1F170..0x1F189 -> ('A'.code + (cp - 0x1F170)).toChar() // 🅰..🆉 Negative Squared (🅿🆁🅰🆅🅰🆃)
                cp in 0x1F110..0x1F129 -> ('A'.code + (cp - 0x1F110)).toChar() // 🄐..🄩 Parenthesized Capital
                cp in 0x249C..0x24B5 -> ('a'.code + (cp - 0x249C)).toChar()   // ⒜..⒵ Parenthesized Small
                cp in 0x24B6..0x24CF -> ('A'.code + (cp - 0x24B6)).toChar()   // Ⓐ..Ⓩ Circled Capital
                cp in 0x24D0..0x24E9 -> ('a'.code + (cp - 0x24D0)).toChar()   // ⓐ..ⓩ Circled Small
                else -> NON_NFKD_FANCY_CHAR_MAP[cp]
            }

            if (mapped != null) {
                transliterated.append(mapped)
            } else {
                transliterated.appendCodePoint(cp)
            }
            i += charCount
        }

        val preNormalized = transliterated.toString()
        return runCatching {
            Normalizer.normalize(preNormalized, Normalizer.Form.NFKD)
        }.getOrDefault(preNormalized)
    }

    /**
     * Step 2a: Strips Unicode combining diacritical marks (`\p{M}`) and invisible
     * zero-width / variation-selector characters AFTER NFKD normalization without
     * splitting words, while preserving Indic/Bengali vowel marks (`\u0900-\u09FF`).
     */
    @JvmStatic
    fun stripNonIndicCombiningAndInvisibleMarks(nfkd: String): String {
        if (nfkd.isEmpty()) return ""
        val sb = StringBuilder(nfkd.length)
        var i = 0
        while (i < nfkd.length) {
            val cp = nfkd.codePointAt(i)
            val charCount = Character.charCount(cp)
            val isIndicRange = cp in 0x0900..0x09FF
            val type = Character.getType(cp)
            val isCombiningMark = type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt()
            val isInvisibleFormat = cp in 0xFE00..0xFE0F ||
                cp in 0x200B..0x200F ||
                cp in 0x202A..0x202E ||
                cp == 0x2060 ||
                cp == 0xFEFF ||
                cp == 0x20E3

            when {
                isIndicRange -> sb.appendCodePoint(cp)
                isCombiningMark || isInvisibleFormat -> Unit // drop silently without splitting word
                else -> sb.appendCodePoint(cp)
            }
            i += charCount
        }
        return sb.toString()
    }

    /**
     * Step 2b: Strips decorative symbols, emojis, punctuation (`[^\p{L}\p{N}\s'-]`), and
     * ornamental CJK/Kana wing characters (`彡`, `ツ`, `メ`) ONLY AFTER normalization,
     * preserving Indic/Bengali characters (`\u0900-\u09FF`), letters, digits, whitespace,
     * apostrophes, and hyphens.
     */
    @JvmStatic
    fun stripDecorativeSymbolsAndCollapseWhitespace(markStripped: String): String {
        if (markStripped.isEmpty()) return ""
        val sb = StringBuilder(markStripped.length)
        var i = 0
        while (i < markStripped.length) {
            val cp = markStripped.codePointAt(i)
            val charCount = Character.charCount(cp)
            val keep = when {
                cp in DECORATIVE_WING_CODEPOINTS -> false
                cp in 0x0900..0x09FF -> true
                Character.isLetterOrDigit(cp) -> true
                Character.isWhitespace(cp) -> true
                cp == '\''.code || cp == '-'.code -> true
                else -> false
            }
            if (keep) {
                sb.appendCodePoint(cp)
            } else {
                sb.append(' ')
            }
            i += charCount
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Convenience full pre-token normalization pass:
     * NFKD + fancy-font map -> strip non-Indic `\p{M}` -> strip decorative symbols & collapse spaces.
     */
    @JvmStatic
    fun normalizeAndStripDecorations(raw: String): String {
        if (raw.isBlank()) return ""
        val nfkd = normalizeCompatibilityAndFancyFonts(raw)
        val noMarks = stripNonIndicCombiningAndInvisibleMarks(nfkd)
        return stripDecorativeSymbolsAndCollapseWhitespace(noMarks)
    }
}
