package com.gernalix.soldi

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.gernalix.common.storage.ProfileStore
import java.time.LocalDate
import java.time.YearMonth

internal inline fun <T> SQLiteDatabase.rows(sql: String, vararg args: String, mapper: Cursor.() -> T): List<T> =
    rawQuery(sql, args).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.mapper()) } }
internal fun Cursor.str(i: Int): String = getString(i).orEmpty()
internal fun Cursor.optional(i: Int): String? = if (isNull(i)) null else getString(i)
internal fun Cursor.ms(i: Int): Long? = if (isNull(i)) null else getLong(i)
internal fun Cursor.dec(i: Int) = optional(i)?.let(::decimal)
internal fun SQLiteDatabase.updateSql(statement: String, vararg args: Any?) {
    check(inTransaction())
    if (args.isEmpty()) execSQL(statement) else execSQL(statement, args)
}
internal fun SQLiteDatabase.one(statement: String, vararg args: String) =
    rows(statement, *args) { optional(0) }.singleOrNull()

internal fun SQLiteDatabase.validateFinance() {
    fun reject(sql: String) = rawQuery(sql, null).use { require(!it.moveToFirst()) }
    reject("""SELECT 1 FROM finance_transactions t JOIN finance_accounts a ON t.account_id=a.id
        WHERE t.occurred_at_ms<a.opened_at_ms OR (t.occurrence_day IS NOT NULL AND t.recurrence_id IS NULL) LIMIT 1""")
    reject("""SELECT 1 FROM finance_transfers x JOIN finance_transactions a ON x.source_id=a.id
        JOIN finance_transactions b ON x.target_id=b.id WHERE a.account_id=b.account_id
        OR a.deleted_at_ms IS NOT b.deleted_at_ms OR a.occurred_at_ms<>b.occurred_at_ms LIMIT 1""")
    reject("""SELECT 1 FROM finance_transfers x JOIN finance_transfers y ON x.target_id=y.source_id LIMIT 1""")
    reject("""SELECT 1 FROM finance_owned_items i JOIN finance_attachments a ON a.id=i.primary_attachment
        WHERE a.transaction_id<>i.transaction_id LIMIT 1""")
    reject("""SELECT 1 FROM finance_recurrence_overrides o JOIN finance_transactions t ON t.id=o.transaction_id
        WHERE t.recurrence_id IS NOT o.recurrence_id OR t.occurrence_day IS NOT o.occurrence_day LIMIT 1""")
    reject("""SELECT 1 FROM finance_attachments a JOIN local_documents d ON a.document_id=d.id
        WHERE a.kind IN ('PHOTO','PHOTO_ITEM') AND d.mime NOT LIKE 'image/%' LIMIT 1""")
    reject("""SELECT 1 FROM bank_mapping m JOIN finance_cards c ON c.id=m.card_id
        WHERE c.account_id IS NOT NULL AND c.account_id<>m.ledger_account LIMIT 1""")
    rows("SELECT opening_balance FROM finance_accounts UNION ALL SELECT amount FROM finance_transactions") { decimal(str(0)) }
    rows("""SELECT s.amount,d.amount,x.quoted_rate,x.fee_amount FROM finance_transfers x
        JOIN finance_transactions s ON s.id=x.source_id JOIN finance_transactions d ON d.id=x.target_id""") {
        require(decimal(str(0)).signum()<0 && decimal(str(1)).signum()>0)
        dec(2)?.let { require(it.signum()>0) }
        dec(3)?.let { require(it.signum()>=0) }
    }
    rows("SELECT quantity,unit_price FROM finance_line_items") { str(0).positive(); decimal(str(1)) }
    rows("SELECT start_day,end_day,amount,target_amount,quoted_rate,fee_amount FROM finance_recurrences") {
        LocalDate.parse(str(0)); optional(1)?.let(LocalDate::parse)
        require(decimal(str(2)).signum()!=0)
        dec(3); dec(4); dec(5)
    }
    rows("SELECT occurrence_day,amount,target_amount FROM finance_recurrence_overrides") {
        LocalDate.parse(str(0)); dec(1); dec(2)
    }
    rows("SELECT month,amount FROM budgets") { YearMonth.parse(str(0)); str(1).positive() }
    rows("SELECT booking_day,amount,currency,status FROM statement_history") {
        optional(0)?.let(LocalDate::parse); bankAmount(str(1)); bankCurrency(str(2)); bankStatus(str(3))
    }
}

