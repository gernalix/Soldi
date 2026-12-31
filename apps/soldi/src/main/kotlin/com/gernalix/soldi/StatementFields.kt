package com.gernalix.soldi

import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import android.util.JsonToken
import com.gernalix.common.storage.ProfileDocuments
import java.io.File
import java.io.Reader

/** Only short descriptive strings from a recognised movement row. The field path is part of the key. */
internal object StatementFields {
    private val leaves = setOf(
        "description", "merchant_name", "company_name", "name", "country", "payment_method",
        "remittance_information", "transaction_type", "additional_transaction_information",
        "purpose_code", "merchant_category_code", "code", "sub_code", "proprietary_code",
        "additional_information", "additional_details", "details", "product", "title", "type"
    )
    private val objects = setOf(
        "creditor", "debtor", "counterparties", "bank_transaction_code", "proprietary_bank_transaction_code",
        "transaction_details", "details", "additional_details", "remittance_information"
    )
    private val restricted = Regex(
        """(?ix) [@:/\\] | \b(?:www\.|https?|bearer|auth|token|key|password|pin|iban|bic|secret|cvv|cvc|signature|session|api[_\s-]*key|account[_\s-]*id)\b
            | \b[a-z]{2}\d{2}[\s-]*[a-z0-9]{4} | (?:\d[\s.-]*){5} | [*•●]{2} | \b[0-9a-f]{8}-
            | \b[A-Z0-9_-]{24,}\b | \b\w+\.\w+\.\w+ | [\p{Cc}\p{Cf}]"""
    )

    fun descriptive(path: String, raw: String): Facet? {
        val parts = path.split('.').map { it.removeSuffix("[]") }
        if (parts.size > 6 || parts.last() !in leaves || parts.dropLast(1).any { it !in objects }) return null
        val text = raw.trim()
        if (text.length !in 2..120 || !text.any(Char::isLetter) || restricted.containsMatchIn(text)) return null
        return field(FacetKind.RAW,text,path=path)
    }

    /** Streaming avoids inflating an entire page into objects. Never infer ownership from a name or an amount. */
    fun read(reader: Reader, kind: String): Map<Int,Set<Facet>> = JsonReader(reader).use { json ->
        val found = mutableMapOf<Int,Set<Facet>>()
        fun collect(path: String, values: MutableSet<Facet>, depth: Int) {
            if (depth > 8) { json.skipValue(); return }
            when (json.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    json.beginObject()
                    while (json.hasNext()) {
                        val name = json.nextName()
                        if (name !in leaves && name !in objects) json.skipValue()
                        else collect(if (path.isEmpty()) name else "$path.$name",values,depth+1)
                    }
                    json.endObject()
                }
                JsonToken.BEGIN_ARRAY -> {
                    json.beginArray()
                    while (json.hasNext()) collect("$path[]",values,depth+1)
                    json.endArray()
                }
                JsonToken.STRING -> descriptive(path,json.nextString())?.let(values::add)
                else -> json.skipValue()
            }
        }
        fun movement(position: Int) {
            require(json.peek() == JsonToken.BEGIN_OBJECT)
            val values = linkedSetOf<Facet>()
            collect("",values,0)
            found[position] = values
        }
        when (kind) {
            "transaction_details" -> movement(0)
            "transactions_page" -> {
                json.beginObject()
                var seen = false
                while (json.hasNext()) {
                    if (json.nextName() != "transactions") { json.skipValue(); continue }
                    require(!seen)
                    seen = true
                    json.beginArray()
                    var position = 0
                    while (json.hasNext()) movement(position++)
                    json.endArray()
                }
                json.endObject()
            }
            else -> error("Not a transaction document")
        }
        require(json.peek() == JsonToken.END_DOCUMENT)
        found
    }
}

/** Kept by the activity model only. Original files are verified privately, read once and removed immediately. */
internal class StatementFieldCache(private val directory: File) {
    private data class Version(val document: String, val digest: String, val kind: String)
    private var owner: String? = null
    private var parsed = emptyMap<Version,Map<Int,Set<Facet>>>()

    fun read(db: SQLiteDatabase, profile: String, data: Statements, refs: FacetSources): FacetSources {
        if (owner != profile) {
            owner = profile
            parsed = emptyMap()
        }
        val fresh = mutableMapOf<Version,Map<Int,Set<Facet>>>()
        val failed = mutableSetOf<Version>()
        val byMovement = mutableMapOf<MovementKey,Set<Facet>>()
        for ((key, sources) in data.sources) {
            val values = linkedSetOf<Facet>()
            for (row in sources) {
                val version = Version(row.document,row.digest,row.kind)
                if (version in failed) continue
                try {
                    val page = fresh.getOrPut(version) {
                        parsed[version] ?: run {
                            check(directory.isDirectory || directory.mkdirs())
                            val (_, file) = ProfileDocuments.extract(db,row.document,directory)
                            try {
                                file.bufferedReader().use { StatementFields.read(it,row.kind) }
                            } finally {
                                file.delete()
                            }
                        }
                    }
                    values.addAll(page.getValue(row.position))
                } catch (_: Exception) {
                    // A missing or unreadable optional archive never hides the local ledger.
                    failed.add(version)
                }
            }
            if (values.isNotEmpty()) byMovement[key] = values
        }
        parsed = fresh
        return refs.copy(archive=byMovement,incomplete=failed.isNotEmpty())
    }
}
