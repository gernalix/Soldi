package com.gernalix.soldi

import com.gernalix.common.storage.EpochMillis
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Currency
import java.util.Locale
import java.util.UUID

internal fun newId(): String = UUID.randomUUID().toString()
internal fun Long.local(zone: ZoneId = ZoneId.systemDefault()): LocalDateTime = EpochMillis.instant(this).atZone(zone).toLocalDateTime()
internal fun LocalDate.midnight(zone: ZoneId = ZoneId.systemDefault()) = EpochMillis.from(atStartOfDay(zone).toInstant())
internal fun LocalDate.display(): String = format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
internal fun YearMonth.display(): String = format(DateTimeFormatter.ofPattern("LLLL yyyy"))
internal fun Long.displayTime(): String = local().format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))

/** Edit text uses the local decimal mark. Do not silently interpret grouping or exponential notation. */
internal fun decimal(text: String): BigDecimal {
    val raw = text.trim().replace(DecimalFormatSymbols.getInstance().decimalSeparator, '.').replace(',', '.')
    require(Regex("[+-]?[0-9]{1,40}(?:[.][0-9]{1,12})?").matches(raw))
    return raw.toBigDecimal().also { require(it.precision() <= 40) }
}
internal fun String.positive(): BigDecimal = decimal(this).also { require(it.signum() > 0) }
internal fun String.optionalRate() = trim().takeIf { it.isNotEmpty() }?.positive()
internal fun BigDecimal.exact() = stripTrailingZeros().toPlainString()
internal fun BigDecimal.editText() = exact().replace('.', DecimalFormatSymbols.getInstance().decimalSeparator)
internal fun BigDecimal.money(code: String, signed: Boolean = false): String {
    val unit = runCatching { Currency.getInstance(code) }.getOrNull()
    val formatter = NumberFormat.getNumberInstance()
    val digits = unit?.defaultFractionDigits?.takeIf { it >= 0 } ?: 2
    formatter.maximumFractionDigits = maxOf(digits, stripTrailingZeros().scale())
    formatter.minimumFractionDigits = digits
    val prefix = if (signum() < 0) "−" else if (signed && signum() > 0) "+" else ""
    val label = when (code) {
        "EUR" -> "€"
        "USD" -> "US$"
        "GBP" -> "£"
        "JPY" -> "¥"
        else -> "$code\u00a0"
    }
    return prefix + label + formatter.format(abs())
}

internal data class Account(
    val id: String = newId(), val name: String, val currency: String,
    val opening: BigDecimal = BigDecimal.ZERO, val openedAtMs: Long = 0, val included: Boolean = true,
)
internal data class CardInfo(
    val id: String = newId(), val name: String, val network: String, val bank: String, val account: String?,
    val lastFour: String, val expiry: String, val status: String, val number: String?,
) {
    val label get() = listOf(name, bank, lastFour.takeIf(String::isNotBlank)?.let { "•• $it" })
        .filterNotNull().filter { it.isNotBlank() }.distinct().joinToString(" · ")
    override fun toString() = "CardInfo(private)"
}

