package com.gernalix.soldi

import java.text.Normalizer
import java.util.Locale

/** Identities are scoped to one snapshot of one profile. Never persist them or put them in routes outside this process. */
internal enum class FacetKind(val label: String, val icon: String) {
    TITLE("Title", "list"), ACCOUNT("Account", "card"), CARD("Card", "card"),
    MERCHANT("Merchant", "shop"), STORE("Store", "shop"), CATEGORY("Category", "grid"),
    COUNTERPARTY("Counterparty", "list"), CURRENCY("Currency", "soldi"), PRODUCT("Product", "shop"),
    TAG("Tag", "tag"), QUANTITY("Quantity", "bars"), DIRECTION("Type", "repeat"),
    SOURCE("Source", "file"), RECURRENCE("Schedule", "calendar"), MACRO("Group", "folder"),
    NOTES("Notes", "edit"), BANK("Bank", "bank"), STATUS("Status", "checkring"),
    DESCRIPTION("Bank description", "file"), RAW("Statement field", "bank")
}

internal data class FacetKey(val kind: FacetKind, private val identity: String, val path: String? = null) {
    override fun toString() = "FacetKey($kind)"
}

internal data class Facet(val key: FacetKey, val label: String) {
    val kind get() = key.kind
    val caption get() = key.path?.replace("_", " ")?.replace("[]", "")?.replace(".", " / ")
        ?.replaceFirstChar { it.uppercase() } ?: kind.label
    val display get() = if (kind == FacetKind.TAG) "#" + label.trimStart('#') else label
    override fun toString() = "Facet($kind)"
}

internal typealias MovementKey = Pair<String, String>
internal data class PaymentRefs(
    val title: String? = null, val merchant: String? = null, val store: String? = null,
    val macro: String? = null, val macroLabel: String = "",
)
internal data class FacetSources(
    val payments: Map<String, PaymentRefs> = emptyMap(),
    val tags: Map<String, String> = emptyMap(),
    val archive: Map<MovementKey, Set<Facet>> = emptyMap(),
    val incomplete: Boolean = false,
)

private val whiteSpace = Regex("\\s+")
private fun normalized(value: String) =
    Normalizer.normalize(value.trim(), Normalizer.Form.NFC).replace(whiteSpace," ").lowercase(Locale.ROOT)

internal fun field(kind: FacetKind, text: String?, localId: String? = null, path: String? = null): Facet? {
    val label = text?.trim()?.takeIf(String::isNotEmpty) ?: return null
    // Database entities retain their own IDs. Equal display labels never identify two unrelated entities.
    val identity = localId?.let { "id:$it" } ?: "text:" + normalized(label)
    return Facet(FacetKey(kind,identity,path),label)
}

internal data class MovementRecord(
    val key: MovementKey, val row: Statement?, val source: SourceRow?, val fields: List<Facet>,
) {
    val observedMs get() = row?.seenMs ?: requireNotNull(source).dateMs
    val bank get() = row?.bank ?: requireNotNull(source).bank
    val title get() = row?.title?.ifBlank { bank } ?: "Archived movement"
    override fun toString() = "MovementRecord(private)"
}
internal data class PurchasedLine(val payment: Entry, val item: Purchase)

internal data class FacetMatches(
    val payments: List<Entry>, val lines: List<PurchasedLine>, val bank: List<MovementRecord>,
)

internal fun List<Facet>.firstField(kind: FacetKind) = firstOrNull { it.kind == kind }

