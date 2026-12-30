package com.gernalix.soldi

import android.database.sqlite.SQLiteDatabase
import com.gernalix.common.storage.ProfileDocuments
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

internal data class Mapping(val account: String, val card: String?)
internal data class Statement(
    val external: String, val reference: String, val bank: String, val seenMs: Long,
    val amount: BigDecimal, val currency: String, val status: String, val day: LocalDate?, val title: String,
) {
    val key get() = external to reference
    val booked get() = status == "BOOK" && day != null && amount.signum()!=0
}
internal data class HistoricBalance(val external: String, val bank: String, val seenMs: Long, val currency: String,
    val kind: String, val value: BigDecimal, val day: LocalDate?)
internal data class Statements(
    val banks: List<BankAccount>, val history: List<Statement>, val balances: List<HistoricBalance>,
    val mappings: Map<Pair<String,String>,Mapping>, val matches: Map<Pair<String,String>,String>,
    val archives: List<RecordFile>, val fetchedAtMs: Long?,
) {
    val current = history.distinctBy { it.key }.sortedByDescending { it.day }
    fun mapping(item: Statement) = mappings[item.external to item.currency]
    fun options(external: String): List<String> = (banks.firstOrNull { it.id==external }?.currencies.orEmpty() +
        balances.filter { it.external==external }.map { it.currency } +
        current.filter { it.external==external }.map { it.currency }).distinct()
}

internal fun SQLiteDatabase.statements() = Statements(
    rows("SELECT id,bank,currencies FROM bank_account ORDER BY bank,id") {
        BankAccount(str(0),str(1),str(2).split(",").filter { it.isNotBlank() })
    },
    rows("""SELECT account,movement,bank,observed_at_ms,amount,currency,status,booking_day,description
        FROM statement_history ORDER BY observed_at_ms DESC,movement""") {
        Statement(str(0),str(1),str(2),getLong(3),decimal(str(4)),str(5),str(6),optional(7)?.let(LocalDate::parse),str(8))
    },
    rows("""SELECT account,bank,observed_at_ms,currency,kind,amount,reference_day
        FROM balance_history ORDER BY observed_at_ms DESC""") {
        HistoricBalance(str(0),str(1),getLong(2),str(3),str(4),decimal(str(5)),optional(6)?.let(LocalDate::parse))
    },
    rows("SELECT account,currency,ledger_account,card_id FROM bank_mapping") {
        (str(0) to str(1)) to Mapping(str(2),optional(3))
    }.toMap(),
    rows("SELECT account,movement,transaction_id FROM bank_matches") { (str(0) to str(1)) to str(2) }.toMap(),
    rows("SELECT bank,kind,document_id,observed_at_ms FROM bank_archive ORDER BY observed_at_ms DESC") {
        RecordFile(str(0)+" · "+str(1),str(2),getLong(3))
    },
    one("SELECT fetched_at_ms FROM bank_reading")?.toLong(),
)

/** Store changes, including pending to booked transitions. No ledger writes in a pull. */
internal fun SQLiteDatabase.recordBankChanges(atMs: Long) {
    updateSql("""INSERT INTO balance_history
        SELECT b.account,a.bank,?,b.currency,b.kind,b.amount,b.reference_day,b.changed_at_ms
        FROM bank_balance b JOIN bank_account a ON a.id=b.account""",atMs)
    updateSql("""INSERT INTO statement_history
        SELECT m.account,m.id,a.bank,?,m.amount,m.currency,m.status,m.booking_day,m.description
        FROM bank_movement m JOIN bank_account a ON a.id=m.account
        WHERE NOT EXISTS (SELECT 1 FROM statement_history h WHERE h.account=m.account AND h.movement=m.id
          AND h.observed_at_ms=(SELECT max(t.observed_at_ms) FROM statement_history t
                WHERE t.account=m.account AND t.movement=m.id)
          AND h.amount=m.amount AND h.currency=m.currency AND h.status=m.status
          AND h.booking_day IS m.booking_day AND h.description IS m.description)""",atMs)
}
internal fun SQLiteDatabase.eraseBankRecords() {
    val files = rows("SELECT document_id FROM bank_archive") { str(0) }
    listOf("bank_mapping","bank_matches","statement_history","balance_history","bank_archive").forEach {
        updateSql("DELETE FROM $it")
    }
    files.forEach { ProfileDocuments.remove(this,it) }
}

internal fun LedgerWriter.associate(external: String, unit: String, local: String?, card: String?) {
    require(db.one("SELECT id FROM bank_account WHERE id=?",external)!=null)
    if (local==null) db.updateSql("DELETE FROM bank_mapping WHERE account=? AND currency=?",external,unit)
    else {
        require(db.one("SELECT id FROM finance_accounts WHERE id=? AND currency=?",local,unit)!=null)
        if (card!=null) require(db.one("SELECT id FROM finance_cards WHERE id=? AND (account_id=? OR account_id IS NULL)",card,local)!=null)
        db.updateSql("INSERT OR REPLACE INTO bank_mapping VALUES (?,?,?,?)",external,unit,local,card)
    }
}

internal fun Ledger.candidates(item: Statement): List<Entry> {
    val account = banking.mapping(item)?.account ?: return emptyList()
    val date = item.day ?: return emptyList()
    return entries.filter { it.account==account && it.currency==item.currency &&
        it.amount.compareTo(item.amount)==0 && abs(ChronoUnit.DAYS.between(date,it.day))<=3 }
}

internal fun Ledger.needsReview(item: Statement): Boolean {
    if (candidates(item).isNotEmpty()) return true
    return banking.current.any { other ->
        other.key!=item.key && other.external==item.external && other.currency==item.currency &&
            other.status in setOf("PDNG","BOOK","HOLD") && other.amount.compareTo(item.amount)==0 &&
            (item.day==null || other.day==null || abs(ChronoUnit.DAYS.between(item.day,other.day))<=3)
    }
}

/** User action inside the revision-checked transaction. The unique link survives soft deletion. */
internal fun LedgerWriter.match(snapshot: Ledger, item: Statement, selected: String?, reviewed: Boolean=false): String {
    val old = db.one("SELECT transaction_id FROM bank_matches WHERE account=? AND movement=?",item.external,item.reference)
    if (old!=null) return old
    require(item.booked && snapshot.banking.current.any { it==item })
    val mapping = requireNotNull(snapshot.banking.mapping(item))
    val transaction = if (selected!=null) {
        require(snapshot.candidates(item).any { it.id==selected && it.deletedMs==null })
        selected
    } else {
        require(reviewed || !snapshot.needsReview(item))
        val date = requireNotNull(item.day)
        val account = snapshot.byAccount.getValue(mapping.account)
        val at = maxOf(date.midnight(),account.openedAtMs)
        require(at.local().toLocalDate()==date && at<=nowMs)
        val entry = Entry(account=account.id,title=item.title.ifBlank { item.bank },amount=item.amount,
            currency=item.currency,atMs=at,card=mapping.card,merchant=item.bank)
        payment(entry)
        entry.id
    }
    db.updateSql("INSERT INTO bank_matches VALUES (?,?,?,?)",item.external,item.reference,transaction,
        if (selected==null) "import" else "manual")
    return transaction
}