/** A single read under the profile lock pairs the data with the exact editor revision. */
internal fun ProfileStore.ledger(archive: StatementFieldCache? = null): Ledger = synchronized(this) {
    val profile = profiles().active
    val current = revision()
    read(profile.id) {
        val accounts = rows("SELECT id,name,currency,opening_balance,opened_at_ms,included FROM finance_accounts ORDER BY name,id") {
            Account(str(0), str(1), str(2), decimal(str(3)), getLong(4), getInt(5) == 1)
        }
        val cards = rows("SELECT id,name,network,bank,account_id,last_four,expiry,manual_status,number FROM finance_cards ORDER BY name,id") {
            CardInfo(str(0), str(1), str(2), str(3), optional(4), str(5), str(6), str(7), optional(8))
        }
        fun tagLinks(owner: String) = rows("""SELECT l.${owner}_id,t.name FROM finance_${owner}_tags l
            JOIN finance_tags t ON t.id=l.tag_id ORDER BY t.name""") { str(0) to str(1) }.groupBy({it.first}, {it.second})
        val tags = tagLinks("transaction")
        val ruleTags = tagLinks("recurrence")
        val lines = rows("""SELECT l.transaction_id,l.id,l.name,l.quantity,l.unit_price,l.product_id FROM finance_line_items l
            ORDER BY l.transaction_id,l.position,l.id""") {
            str(0) to Purchase(str(1), str(2), decimal(str(3)), decimal(str(4)), optional(5))
        }.groupBy({it.first}, {it.second})
        val attachments = rows("""SELECT a.id,a.transaction_id,a.line_id,a.document_id,a.title,d.mime,d.bytes,
            substr(i.ocr_text,1,8192),substr(i.labels,1,2048) FROM finance_attachments a
            JOIN local_documents d ON d.id=a.document_id LEFT JOIN finance_photo_index i ON i.attachment_id=a.id
            ORDER BY a.created_at_ms,a.id""") {
            Attachment(str(0),str(1),optional(2),str(3),str(4),str(5),getLong(6),str(7)+" "+str(8))
        }.groupBy { it.entry }
        val identities = mutableMapOf<String,PaymentRefs>()
        val entries = rows("""SELECT t.id,t.account_id,n.name,t.amount,t.currency,t.occurred_at_ms,t.category,c.name,
            s.name,t.counterparty,t.notes,t.card_id,t.reminder_at_ms,t.from_receipt,t.deleted_at_ms,t.recurrence_id,
            t.occurrence_day,t.instalment_group,t.instalment_no,t.instalment_count,t.title_id,t.chain_id,t.store_id,t.macro_id,m.title
            FROM finance_transactions t LEFT JOIN finance_macros m ON m.id=t.macro_id
            LEFT JOIN finance_titles n ON n.id=t.title_id LEFT JOIN finance_chains c ON c.id=t.chain_id
            LEFT JOIN finance_stores s ON s.id=t.store_id ORDER BY t.occurred_at_ms DESC,t.id""") {
            val id = str(0)
            identities[id] = PaymentRefs(optional(20),optional(21),optional(22),optional(23),str(24))
            Entry(id,str(1),str(2),decimal(str(3)),str(4),getLong(5),str(6),str(7),str(8),str(9),str(10),
                tags[id].orEmpty().toSet(),optional(11),ms(12),getInt(13)==1,lines[id].orEmpty(),
                attachments[id].orEmpty(),ms(14),optional(15),optional(16)?.let(LocalDate::parse),optional(17),
                ms(18)?.toInt(),ms(19)?.toInt())
        }
        val transfers = rows("SELECT id,source_id,target_id,quoted_rate,fee_amount,fee_currency FROM finance_transfers") {
            Transfer(str(0),str(1),str(2),dec(3),dec(4),optional(5))
        }
        val rules = rows("""SELECT r.id,r.title,r.account_id,r.amount,r.currency,r.start_day,r.end_day,
            r.cadence,r.day_of_month,r.last_weekday,r.enabled,r.reminder_days,r.target_account,r.target_amount,
            r.quoted_rate,r.fee_amount,r.fee_currency,r.merchant,r.counterparty,s.name,r.category,r.notes
            FROM finance_recurrences r LEFT JOIN finance_stores s ON s.id=r.store_id ORDER BY r.title,r.id""") {
            val start = LocalDate.parse(str(5))
            Rule(str(0),str(1),str(2),decimal(str(3)),str(4),start,optional(6)?.let(LocalDate::parse),
                Cadence.valueOf(str(7)),ms(8)?.toInt() ?: start.dayOfMonth,getInt(9)==1,getInt(10)==1,
                ms(11)?.toInt(),optional(12),dec(13),dec(14),dec(15),optional(16),str(17),str(18),
                str(19),str(20),str(21),ruleTags[str(0)].orEmpty().toSet())
        }
        val exceptions = rows("""SELECT recurrence_id,occurrence_day,amount,target_amount,skipped,transaction_id
            FROM finance_recurrence_overrides""") {
            (str(0) to LocalDate.parse(str(1))) to ExceptionDay(dec(2),dec(3),getInt(4)==1,optional(5))
        }.toMap()
        val bank = statements()
        val tagIds = rows("SELECT name,id FROM finance_tags ORDER BY name") { str(0) to str(1) }.toMap()
        val refs = FacetSources(identities,tagIds)
        Ledger(profile.id,profile.name,current,accounts,cards,entries,transfers,rules,exceptions,
            rows("SELECT month,currency,amount FROM budgets") { Budget(YearMonth.parse(str(0)),str(1),decimal(str(2))) },
            rows("SELECT name,query FROM saved_searches ORDER BY name") { str(0) to str(1) }.toMap(),
            rows("SELECT name,value FROM local_settings") { str(0) to str(1) }.toMap(),
            rows("SELECT id,name FROM finance_products ORDER BY name") { str(0) to str(1) }.toMap(),
            rows("SELECT id,name FROM finance_stores ORDER BY name") { str(0) to str(1) }.toMap(),
            rows("SELECT name FROM categories ORDER BY name") { str(0) },
            tagIds.keys.toList(),
            rows("""SELECT id,title,amount,currency,renewal_at_ms,expires_at_ms,period,status,confirmed
                FROM subscriptions ORDER BY renewal_at_ms""") {
                Subscription(str(0),str(1),dec(2),optional(3),ms(4),ms(5),optional(6),str(7),getInt(8)==1)
            },
            rows("""SELECT id,title,merchant,amount,currency,purchase_day,received_at_ms,transaction_id,excluded,bank_reference,order_number
                FROM mail_receipts ORDER BY received_at_ms DESC""") {
                MailReceipt(str(0),str(1),optional(2),dec(3),optional(4),optional(5)?.let(LocalDate::parse)
                    ?: getLong(6).local().toLocalDate(),optional(7),getInt(8)==1,optional(9),optional(10))
            },
            rows("SELECT id,name,transaction_id,primary_attachment,archived_at_ms,disposed_at_ms FROM finance_owned_items ORDER BY name") {
                Owned(str(0),str(1),str(2),optional(3),ms(4),ms(5))
            },
            rows("SELECT name,document_id,saved_at_ms FROM purchase_evidence ORDER BY saved_at_ms DESC") {
                RecordFile(str(0),str(1),getLong(2))
            }, bank,archive?.read(this,profile.id,bank,refs) ?: refs)
    }
}
