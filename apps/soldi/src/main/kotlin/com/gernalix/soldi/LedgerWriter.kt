package com.gernalix.soldi

import android.database.sqlite.SQLiteDatabase
import com.gernalix.common.storage.EpochMillis
import com.gernalix.common.storage.ProfileStore
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId
import java.time.YearMonth
import java.util.Currency

internal fun Boolean.bit() = if (this) 1 else 0
internal fun String.nonempty() = trim().ifEmpty { null }

/** Calls are scoped to one ProfileStore transaction. Only constant SQL identifiers are passed here. */
internal class LedgerWriter(val db: SQLiteDatabase, val nowMs: Long = EpochMillis.now()) {
    private fun sql(statement: String, vararg args: Any?) = db.updateSql(statement, *args)

    private fun save(table: String, id: String, vararg fields: Pair<String, Any?>) {
        val values = fields.map { it.second }.toTypedArray()
        if (db.one("SELECT id FROM $table WHERE id=?", id) == null) {
            val names = fields.joinToString(",") { it.first }
            val placeholders = fields.joinToString(",") { "?" }
            sql("INSERT INTO $table (id,$names) VALUES (?,$placeholders)", id, *values)
        } else {
            val assignments = fields.joinToString(",") { it.first + "=?" }
            sql("UPDATE $table SET $assignments WHERE id=?", *values, id)
        }
    }

    private fun lookup(table: String, name: String): String? {
        val value = name.nonempty() ?: return null
        return db.one("SELECT id FROM $table WHERE name=?", value)
            ?: newId().also { sql("INSERT INTO $table(id,name) VALUES (?,?)", it, value) }
    }
    private fun store(name: String, chain: String?): String? {
        val label = name.nonempty() ?: return null
        val ids = db.rows("SELECT id FROM finance_stores WHERE name=? AND coalesce(chain_id,'')=?", label, chain.orEmpty()) { str(0) }
        require(ids.size <= 1)
        return ids.singleOrNull() ?: newId().also { sql("INSERT INTO finance_stores VALUES (?,?,?)", it, label, chain) }
    }
    private fun category(label: String) = label.nonempty()?.also { sql("INSERT OR IGNORE INTO categories VALUES (?)", it) }
    private fun tags(owner: String, id: String, names: Set<String>) {
        sql("DELETE FROM finance_${owner}_tags WHERE ${owner}_id=?", id)
        names.map(String::trim).filter(String::isNotEmpty).distinct().forEach {
            sql("INSERT INTO finance_${owner}_tags VALUES (?,?)", id, lookup("finance_tags", it))
        }
    }
    fun account(a: Account) {
        require(a.name.isNotBlank())
        Currency.getInstance(a.currency)
        val first = db.one("SELECT MIN(occurred_at_ms) FROM finance_transactions WHERE account_id=?", a.id)?.toLong()
        require(first == null || a.openedAtMs <= first)
        save("finance_accounts", a.id, "name" to a.name.trim(), "currency" to a.currency,
            "opening_balance" to a.opening.exact(), "opened_at_ms" to a.openedAtMs, "included" to a.included.bit())
    }
    fun reconcile(account: String, actual: BigDecimal) {
        val (currency, opening, start) = db.rows("SELECT currency,opening_balance,opened_at_ms FROM finance_accounts WHERE id=?",account) {
            Triple(str(0), decimal(str(1)), getLong(2))
        }.single()
        require(start <= nowMs)
        val balance = db.rows("""SELECT amount FROM finance_transactions WHERE account_id=?
            AND deleted_at_ms IS NULL AND occurred_at_ms<=?""", account, nowMs.toString()) { decimal(str(0)) }.fold(opening, BigDecimal::add)
        val difference = actual - balance
        require(difference.signum() != 0)
        payment(Entry(account = account, title = "Balance adjustment", amount = difference, currency = currency,
            atMs = nowMs, tags = setOf("Reconciliation")))
    }
    fun card(c: CardInfo) {
        require(c.name.isNotBlank() && (c.lastFour.isEmpty() || c.lastFour.matches(Regex("[0-9]{4}"))))
        val number = c.number?.filterNot(Char::isWhitespace)?.nonempty()
        if (number != null) require(number.matches(Regex("[0-9]{12,19}")) && (c.lastFour.isEmpty() || number.endsWith(c.lastFour)))
        if (c.expiry.isNotEmpty()) require(c.expiry.matches(Regex("(0[1-9]|1[0-2])/[0-9]{2}([0-9]{2})?")))
        if (c.account != null) require(db.one("SELECT 1 FROM bank_mapping WHERE card_id=? AND ledger_account<>? LIMIT 1",c.id,c.account)==null)
        save("finance_cards",c.id,"name" to c.name.trim(),"network" to c.network,"bank" to c.bank,
            "account_id" to c.account,"last_four" to (number?.takeLast(4) ?: c.lastFour),"expiry" to c.expiry,
            "manual_status" to c.status,"number" to number)
    }
    fun deleteCard(id: String) = sql("DELETE FROM finance_cards WHERE id=?",id)

