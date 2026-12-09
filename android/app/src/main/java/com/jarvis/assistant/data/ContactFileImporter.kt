package com.jarvis.assistant.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID

data class ContactImportResult(
    val format: String, // "vcf" | "csv" | "unknown"
    val contacts: List<ContactRecord>,
    val skippedCount: Int = 0,
    val error: String = ""
)

/**
 * Pure-Kotlin, zero-permission vCard (.vcf) & CSV (.csv) contact parser ported from v87
 * (`src/lib/googleContacts.ts`) with full support for:
 * - vCard 2.1 / 3.0 / 4.0 folded lines, Quoted-Printable UTF-8 decoding, FN, N, TEL, EMAIL, ORG, TITLE, NICKNAME, NOTE
 * - RFC-4180 CSV with UTF-8 BOM stripping, Google Contacts `:::` multi-value splitting, and flexible column names
 */
object ContactFileImporter {

    fun importFromUri(context: Context, uri: Uri): ContactImportResult {
        val displayName = resolveFileName(context, uri)
        val rawText = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        if (rawText.isNullOrBlank()) {
            return ContactImportResult(format = "unknown", contacts = emptyList(), error = "Could not read selected file.")
        }
        return parseContactsFile(rawText, displayName)
    }

    fun parseContactsFile(rawText: String, fileNameHint: String = ""): ContactImportResult {
        val cleaned = rawText.removePrefix("\uFEFF")
        val lowerHint = fileNameHint.lowercase(Locale.ROOT)
        val trimmed = cleaned.trimStart()
        val isVcf = lowerHint.endsWith(".vcf") ||
            lowerHint.endsWith(".vcard") ||
            trimmed.startsWith("BEGIN:VCARD", ignoreCase = true) ||
            cleaned.contains("\nBEGIN:VCARD", ignoreCase = true)
        return if (isVcf) {
            parseVcf(cleaned)
        } else {
            parseCsv(cleaned)
        }
    }