/** Derived entirely from the active profile, independent of month, currency and the current search. */
internal class SoldiFacetIndex private constructor(
    private val posted: List<Entry>,
    private val transactions: Map<String, List<Facet>>,
    private val products: Map<String, List<Facet>>,
    private val movements: Map<MovementKey, MovementRecord>,
    private val repeated: Map<FacetKey, Facet>,
    private val counts: Map<FacetKey, Int>,
) {
    fun payment(row: Entry) = transactions[row.id].orEmpty()
    fun line(item: Purchase) = products[item.id].orEmpty()
    fun movement(item: Statement) = movements.getValue(item.key)
    fun selected(key: FacetKey) = repeated[key]
    fun count(key: FacetKey) = counts[key] ?: 0
    fun isLink(value: Facet?) = value != null && value.key in repeated

    private val catalogue by lazy {
        repeated.values.sortedWith(compareBy<Facet> { normalized(it.label) }.thenBy { it.caption })
    }

    fun browse(text: String): List<Facet> {
        val tagsOnly = text.trimStart().startsWith('#')
        val query = normalized(text.trimStart().trimStart('#'))
        return catalogue.filter { value ->
            (!tagsOnly || value.kind == FacetKind.TAG) &&
                (query.isBlank() || normalized(value.label).contains(query) ||
                    (!tagsOnly && normalized(value.caption).contains(query)))
        }
    }

    fun matching(key: FacetKey): FacetMatches {
        if (key !in repeated) return FacetMatches(emptyList(),emptyList(),emptyList())
        val payments = mutableListOf<Entry>()
        val lines = mutableListOf<PurchasedLine>()
        for (row in posted) {
            val whole = payment(row).any { it.key == key }
            val before = lines.size
            for (item in row.lines) {
                if (whole || line(item).any { it.key == key }) lines.add(PurchasedLine(row,item))
            }
            if (whole || lines.size > before) payments.add(row)
        }
        val bank = movements.values.filter { item -> item.fields.any { it.key == key } }
            .sortedByDescending { it.row?.day ?: it.observedMs.local().toLocalDate() }
        return FacetMatches(payments,lines,bank)
    }

    companion object {
        fun build(d: Ledger): SoldiFacetIndex {
            val refs = d.facetSources
            val data = d.banking
            val cards = d.cards.associateBy { it.id }
            val rules = d.rules.associateBy { it.id }
            val productsByName = d.products.entries.groupBy { normalized(it.value) }
            val posted = d.posted.sortedByDescending { it.atMs }
            val visibleIds = posted.mapTo(hashSetOf()) { it.id }
            val products = mutableMapOf<String,List<Facet>>()
            val counts = mutableMapOf<FacetKey,Int>()
            val repeated = mutableMapOf<FacetKey,Facet>()
            fun countOnce(values: List<Facet>) {
                // All inputs are distinct by key within the owning payment, line or unmatched movement.
                for (value in values) {
                    val n = 1 + (counts[value.key] ?: 0)
                    counts[value.key] = n
                    if (n == 2) repeated[value.key] = value
                }
            }

            fun account(id: String?) = d.byAccount[id]?.let {
                field(FacetKind.ACCOUNT, it.name + " · " + it.currency, it.id)
            }
            fun card(id: String?) = cards[id]?.let {
                val suffix = it.lastFour.takeIf { code -> code.matches(Regex("[0-9]{4}")) }
                val compact = listOfNotNull(it.bank.ifBlank { it.name },suffix?.let { digits -> "•• $digits" })
                    .filter(String::isNotBlank).joinToString(" · ")
                field(FacetKind.CARD, compact.ifBlank { "Card" }, it.id)
            }

            // One reference per movement, irrespective of how many readings or archive pages contain it.
            val current = data.current.associateBy { it.key }
            val rawFrequency = mutableMapOf<FacetKey,Int>()
            for ((key, values) in refs.archive) {
                if (key !in data.sources) continue
                for (value in values.distinctBy { it.key }) rawFrequency[value.key] = 1 + (rawFrequency[value.key] ?: 0)
            }
            val bank = mutableMapOf<MovementKey,MovementRecord>()
            val bankByPayment = mutableMapOf<String,MovementKey>()
            for (key in current.keys + data.sources.keys) {
                val row = current[key]
                val sources = data.sources[key].orEmpty()
                val original = sources.firstOrNull()
                if (row == null && original == null) continue
                val match = data.matches[key]?.takeIf { it in visibleIds }
                val fields = buildList {
                    field(FacetKind.BANK, row?.bank ?: original?.bank)?.let(::add)
                    if (row != null) {
                        val linked = data.mapping(row)?.account
                        val local = match?.let { d.byId[it]?.account } ?: linked
                        account(local)?.let(::add) ?: field(FacetKind.ACCOUNT,
                            row.bank + " · " + row.currency, "statement:" + row.external)?.let(::add)
                        field(FacetKind.DESCRIPTION,row.title)?.let(::add)
                        field(FacetKind.CURRENCY,row.currency)?.let(::add)
                        field(FacetKind.STATUS,row.status.statusName(),row.status)?.let(::add)
                        if (row.amount.signum() != 0) field(FacetKind.DIRECTION,
                            if (row.amount.signum() < 0) "Expense" else "Income")?.let(::add)
                    }
                    // A default import card is not evidence that a movement used that card.
                    sources.mapNotNull { card(it.card) }.forEach { add(it) }
                    refs.archive[key].orEmpty().filterTo(this) { (rawFrequency[it.key] ?: 0) > 1 }
                }.distinctBy { it.key }
                bank[key] = MovementRecord(key,row,original,fields)
                if (match != null) bankByPayment[match] = key else countOnce(fields)
            }

            val transactions = posted.associate { e ->
                val ids = refs.payments[e.id]
                val movement = bankByPayment[e.id]?.let(bank::get)
                val fields = buildList {
                    val type = when {
                        e.id in d.transferByEntry -> "Transfer"
                        e.amount.signum() < 0 -> "Expense"
                        else -> "Income"
                    }
                    addAll(listOfNotNull(
                        field(FacetKind.TITLE,e.title,ids?.title), account(e.account), card(e.card),
                        field(FacetKind.MERCHANT,e.merchant,ids?.merchant),
                        field(FacetKind.STORE,e.store,ids?.store), field(FacetKind.COUNTERPARTY,e.counterparty),
                        field(FacetKind.CATEGORY,e.category,e.category),
                        field(FacetKind.CURRENCY,e.currency), field(FacetKind.DIRECTION,type),
                        field(FacetKind.SOURCE,if (e.receipt) "Receipt" else "No receipt"),
                        field(FacetKind.NOTES,e.notes),
                        e.rule?.let { field(FacetKind.RECURRENCE,rules[it]?.title,it) },
                        ids?.macro?.let { field(FacetKind.MACRO,ids.macroLabel,it) }
                    ))
                    e.tags.mapNotNullTo(this) { field(FacetKind.TAG,it,refs.tags[it] ?: it) }
                    if (movement != null) addAll(movement.fields)
                }.distinctBy { it.key }
                countOnce(fields)
                for (line in e.lines) {
                    val product = line.product ?: productsByName[normalized(line.name)]?.singleOrNull()?.key
                    val values = listOfNotNull(
                        field(FacetKind.PRODUCT,line.name.ifBlank { d.products[product].orEmpty() },product),
                        line.quantity.takeIf { it.signum() > 0 }?.let { field(FacetKind.QUANTITY,it.exact()) }
                    )
                    products[line.id] = values
                    countOnce(values)
                }
                // The linked bank row can be found from a payment or one of its lines, without a second vote.
                if (movement != null) {
                    val combined = movement.fields + fields + e.lines.flatMap { products[it.id].orEmpty() }
                    bank[movement.key] = movement.copy(fields=combined.distinctBy { it.key })
                }
                e.id to fields
            }
            return SoldiFacetIndex(posted,transactions,products,bank,repeated,counts)
        }
    }
}