internal data class Purchase(
    val id: String = newId(), val name: String, val quantity: BigDecimal, val price: BigDecimal,
    val product: String? = null,
)
internal data class Attachment(
    val id: String, val entry: String, val line: String?, val document: String,
    val title: String, val mime: String, val bytes: Long, val indexedText: String = "",
)
internal data class Entry(
    val id: String = newId(), val account: String, val title: String, val amount: BigDecimal,
    val currency: String, val atMs: Long, val category: String = "", val merchant: String = "",
    val store: String = "", val counterparty: String = "", val notes: String = "",
    val tags: Set<String> = emptySet(), val card: String? = null, val reminderMs: Long? = null,
    val receipt: Boolean = false, val lines: List<Purchase> = emptyList(),
    val attachments: List<Attachment> = emptyList(), val deletedMs: Long? = null,
    val rule: String? = null, val occurrence: LocalDate? = null,
    val instalmentGroup: String? = null, val instalment: Int? = null, val instalments: Int? = null,
) {
    val day get() = atMs.local().toLocalDate()
    val label get() = title.ifBlank { merchant.ifBlank { store.ifBlank { if (amount.signum() > 0) "Income" else "Expense" } } }
    val linesTotal get() = lines.fold(BigDecimal.ZERO) { sum, line -> sum + line.price * line.quantity }
    fun repeated(now: Long): Entry = copy(id = newId(), atMs = now, reminderMs = null,
        lines = lines.map { it.copy(id = newId()) }, attachments = emptyList(), deletedMs = null,
        rule = null, occurrence = null, instalmentGroup = null, instalment = null, instalments = null)
}
internal data class Transfer(
    val id: String = newId(), val source: String, val target: String, val quote: BigDecimal? = null,
    val fee: BigDecimal? = null, val feeCurrency: String? = null,
) {
    fun effective(sent: BigDecimal, received: BigDecimal) =
        received.abs().divide(sent.abs(), 12, RoundingMode.HALF_EVEN).stripTrailingZeros()
}
internal enum class Cadence { DAILY, WEEKLY, MONTHLY, YEARLY }
internal data class Rule(
    val id: String = newId(), val title: String, val account: String, val amount: BigDecimal,
    val currency: String, val start: LocalDate, val end: LocalDate? = null,
    val cadence: Cadence = Cadence.MONTHLY, val day: Int = start.dayOfMonth, val lastWeekday: Boolean = false,
    val enabled: Boolean = true, val reminderDays: Int? = null, val target: String? = null,
    val received: BigDecimal? = null, val quote: BigDecimal? = null, val fee: BigDecimal? = null,
    val feeCurrency: String? = null, val merchant: String = "", val counterparty: String = "",
    val store: String = "", val category: String = "", val notes: String = "", val tags: Set<String> = emptySet(),
) {
    val kind get() = if (target != null) "TRANSFER" else if (amount.signum() > 0) "INCOME" else "EXPENSE"

    /** Anchor every month separately so that February never moves a 31st rule to the 28th permanently. */
    fun dates(from: LocalDate, through: LocalDate): List<LocalDate> {
        val first = maxOf(from, start)
        val last = minOf(through, end ?: through)
        if (!enabled || first > last) return emptyList()
        return buildList {
            when (cadence) {
                Cadence.MONTHLY -> {
                    var month = YearMonth.from(first)
                    while (month <= YearMonth.from(last)) {
                        var date = month.atDay(minOf(day, month.lengthOfMonth()))
                        if (lastWeekday) {
                            date = month.atEndOfMonth()
                            while (date.dayOfWeek.value >= 6) date = date.minusDays(1)
                        }
                        if (date in first..last) add(date)
                        month = month.plusMonths(1)
                    }
                }
                Cadence.YEARLY -> for (year in first.year..last.year) {
                    val date = start.withYear(year)
                    if (date in first..last) add(date)
                }
                else -> {
                    val step = if (cadence == Cadence.WEEKLY) 7L else 1L
                    var date = first.plusDays(Math.floorMod(start.toEpochDay() - first.toEpochDay(), step))
                    while (date <= last) { add(date); date = date.plusDays(step) }
                }
            }
        }
    }
}
internal data class ExceptionDay(val amount: BigDecimal?, val received: BigDecimal?, val skip: Boolean, val entry: String?)
internal data class Due(val rule: Rule, val date: LocalDate, val amount: BigDecimal, val received: BigDecimal?)
internal data class Budget(val month: YearMonth, val currency: String, val amount: BigDecimal)
internal data class Subscription(val id: String, val title: String, val amount: BigDecimal?, val currency: String?,
    val renewalMs: Long?, val expiryMs: Long?, val period: String?, val status: String, val confirmed: Boolean)
internal data class MailReceipt(val id: String, val title: String, val merchant: String?, val amount: BigDecimal?,
    val currency: String?, val day: LocalDate, val entry: String?, val excluded: Boolean,
    val bankReference: String?=null, val orderNumber:String?=null)
internal data class Owned(val id: String, val name: String, val transaction: String, val photo: String?,
    val archivedMs: Long?, val disposedMs: Long?)
internal data class RecordFile(val title: String, val document: String, val dateMs: Long)

