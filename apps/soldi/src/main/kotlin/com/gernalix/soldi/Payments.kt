package com.gernalix.soldi

import com.gernalix.common.settings.HelpButton
import com.gernalix.common.settings.HelpKey

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import com.gernalix.common.storage.EpochMillis
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.*

private class EditableLine(
    val id:String=newId(),val product:String?=null, initial:String="", qty:String="1", priceText:String="",
) {
    var name by mutableStateOf(initial)
    var quantity by mutableStateOf(qty)
    var price by mutableStateOf(priceText)
    fun parse() = Purchase(id,name.trim().also{require(it.isNotBlank())},quantity.positive(),decimal(price),product)
}

internal fun String.tagSet() = split(',').map(String::trim).filter(String::isNotBlank).toSet()
internal fun String.addTag(value: String) = (tagSet()+value).joinToString(", ")

@Composable internal fun Suggestions(data:List<String>,chosen:String, select:(String)->Unit) {
    val items=data.distinct().filter { it.isNotBlank() && it!=chosen && (chosen.isBlank() || it.contains(chosen,true)) }.take(12)
    if(items.isNotEmpty()) ChoiceBar(items,chosen,select)
}

@Composable internal fun PaymentForm(m:WalletModel,d:Ledger,r:Route) {
    if(d.accounts.isEmpty()) {NeedAccount(m);return}
    val initial=remember { d }
    val seed=remember { r.seed ?: d.byId[r.id] }
    val receipt=r.scan
    val editing=r.page==Page.EDIT
    val income=seed?.let{it.amount.signum()>0} ?: (r.page==Page.NEW_INCOME)
    val preselected=seed?.account ?: d.accounts.firstOrNull{it.currency==receipt?.currency}?.id ?: d.defaultAccount(m)
    var account by remember { mutableStateOf(preselected) }
    val unit=d.byAccount.getValue(account).currency
    var value by remember { mutableStateOf(seed?.amount?.abs()?.editText() ?: receipt?.total.orEmpty()) }
    var name by remember { mutableStateOf(seed?.label ?: receipt?.merchant.orEmpty()) }
    var at by remember { mutableLongStateOf(seed?.atMs ?: EpochMillis.now()) }
    var category by remember { mutableStateOf(seed?.category.orEmpty()) }
    var merchant by remember { mutableStateOf(seed?.merchant ?: receipt?.merchant.orEmpty()) }
    var store by remember { mutableStateOf(seed?.store.orEmpty()) }
    var party by remember { mutableStateOf(seed?.counterparty.orEmpty()) }
    var notes by remember { mutableStateOf(seed?.notes.orEmpty()) }
    var tags by remember { mutableStateOf(seed?.tags?.joinToString(", ").orEmpty()) }
    var card by remember { mutableStateOf(seed?.card.orEmpty()) }
    var fromReceipt by remember { mutableStateOf(seed?.receipt==true || receipt!=null) }
    var count by remember { mutableStateOf("1") }
    var reminder by remember { mutableStateOf(seed?.reminderMs) }
    var options by remember { mutableStateOf(editing || receipt!=null || seed!=null) }
    var attachScan by remember { mutableStateOf(r.source!=null) }
    val lines=remember {
        mutableStateListOf<EditableLine>().also { list ->
            seed?.lines?.forEach { list.add(EditableLine(it.id,it.product,it.name,it.quantity.editText(),it.price.editText())) }
            receipt?.lines?.forEach {
                val alias=d.preferences["alias:"+it.description.lowercase()] ?: it.description
                val q=it.quantity?.takeIf{qty->qty.signum()>0} ?: BigDecimal.ONE
                val each=runCatching { it.unitPrice?.let(::decimal) ?: decimal(it.totalPrice).divide(q,12,RoundingMode.HALF_EVEN) }.getOrNull()
                list.add(EditableLine(initial=alias,qty=q.editText(),priceText=each?.editText().orEmpty()))
            }
        }
    }
    if(!editing && r.seed!=null) HelpRow("Repeat payment",HelpKey("transaction.repeat"))
    if(receipt!=null) {
        Pane(true) {
            HelpRow("Review receipt",HelpKey("transaction.receipt"))
            Hint("Check the total, account, date and items. Nothing is posted until you confirm.")
            receipt.dateTime?.let{PairLine("Printed date",it)}
            if(receipt.currency!=unit) Hint("Detected ${receipt.currency}. Check your selected account.",true)
            if(r.source!=null) SwitchRow("Keep original image",attachScan){attachScan=it}
        }
    }
    Field(if(income) "Amount received ($unit)" else "Total paid ($unit)",value,numeric=true,tag="amount"){value=it}
    Field("Title",name,tag="payment-title"){name=it}
    if(name.isNotEmpty()) {
        val template= !editing && seed==null && receipt==null
        val titles=remember(d.revision,template,income){ d.posted.filter { !template ||
            (it.id !in d.transferByEntry && (it.amount.signum()>0)==income) }.map{it.label} }
        if(template && titles.any{it!=name && it.contains(name,true)}) {
            HelpRow("Reuse last payment details",HelpKey("transaction.template"))
        }
        Suggestions(titles,name){selected->
            name=selected
            if(template) d.posted.latestPaymentTemplate(selected,income,d.transferByEntry.keys)?.let{example->
                account=example.account;value=example.amount.abs().editText();category=example.category
                merchant=example.merchant;store=example.store;party=example.counterparty
                notes=example.notes;tags=example.tags.joinToString(", ");fromReceipt=example.receipt
                card="";options=true
            }
        }
    }
    Choose("Account",account,d.byAccount.keys.toList(),d::accountLabel){account=it;card=""}
    val allowed=d.cards.filter{it.account==null || it.account==account}
    if(allowed.isNotEmpty()) Choose("Card",card,listOf("")+allowed.map{it.id},
        { id->allowed.find{it.id==id}?.label ?: "No card" }) { card=it }
    Field("Category",category){category=it}
    Suggestions(d.categories,category){category=it}
    MomentField("Payment date",at){at=it}
    if(receipt==null && !editing && seed==null && !income)
        Group { Cell("camera","Scan receipt","Read an image, then check every field"){m.go(Page.CAMERA)} }
    ActionButton(if(options) "Hide details" else "Add details and items",if(options) "minus" else "plus"){options=!options}
    if(options) {
        HelpRow("Details and items",HelpKey("transaction.items"))
        Field("Merchant",merchant){merchant=it}
        Suggestions(d.entries.map{it.merchant},merchant){merchant=it}
        Field("Store",store){store=it}
        Suggestions(d.stores.values.toList(),store){store=it}
        Field("Counterparty",party){party=it}
        Field("Tags, separated by commas",tags){tags=it}
        Suggestions(d.tags.filter { it !in tags.tagSet() },""){ tags=tags.addTag(it) }
        Field("Notes",notes,lines=true){notes=it}
        Heading("Purchased items","Add item"){lines.add(EditableLine())}
        lines.toList().forEachIndexed { index,line ->
            key(line.id) {
                Pane {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("Item ${index+1}",Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
                        if(seed?.attachments?.any{it.line==line.id}==true) Glyph("camera")
                        else Tool("trash","Remove item ${index+1}"){lines.remove(line)}
                    }
                    Field("Product",line.name){line.name=it}
                    Suggestions(d.products.values.toList(),line.name){line.name=it}
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Field("Quantity",line.quantity,Modifier.weight(1f),numeric=true){line.quantity=it}
                        Field("Unit price",line.price,Modifier.weight(1f),numeric=true){line.price=it}
                    }
                }
            }
        }
        if(lines.isNotEmpty()) {
            val total=runCatching{ lines.map{it.parse()}.fold(BigDecimal.ZERO){sum,item->sum+item.price*item.quantity} }.getOrNull()
            if(total!=null) Pane {
                PairLine("Items total",total.money(unit))
                if(runCatching { decimal(value).compareTo(total)!=0 }.getOrDefault(true))
                    Hint("Items differ from the payment. Only your confirmed total affects the balance.")
            }
        }
        if(!editing) {
            Field("Monthly instalments",count,numeric=true){count=it}
            val split=runCatching{splitAmount(value.positive(),unit,count.toInt())}.getOrNull()
            if(split!=null && split.size>1) Hint("${split.size} payments from ${split.first().money(unit)}. Items stay with the first payment.")
        }
        SwitchRow("Remind me",reminder!=null){reminder=if(it) maxOf(at,EpochMillis.now()+3600000L) else null}
        reminder?.let{ MomentField("Reminder",it){time->reminder=time} }
    }
    ActionButton(if(receipt!=null) "Confirm payment" else "Save payment","check",primary=true,enabled=!m.busy) {
        m.validate("Enter a positive amount and a title. Check each item and the instalment count."){
            val total=value.positive()
            require(name.isNotBlank())
            val base=seed ?: Entry(account=account,title=name,amount=total,currency=unit,atMs=at)
            val payment=base.copy(account=account,title=name.trim(),amount=if(income) total else -total,currency=unit,atMs=at,
                category=category.trim(),merchant=merchant.trim(),store=store.trim(),counterparty=party.trim(),notes=notes,
                tags=tags.tagSet(),card=card.nonempty(),reminderMs=reminder,receipt=fromReceipt,
                lines=lines.map{it.parse()})
            val times=count.toInt()
            splitAmount(total,unit,times)
            require(at>=d.byAccount.getValue(account).openedAtMs)
            m.save(initial,if(editing) "Payment edited" else "Payment added",Route(Page.PAYMENT,payment.id),success="Payment saved") {
                payment(payment,times)
                if(attachScan && r.source!=null) photo(m.host,r.source,payment.id,null)
                if(receipt!=null) receipt.lines.zip(payment.lines).forEach { (old,fresh)->
                    if(old.description!=fresh.name) preference("alias:"+old.description.lowercase(),fresh.name)
                }
            }
        }
    }
}