    fun parseVcf(rawVcf: String): ContactImportResult {
        // 1. Unfold folded lines per RFC 6350 / vCard 2.1 QP soft line breaks
        val normalizedNewlines = rawVcf.replace("\r\n", "\n").replace("\r", "\n")
        val rawLines = normalizedNewlines.split('\n')
        val unfolded = mutableListOf<String>()
        for (line in rawLines) {
            if (unfolded.isNotEmpty() && (line.startsWith(" ") || line.startsWith("\t"))) {
                val prev = unfolded.removeAt(unfolded.lastIndex)
                unfolded.add(prev + line.substring(1))
            } else if (unfolded.isNotEmpty() && unfolded.last().endsWith("=") &&
                unfolded.last().contains("QUOTED-PRINTABLE", ignoreCase = true)
            ) {
                val prev = unfolded.removeAt(unfolded.lastIndex)
                unfolded.add(prev.dropLast(1) + line)
            } else {
                unfolded.add(line)
            }
        }

        val results = mutableListOf<ContactRecord>()
        var skipped = 0
        var inCard = false
        var fn = ""
        var given = ""
        var family = ""
        val phones = mutableListOf<String>()
        var email = ""
        var org = ""
        var title = ""
        val nicknames = mutableListOf<String>()
        var notes = ""

        fun resetCard() {
            fn = ""
            given = ""
            family = ""
            phones.clear()
            email = ""
            org = ""
            title = ""
            nicknames.clear()
            notes = ""
        }

        val now = System.currentTimeMillis()

        for (line in unfolded) {
            val trimmed = line.trim()
            if (trimmed.equals("BEGIN:VCARD", ignoreCase = true)) {
                inCard = true
                resetCard()
                continue
            }
            if (trimmed.equals("END:VCARD", ignoreCase = true)) {
                if (inCard) {
                    val displayName = fn.ifBlank {
                        listOf(given, family).filter { it.isNotBlank() }.joinToString(" ")
                    }.ifBlank { phones.firstOrNull().orEmpty() }
                    val primaryPhone = phones.firstOrNull().orEmpty()
                    if (displayName.isBlank() && primaryPhone.isBlank()) {
                        skipped++
                    } else {
                        results.add(
                            ContactRecord(
                                id = "vcf_${UUID.randomUUID().toString().take(8)}",
                                name = displayName.ifBlank { primaryPhone },
                                phone = primaryPhone,
                                nickname = nicknames.distinctBy { it.lowercase(Locale.ROOT) }.joinToString(", "),
                                notes = notes,
                                source = "vcf_import",
                                updatedAtMs = now,
                                givenName = given,
                                familyName = family,
                                email = email,
                                organization = org,
                                jobTitle = title
                            )
                        )
                    }
                }
                inCard = false
                continue
            }
            if (!inCard || trimmed.isEmpty()) continue

            val colonIdx = trimmed.indexOf(':')
            if (colonIdx <= 0) continue
            val headerPart = trimmed.substring(0, colonIdx)
            val rawValue = trimmed.substring(colonIdx + 1)

            val params = headerPart.split(';')
            val propName = params.first().substringAfterLast('.').uppercase(Locale.ROOT)
            val isQp = params.any { it.contains("QUOTED-PRINTABLE", ignoreCase = true) }
            val decodedValue = if (isQp) decodeQuotedPrintableUtf8(rawValue) else unescapeVCardValue(rawValue)

            when (propName) {
                "FN" -> if (fn.isBlank()) fn = decodedValue.trim()
                "N" -> {
                    val parts = rawValue.split(';').map { part ->
                        val v = if (isQp) decodeQuotedPrintableUtf8(part) else unescapeVCardValue(part)
                        v.trim()
                    }
                    if (family.isBlank()) family = parts.getOrNull(0).orEmpty()
                    if (given.isBlank()) given = parts.getOrNull(1).orEmpty()
                }
                "TEL" -> {
                    val cleanTel = decodedValue.trim()
                    if (cleanTel.isNotEmpty() && !phones.contains(cleanTel)) {
                        phones.add(cleanTel)
                    }
                }
                "EMAIL" -> if (email.isBlank()) email = decodedValue.trim()
                "ORG" -> if (org.isBlank()) org = decodedValue.replace(';', ' ').trim()
                "TITLE" -> if (title.isBlank()) title = decodedValue.trim()
                "NICKNAME", "X-NICKNAME" -> {
                    decodedValue.split(',', ';')
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .forEach { nicknames.add(it) }
                }
                "NOTE" -> if (notes.isBlank()) notes = decodedValue.trim()
            }
        }

        return ContactImportResult(
            format = "vcf",
            contacts = results,
            skippedCount = skipped,
            error = if (results.isEmpty()) "No valid contacts found in .vcf file." else ""
        )
    }