internal data class Ledger(
    val profile: String, val profileName: String, val revision: String, val accounts: List<Account>,
    val cards: List<CardInfo>, val entries: List<Entry>, val transfers: List<Transfer>, val rules: List<Rule>,
    val exceptions: Map<Pair<String, LocalDate>, ExceptionDay>, val budgets: List<Budget>,
    val searches: Map<String, String>, val preferences: Map<String, String>, val products: Map<String, String>,
    val stores: Map<String, String>, val categories: List<String>, val tags: List<String>,
    val subscriptions: List<Subscription>, val receipts: List<MailReceipt>, val owned: List<Owned>,
    val documents: List<RecordFile>, val banking: Statements,
    val facetSources: FacetSources = FacetSources(),
) {
    val facets by lazy { SoldiFacetIndex.build(this) }
    val byId = entries.associateBy { it.id }
    val byAccount = accounts.associateBy { it.id }
    val transferByEntry = transfers.flatMap { listOf(it.source to it, it.target to it) }.toMap()
    val posted = entries.filter { it.deletedMs == null }
    val currencies = accounts.map { it.currency }.distinct().sorted()
    val postedKeys = entries.mapNotNull { item -> item.rule?.let { it to item.occurrence } }.toSet()
    fun balance(account: Account, atMs: Long): BigDecimal = if (atMs < account.openedAtMs) BigDecimal.ZERO else
        posted.asSequence().filter { it.account == account.id && it.atMs <= atMs }
            .fold(account.opening) { sum, row -> sum + row.amount }
    fun total(currency: String, atMs: Long) = accounts.filter { it.included && it.currency == currency }
        .fold(BigDecimal.ZERO) { sum, account -> sum + balance(account, atMs) }
    fun month(month: YearMonth, currency: String, nowMs: Long = Long.MAX_VALUE) =
        posted.filter { it.currency == currency && it.atMs <= nowMs && YearMonth.from(it.day) == month }
    fun flows(month: YearMonth, currency: String, nowMs: Long = Long.MAX_VALUE) =
        month(month, currency, nowMs).filter { it.id !in transferByEntry && byAccount[it.account]?.included == true }
    fun due(from: LocalDate, to: LocalDate) = rules.flatMap { rule ->
        rule.dates(from, to).mapNotNull { date ->
            val change = exceptions[rule.id to date]
            if ((rule.id to date) in postedKeys || change?.skip == true || change?.entry != null) null
            else Due(rule, date, change?.amount ?: rule.amount, change?.received ?: rule.received)
        }
    }.sortedBy { it.date }
    fun search(query: String): List<Entry> {
        val words = query.lowercase().trim().split(Regex("\\s+"))
        return posted.filter { row ->
            val parts = listOf(row.label, row.category, row.merchant, row.store, row.counterparty, row.notes,
                row.currency, row.amount.exact(), row.amount.editText(), row.day.toString(), row.day.display(),
                row.tags.joinToString(" "), byAccount[row.account]?.name.orEmpty(),
                cards.find { it.id == row.card }?.label.orEmpty(),
                row.lines.joinToString(" ") { it.name + " " + it.quantity.exact() + " " + it.price.exact() },
                row.attachments.joinToString(" ") { it.title + " " + it.mime + " " + it.indexedText })
                .joinToString(" ").lowercase()
            words.all { it in parts }
        }
    }
}

/** Split integer minor units with an exact final sum, retaining any extra precision supplied. */
internal fun splitAmount(total: BigDecimal, currency: String, count: Int): List<BigDecimal> {
    require(count in 1..360 && total.signum() != 0)
    val scale = maxOf(0, total.scale(), runCatching { Currency.getInstance(currency).defaultFractionDigits }.getOrDefault(2))
    val part = total.divide(count.toBigDecimal(), scale, RoundingMode.DOWN)
    require(part.signum() != 0)
    val remaining = (total - part * count.toBigDecimal()).movePointRight(scale).intValueExact()
    val extra = BigDecimal.valueOf(remaining.compareTo(0).toLong(), scale)
    return List(count) { index -> if (index < kotlin.math.abs(remaining)) part + extra else part }
}

/** A title is only a suggestion. The new record owns its time, identity, lines, reminders and files. */
internal fun List<Entry>.latestPaymentTemplate(label:String,income:Boolean,transferIds:Set<String>):Entry? =
    asSequence().filter { it.deletedMs==null && it.label==label && it.id !in transferIds &&
        (it.amount.signum()>0)==income }.maxWithOrNull(compareBy<Entry> { it.atMs }.thenBy { it.id })

internal fun Entry.scheduleAfter(today:LocalDate,transfer:Transfer?=null,other:Entry?=null):Rule {
    require((transfer==null && other==null) || (transfer!=null && other!=null &&
        transfer.source==id && transfer.target==other.id && amount.signum()<0 && other.amount.signum()>0))
    val month=YearMonth.from(maxOf(day,today)).plusMonths(1)
    return Rule(title=label,account=account,amount=amount,currency=currency,
        start=month.atDay(minOf(day.dayOfMonth,month.lengthOfMonth())),day=day.dayOfMonth,
        target=other?.account,received=other?.amount,quote=transfer?.quote,fee=transfer?.fee,feeCurrency=transfer?.feeCurrency,
        category=category,merchant=merchant,counterparty=counterparty,store=store,notes=notes,tags=tags)
}