@Composable internal fun DetailPayment(m:WalletModel,d:Ledger,id:String) {
    val e=d.byId[id] ?: return Empty("list","This entry is unavailable in this profile.")
    val pair=d.transferByEntry[e.id]
    val deleted=e.deletedMs!=null
    var remove by remember { mutableStateOf(false) }
    Pane(true) {
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
            Stamp(if(pair==null) e.icon() else "repeat")
            Column {
                Text(e.label,fontSize=20.sp,fontWeight=FontWeight.Bold)
                Text(e.atMs.displayTime(),style=MaterialTheme.typography.bodyMedium)
            }
        }
        FitAmount(e.amount.money(e.currency,true),33,modifier=Modifier.fillMaxWidth())
        if(e.instalments!=null) Hint("Instalment ${e.instalment} of ${e.instalments}")
    }
    if(deleted) {
        Hint("This transaction is in recently deleted. Its original files are kept.")
        ActionButton("Restore transaction","history",primary=true){m.trash(d,e,false)}
        return
    }
    Pane {
        PairLine("Account",d.accountLabel(e.account))
        PairLine("Type",if(pair!=null) "Transfer" else if(e.amount.signum()>0) "Income" else "Expense")
        listOf("Category" to e.category,"Merchant" to e.merchant,"Store" to e.store,
            "Counterparty" to e.counterparty,"Tags" to e.tags.joinToString(", "),"Notes" to e.notes)
            .forEach { (key,value)->if(value.isNotBlank()) PairLine(key,value) }
        d.cards.find{it.id==e.card}?.let{PairLine("Card",it.label)}
        e.reminderMs?.let { PairLine("Reminder",it.displayTime()) }
        e.occurrence?.let { PairLine("Occurrence",it.display()) }
        if(e.id in d.banking.matches.values) Hint("Linked to a bank statement")
        if(pair!=null) {
            val a=d.byId.getValue(pair.source)
            val b=d.byId.getValue(pair.target)
            PairLine("From",d.accountLabel(a.account))
            PairLine("Debited",a.amount.abs().money(a.currency))
            PairLine("To",d.accountLabel(b.account))
            PairLine("Received",b.amount.money(b.currency))
            pair.quote?.let{PairLine("Quoted rate",it.editText())}
            PairLine("Effective rate",pair.effective(a.amount,b.amount).editText())
            pair.fee?.let{PairLine("Fee included",it.money(pair.feeCurrency ?: a.currency))}
        }
    }
    Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        ActionButton("Edit","edit",Modifier.weight(1f),primary=true){
            m.go(if(pair==null) Page.EDIT else Page.TRANSFER,e.id)
        }
        ActionButton("Repeat","repeat",Modifier.weight(1f)){
            if(pair!=null) m.go(Page.TRANSFER,e.id,"repeat") else
                m.go(Route(if(e.amount.signum()>0) Page.NEW_INCOME else Page.NEW_EXPENSE,seed=e.repeated(EpochMillis.now())))
        }
    }
    if(e.rule!=null && d.rules.any{it.id==e.rule}) {
        ActionButton("View schedule","calendar"){m.go(Page.RULE,e.rule)}
    } else {
        ActionButton("Create schedule","calendar"){m.go(Route(Page.RULE,seed=e))}
    }
    if(e.lines.isNotEmpty()) {
        Heading("Purchased items")
        Pane {
            e.lines.forEach { line->PairLine(line.name+" × "+line.quantity.editText(),(line.quantity*line.price).money(e.currency)) }
            HorizontalDivider(color=thin)
            PairLine("Items total",e.linesTotal.money(e.currency))
            PairLine("Confirmed total",e.amount.abs().money(e.currency))
            if(e.linesTotal.compareTo(e.amount.abs())!=0) Hint("Only the confirmed total is posted.")
        }
    }
    d.banking.current.firstOrNull{d.banking.matches[it.key]==e.id}?.let{movement->
        ActionButton("View bank movement","bank"){m.go(Route(Page.STATEMENT,statement=movement))}
    }
    d.receipts.filter{it.entry==e.id && !it.excluded}.forEach { receipt->
        Cell("mail",receipt.title,"Email receipt"){m.go(Page.RECEIPT,receipt.id)}
    }
    PaymentPhotos(m,d,e)
    ActionButton("Save as purchased item","shop"){m.go(Page.OWNED,e.id)}
    if(e.instalmentGroup!=null) {
        Heading("Instalment schedule")
        Transactions(m,d,d.posted.filter{it.instalmentGroup==e.instalmentGroup}.sortedBy{it.instalment},showDate=true)
    }
    ActionButton("Delete transaction","trash",destructive=true){remove=true}
    if(remove) Confirm(HelpKey("transaction.delete.prompt"),"Move to recently deleted?",if(pair==null) "You can recover the payment and its originals." else
        "Both sides of the transfer will move together.","Delete",{remove=false}){remove=false;m.trash(d,e,true)}
}

// Shared per route, independent of title, locale and row count.
internal val help_PAYMENT = HelpKey("transaction.detail")
internal val help_NEW_EXPENSE = HelpKey("transaction.expense")
internal val help_NEW_INCOME = HelpKey("transaction.income")
internal val help_EDIT = HelpKey("transaction.edit")