    fun parseCsv(rawCsv: String): ContactImportResult {
        val rows = parseRfc4180CsvRows(rawCsv.removePrefix("\uFEFF"))
        if (rows.size < 2) {
            return ContactImportResult(format = "csv", contacts = emptyList(), error = "CSV file has no contact rows.")
        }

        val headers = rows.first().map { it.trim('\uFEFF', ' ', '\t').lowercase(Locale.ROOT) }
        fun colIndexExact(vararg names: String): Int {
            for (n in names) {
                val exact = headers.indexOfFirst { it == n }
                if (exact >= 0) return exact
            }
            return -1
        }
        fun colIndex(vararg names: String): Int {
            val exact = colIndexExact(*names)
            if (exact >= 0) return exact
            for (n in names) {
                val partial = headers.indexOfFirst { it.contains(n) }
                if (partial >= 0) return partial
            }
            return -1
        }

        val nameIdx = colIndexExact(
            "name",
            "full name",
            "full_name",
            "display name",
            "display_name",
            "contact name",
            "formatted name",
            "fn"
        )
        val givenIdx = colIndex("first name", "given name", "firstname")
        val middleIdx = colIndex("middle name", "additional name")
        val familyIdx = colIndex("last name", "family name", "surname", "lastname")
        val nickIdx = colIndex("nickname", "nick name", "alias", "short name")
        val phoneIndices = headers.indices.filter { idx ->
            val h = headers[idx]
            h.contains("phone") || h.contains("mobile") || h.contains("tel") || h.contains("number")
        }.filterNot { headers[it].contains("type") || headers[it].contains("label") }
        val emailIdx = colIndex("e-mail 1 - value", "email 1 - value", "email", "e-mail")
        val orgIdx = colIndex("organization 1 - name", "organization name", "company", "organization")
        val titleIdx = colIndex("organization 1 - title", "organization title", "job title", "title")
        val notesIdx = colIndex("notes", "note")

        val results = mutableListOf<ContactRecord>()
        var skipped = 0
        val now = System.currentTimeMillis()

        for (r in 1 until rows.size) {
            val row = rows[r]
            if (row.all { it.isBlank() }) continue

            fun cell(idx: Int): String = if (idx in row.indices) row[idx].trim() else ""

            val given = cell(givenIdx)
            val middle = cell(middleIdx)
            val family = cell(familyIdx)
            val combinedName = listOf(given, middle, family).filter { it.isNotEmpty() }.joinToString(" ")
            val displayName = cell(nameIdx).ifBlank { combinedName }

            val rawPhone = phoneIndices
                .map { cell(it) }
                .firstOrNull { it.isNotBlank() }
                .orEmpty()
                .split(":::")
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()

            val email = cell(emailIdx)
                .split(":::")
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()

            if (displayName.isBlank() && rawPhone.isBlank()) {
                skipped++
                continue
            }

            results.add(
                ContactRecord(
                    id = "csv_${UUID.randomUUID().toString().take(8)}",
                    name = displayName.ifBlank { rawPhone },
                    phone = rawPhone,
                    nickname = cell(nickIdx),
                    notes = cell(notesIdx),
                    source = "csv_import",
                    updatedAtMs = now,
                    givenName = given,
                    familyName = family,
                    email = email,
                    organization = cell(orgIdx),
                    jobTitle = cell(titleIdx)
                )
            )
        }

        return ContactImportResult(
            format = "csv",
            contacts = results,
            skippedCount = skipped,
            error = if (results.isEmpty()) "No valid contacts found in .csv file." else ""
        )
    }

    internal fun decodeQuotedPrintableUtf8(input: String): String {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '=' && i + 2 < input.length) {
                val hex = input.substring(i + 1, i + 3)
                val parsed = hex.toIntOrNull(16)
                if (parsed != null) {
                    out.write(parsed)
                    i += 3
                    continue
                }
            }
            val bytes = ch.toString().toByteArray(Charsets.UTF_8)
            out.write(bytes)
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun unescapeVCardValue(value: String): String {
        return value
            .replace("\\n", "\n")
            .replace("\\N", "\n")
            .replace("\\,", ",")
            .replace("\\;", ";")
            .replace("\\\\", "\\")
    }

    internal fun parseRfc4180CsvRows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    field.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    ',' -> {
                        currentRow.add(field.toString())
                        field.clear()
                    }
                    '\r' -> {
                        if (i + 1 < text.length && text[i + 1] == '\n') i++
                        currentRow.add(field.toString())
                        field.clear()
                        rows.add(currentRow)
                        currentRow = mutableListOf()
                    }
                    '\n' -> {
                        currentRow.add(field.toString())
                        field.clear()
                        rows.add(currentRow)
                        currentRow = mutableListOf()
                    }
                    else -> field.append(ch)
                }
            }
            i++
        }
        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(field.toString())
            rows.add(currentRow)
        }
        return rows
    }

    private fun resolveFileName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment.orEmpty()
    }
}