    private fun leg(e: Entry) {
        require(e.amount.signum() != 0 && e.title.isNotBlank())
        val start = db.one("SELECT opened_at_ms FROM finance_accounts WHERE id=? AND currency=?",e.account,e.currency)
        require(start != null && e.atMs >= start.toLong())
        if (e.card != null) require(db.one("SELECT id FROM finance_cards WHERE id=? AND (account_id IS NULL OR account_id=?)",e.card,e.account)!=null)
        if (db.one("SELECT 1 FROM bank_matches WHERE transaction_id=?",e.id) != null) {
            require(db.rows("SELECT account_id,amount,currency FROM finance_transactions WHERE id=?",e.id) {
                str(0)==e.account && decimal(str(1)).compareTo(e.amount)==0 && str(2)==e.currency
            }.single())
        }
        val created = db.one("SELECT created_at_ms FROM finance_transactions WHERE id=?", e.id)?.toLong() ?: nowMs
        val chain = lookup("finance_chains",e.merchant)
        save("finance_transactions",e.id,"account_id" to e.account,"title_id" to lookup("finance_titles",e.title),
            "amount" to e.amount.exact(),"currency" to e.currency,"chain_id" to chain,"store_id" to store(e.store,chain),
            "from_receipt" to e.receipt.bit(),"notes" to e.notes,"occurred_at_ms" to e.atMs,"created_at_ms" to created,
            "updated_at_ms" to nowMs,"counterparty" to e.counterparty,"recurrence_id" to e.rule,
            "occurrence_day" to e.occurrence?.toString(),"reminder_at_ms" to e.reminderMs,"category" to category(e.category),
            "card_id" to e.card,"instalment_group" to e.instalmentGroup,"instalment_no" to e.instalment,
            "instalment_count" to e.instalments)
        tags("transaction",e.id,e.tags)
        require(e.lines.distinctBy { it.id }.size == e.lines.size)
        val existing = db.rows("SELECT id FROM finance_line_items WHERE transaction_id=?", e.id) { str(0) }.toSet()
        val remaining = e.lines.map { it.id }.toSet()
        for (old in existing - remaining) {
            require(db.one("SELECT 1 FROM finance_attachments WHERE line_id=? LIMIT 1",old)==null)
            sql("DELETE FROM finance_line_items WHERE id=? AND transaction_id=?",old,e.id)
        }
        e.lines.forEachIndexed { index, line ->
            require(line.name.isNotBlank() && line.quantity.signum() > 0)
            require(line.id in existing || db.one("SELECT transaction_id FROM finance_line_items WHERE id=?",line.id)==null)
            val product = line.product?.takeIf { db.one("SELECT name FROM finance_products WHERE id=?",it)==line.name }
                ?: lookup("finance_products",line.name)
            save("finance_line_items",line.id,"transaction_id" to e.id,"name" to line.name.trim(),
                "quantity" to line.quantity.exact(),"unit_price" to line.price.exact(),"product_id" to product,"position" to index)
        }
    }
    fun payment(entry: Entry, count: Int = 1) {
        require(db.one("SELECT id FROM finance_transfers WHERE source_id=? OR target_id=?",entry.id,entry.id)==null)
        if (count == 1) return leg(entry)
        require(db.one("SELECT id FROM finance_transactions WHERE id=?",entry.id)==null && entry.rule==null)
        val group = newId()
        val zone = ZoneId.systemDefault()
        splitAmount(entry.amount,entry.currency,count).forEachIndexed { n, amount ->
            fun shifted(ms: Long) = EpochMillis.from(ms.local(zone).plusMonths(n.toLong()).atZone(zone).toInstant())
            leg(entry.copy(id=if(n==0) entry.id else newId(), amount=amount, atMs=shifted(entry.atMs),
                reminderMs=entry.reminderMs?.let(::shifted), lines=if(n==0) entry.lines else emptyList(),
                instalmentGroup=group,instalment=n+1,instalments=count))
        }
    }
    fun transfer(from: Entry, to: Entry, x: Transfer) {
        require(from.account != to.account && from.atMs==to.atMs && from.amount.signum()<0 && to.amount.signum()>0)
        require(x.source == from.id && x.target == to.id && from.id!=to.id)
        require(x.quote==null || x.quote.signum()>0)
        if (x.fee!=null) require(x.fee.signum()>=0 && x.feeCurrency in setOf(from.currency,to.currency))
        val existing = db.rows("SELECT id,source_id,target_id FROM finance_transfers WHERE source_id IN (?,?) OR target_id IN (?,?)",
            from.id,to.id,from.id,to.id) { Triple(str(0),str(1),str(2)) }
        require(existing.isEmpty() || existing.single()==Triple(x.id,x.source,x.target))
        leg(from); leg(to)
        val created = db.one("SELECT created_at_ms FROM finance_transfers WHERE id=?",x.id)?.toLong() ?: nowMs
        save("finance_transfers",x.id,"source_id" to x.source,"target_id" to x.target,"quoted_rate" to x.quote?.exact(),
            "fee_amount" to x.fee?.exact(),"fee_currency" to x.feeCurrency,"created_at_ms" to created)
    }
    /** Keep relationships and originals until recovery. The linked pair changes in one transaction. */
    fun deleted(id: String, deleted: Boolean) {
        val ids = db.rows("SELECT source_id,target_id FROM finance_transfers WHERE source_id=? OR target_id=?",id,id) {
            listOf(str(0),str(1))
        }.singleOrNull() ?: listOf(id)
        ids.forEach { key ->
            require(db.one("SELECT id FROM finance_transactions WHERE id=?",key) != null)
            sql("UPDATE finance_transactions SET deleted_at_ms=?,updated_at_ms=? WHERE id=?",if(deleted) nowMs else null,nowMs,key)
        }
    }
    fun rule(r: Rule) {
        require(r.title.isNotBlank() && r.amount.signum()!=0 && (r.end == null || r.end>=r.start))
        if (r.target!=null) require(r.amount.signum()<0 && r.received!=null && r.received.signum()>0)
        val created = db.one("SELECT created_at_ms FROM finance_recurrences WHERE id=?",r.id)?.toLong() ?: nowMs
        save("finance_recurrences",r.id,"title" to r.title.trim(),"account_id" to r.account,"amount" to r.amount.exact(),
            "currency" to r.currency,"cadence" to r.cadence.name,"start_day" to r.start.toString(),"end_day" to r.end?.toString(),
            "day_of_month" to r.day,"last_weekday" to r.lastWeekday.bit(),"enabled" to r.enabled.bit(),
            "reminder_days" to r.reminderDays,"kind" to r.kind,"target_account" to r.target,"target_amount" to r.received?.exact(),
            "quoted_rate" to r.quote?.exact(),"fee_amount" to r.fee?.exact(),"fee_currency" to r.feeCurrency,
            "counterparty" to r.counterparty,"merchant" to r.merchant,"store_id" to store(r.store,lookup("finance_chains",r.merchant)),
            "category" to category(r.category),"notes" to r.notes,"created_at_ms" to created,"updated_at_ms" to nowMs)
        tags("recurrence", r.id, r.tags)
    }
    fun exception(r: Rule, date: LocalDate, value: BigDecimal?, received: BigDecimal?, skip: Boolean, following: Boolean = false) {
        val key = date.toString()
        require(date in r.dates(date,date))
        require(db.one("SELECT 1 FROM finance_transactions WHERE recurrence_id=? AND occurrence_day=? LIMIT 1",r.id,key)==null)
        if (following) {
            require(value!=null && !skip)
            require(db.one("SELECT 1 FROM finance_transactions WHERE recurrence_id=? AND occurrence_day>=? LIMIT 1",r.id,key)==null)
            if (date == r.start) {
                rule(r.copy(amount=value,received=received))
                sql("DELETE FROM finance_recurrence_overrides WHERE recurrence_id=? AND occurrence_day=?",r.id,key)
            } else {
                val next = r.copy(id=newId(),start=date,amount=value,received=received)
                rule(r.copy(end=date.minusDays(1)))
                rule(next)
                sql("UPDATE finance_recurrence_overrides SET recurrence_id=? WHERE recurrence_id=? AND occurrence_day>=?",next.id,r.id,key)
                sql("DELETE FROM finance_recurrence_overrides WHERE recurrence_id=? AND occurrence_day=?",next.id,key)
            }
        } else {
            sql("INSERT OR REPLACE INTO finance_recurrence_overrides VALUES (?,?,?,?,?,NULL,?)",
                r.id,key,value?.exact(),received?.exact(),skip.bit(),nowMs)
        }
    }
    fun post(due: Due) {
        val r = due.rule
        val day = due.date.toString()
        require(due.date in r.dates(due.date,due.date) && due.date <= nowMs.local().toLocalDate())
        require(db.one("SELECT 1 FROM finance_transactions WHERE recurrence_id=? AND occurrence_day=? LIMIT 1",r.id,day)==null)
        require(db.one("SELECT 1 FROM finance_recurrence_overrides WHERE recurrence_id=? AND occurrence_day=? AND skipped=1",r.id,day)==null)
        val opened = listOfNotNull(r.account,r.target).maxOf {
            requireNotNull(db.one("SELECT opened_at_ms FROM finance_accounts WHERE id=?",it)).toLong()
        }
        val at = maxOf(due.date.midnight(),opened)
        require(at <= nowMs && at.local().toLocalDate()==due.date)
        val source = Entry(account=r.account,title=r.title,amount=due.amount,currency=r.currency,atMs=at,
            category=r.category,merchant=r.merchant,store=r.store,counterparty=r.counterparty,notes=r.notes,
            tags=r.tags,rule=r.id,occurrence=due.date)
        if (r.target==null) payment(source) else {
            val target = source.copy(id=newId(),account=r.target,amount=requireNotNull(due.received),
                currency=requireNotNull(db.one("SELECT currency FROM finance_accounts WHERE id=?",r.target)))
            transfer(source,target,Transfer(newId(),source.id,target.id,r.quote,r.fee,r.feeCurrency))
        }
        sql("INSERT OR REPLACE INTO finance_recurrence_overrides VALUES (?,?,?,?,0,?,?)",
            r.id,day,due.amount.exact(),due.received?.exact(),source.id,nowMs)
    }
    fun budget(month: YearMonth, currency: String, amount: BigDecimal) {
        require(amount.signum()>0)
        sql("INSERT OR REPLACE INTO budgets VALUES (?,?,?)",month.toString(),currency,amount.exact())
    }
    fun preference(name: String, value: String) = sql("INSERT OR REPLACE INTO local_settings VALUES (?,?)",name,value)
    fun rename(kind: String, old: String?, value: String) {
        val name = value.trim().also { require(it.isNotBlank()) }
        when (kind) {
            "Category" -> if(old==null) category(name) else sql("UPDATE categories SET name=? WHERE name=?",name,old)
            "Tag" -> if(old==null) lookup("finance_tags",name) else sql("UPDATE finance_tags SET name=? WHERE name=?",name,old)
            "Product" -> if(old==null) lookup("finance_products",name) else {
                sql("UPDATE finance_products SET name=? WHERE id=?",name,old)
                sql("UPDATE finance_line_items SET name=? WHERE product_id=?",name,old)
            }
            "Store" -> if(old==null) store(name,null) else sql("UPDATE finance_stores SET name=? WHERE id=?",name,old)
            else -> error("Unknown catalogue")
        }
    }
    fun owned(name: String, entry: String, photo: String?) {
        require(name.isNotBlank())
        if(photo!=null) require(db.one("SELECT id FROM finance_attachments WHERE transaction_id=? AND id=?",entry,photo)!=null)
        sql("INSERT INTO finance_owned_items VALUES (?,?,?,?,?,?,NULL,NULL)",newId(),entry,name,photo,nowMs,nowMs)
    }
}
internal fun <T> ProfileStore.edit(snapshot: Ledger, description: String, block: LedgerWriter.() -> T) =
    change(snapshot.profile,description,snapshot.revision) { LedgerWriter(this).block() }
