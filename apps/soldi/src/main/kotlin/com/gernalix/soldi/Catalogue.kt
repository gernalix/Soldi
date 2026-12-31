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

@Composable internal fun Catalogue(m:WalletModel,d:Ledger,r:Route) {
    when(r.page) {
        Page.RENAME -> {
            val label=when(r.extra){
                "Product" -> d.products[r.id]
                "Store" -> d.stores[r.id]
                else -> r.id
            }
            var value by remember { mutableStateOf(label.orEmpty()) }
            Field(r.extra,value){value=it}
            if(r.id.isNotBlank()) Hint("Renaming updates linked records in this profile.")
            ActionButton("Save","check",primary=true,enabled=value.isNotBlank()){
                m.save(d,r.extra+" saved"){rename(r.extra,r.id.nonempty(),value)}
            }
        }
        Page.PRICE -> {
            val product=d.products[r.id] ?: return
            Heading(product,"Edit"){m.go(Page.RENAME,r.id,"Product")}
            val repeated=field(FacetKind.PRODUCT,product,r.id)
            if(repeated!=null && d.facets.isLink(repeated)) ActionButton("Matching records","list"){ m.related(repeated.key) }
            val lines=d.posted.flatMap{e->e.lines.filter{it.product==r.id}.map{e to it}}
            lines.groupBy{it.first.currency}.forEach { (currency,matches)->
                Pane(true) {
                    PairLine("Lowest unit price",matches.minOf{it.second.price}.money(currency))
                    PairLine("Highest unit price",matches.maxOf{it.second.price}.money(currency))
                    PairLine("Total quantity",matches.fold(BigDecimal.ZERO){sum,pair->sum+pair.second.quantity}.editText())
                }
            }
            Collection(lines,"No purchases yet."){(entry,line),split->
                Cell("shop",entry.store.ifBlank{entry.merchant.ifBlank{entry.label}},entry.day.display()+" · ×"+line.quantity.editText(),
                    line.price.money(entry.currency),split=split){m.openTransaction(entry.id)}
            }
        }
        Page.OWNED -> {
            val entry=d.byId[r.id]
            if(entry!=null) {
                HelpRow("New purchased item",HelpKey("purchased.add"))
                var name by remember { mutableStateOf(entry.label) }
                var photo by remember { mutableStateOf(entry.attachments.firstOrNull()?.id.orEmpty()) }
                Field("Item name",name){name=it}
                Suggestions(entry.lines.map{it.name},""){name=it}
                if(entry.attachments.isNotEmpty()) Choose("Main image",photo,listOf("")+entry.attachments.map{it.id},
                    {id->entry.attachments.firstOrNull{it.id==id}?.title ?: "No image"}){photo=it}
                ActionButton("Save item","check",primary=true){
                    m.save(d,"Purchased item saved"){owned(name.trim(),entry.id,photo.nonempty())}
                }
            } else {
                var status by remember{mutableStateOf("Active")}
                ChoiceBar(listOf("Active","Archived","Disposed"),status){status=it}
                val records=d.owned.filter{
                    when(status){
                        "Disposed" -> it.disposedMs!=null
                        "Archived" -> it.archivedMs!=null && it.disposedMs==null
                        else -> it.archivedMs==null && it.disposedMs==null
                    }
                }
                if(records.isEmpty()) Empty("shop","Choose a transaction to keep a purchased item here.")
                records.forEach { item->
                    val parent=d.byId.getValue(item.transaction)
                    Pane {
                        Text(item.name,style=MaterialTheme.typography.titleMedium)
                        Hint(parent.label+" · "+parent.day.display())
                        if(item.photo!=null) TextButton(onClick={m.go(Page.IMAGE,item.photo)}){Text("View image")}
                        ActionButton("Purchase record","file"){m.openTransaction(parent.id)}
                        Row {
                            TextButton(onClick={
                                m.save(d,"Item status updated",stay=true){
                                    db.updateSql("UPDATE finance_owned_items SET archived_at_ms=?,disposed_at_ms=NULL,updated_at_ms=? WHERE id=?",
                                        if(status=="Active") nowMs else null,nowMs,item.id)
                                }
                            }){Text(if(status=="Active") "Archive" else "Restore")}
                            if(status!="Disposed") TextButton(onClick={
                                m.save(d,"Item disposed",stay=true){
                                    db.updateSql("UPDATE finance_owned_items SET disposed_at_ms=?,updated_at_ms=? WHERE id=?",nowMs,nowMs,item.id)
                                }
                            }){Text("Mark disposed")}
                        }
                    }
                }
                ActionButton("Find purchase","search"){m.go(Page.SEARCH)}
                Heading("All purchased products","Stores"){m.go(Page.PRODUCTS)}
                Collection(d.products.toList(),"No products yet."){ (key,name),split->
                    Cell("shop",name,"Price history",split=split){m.go(Page.PRICE,key)}
                }
            }
        }
        else -> {
            val types=if(r.page==Page.CATALOGUE) listOf("Category","Tag") else listOf("Product","Store")
            var type by remember { mutableStateOf(types.first()) }
            var filter by remember { mutableStateOf("") }
            ChoiceBar(types,type){type=it;filter=""}
            Field("Filter",filter){filter=it}
            val entries=when(type){
                "Category" -> d.categories.associateWith{it}
                "Tag" -> d.tags.associateWith{it}
                "Product" -> d.products
                else -> d.stores
            }
            Heading(type,"Add"){m.go(Page.RENAME,extra=type)}
            Collection(entries.toList().filter{it.second.contains(filter,true)},"No matches.") { (key,name),split->
                val items=d.posted.filter { e->when(type){
                    "Category" -> e.category==name
                    "Tag" -> name in e.tags
                    "Product" -> e.lines.any{it.product==key}
                    else -> d.facetSources.payments[e.id]?.store==key
                }}
                val value=when(type){
                    "Category" -> field(FacetKind.CATEGORY,name,name)
                    "Tag" -> field(FacetKind.TAG,name,d.facetSources.tags[name] ?: name)
                    "Product" -> field(FacetKind.PRODUCT,name,key)
                    else -> field(FacetKind.STORE,name,key)
                }
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        Cell(if(type=="Product" || type=="Store") "shop" else "tag",name,split=split,
                            fields={
                                ValueTitle(m,d,value?.display ?: name,value)
                                Hint("${items.size} transactions")
                            }){
                            if(type=="Product") m.go(Page.PRICE,key) else m.go(Page.SEARCH,name)
                        }
                    }
                    Tool("edit","Rename $name"){m.go(Page.RENAME,key,type)}
                }
            }
        }
    }
}

@Composable internal fun EvidencePages(m:WalletModel,d:Ledger,r:Route) {
    when(r.page) {
        Page.MAIL -> {
            var excluded by remember { mutableStateOf(false) }
            SwitchRow("Show excluded receipts",excluded){excluded=it}
            Collection(d.receipts.filter{it.excluded==excluded},"No receipts. Add a purchase record below."){item,split->
                val detail=listOfNotNull(item.merchant,item.day.display(),if(item.entry!=null) "Linked" else "Review")
                Cell("mail",item.title,detail.joinToString(" · "),item.amount?.money(item.currency ?: m.unit),split=split){
                    m.go(Page.RECEIPT,item.id)
                }
            }
            ActionButton("Add receipt","plus",primary=true){m.go(Page.RECEIPT)}
        }
        Page.RECEIPT -> {
            val old=d.receipts.find{it.id==r.id}
            var title by remember {mutableStateOf(old?.title.orEmpty())}
            var merchant by remember {mutableStateOf(old?.merchant.orEmpty())}
            var amount by remember {mutableStateOf(old?.amount?.editText().orEmpty())}
            var date by remember {mutableStateOf(old?.day ?: LocalDate.now())}
            var currency by remember {mutableStateOf(old?.currency ?: m.unit)}
            var linked by remember {mutableStateOf(old?.entry.orEmpty())}
            Field("Receipt title",title){title=it}
            Field("Merchant",merchant){merchant=it}
            old?.orderNumber?.let{PairLine("Order",it)}
            old?.bankReference?.let{reference->
                d.banking.current.firstOrNull{it.receiptKey==reference}?.let{item->
                    Cell("bank",item.title.ifBlank{item.bank},"Bank movement · "+item.bank,item.amount.money(item.currency)){
                        m.go(Route(Page.STATEMENT,statement=item))
                    }
                }
            }
            DateField("Purchase date",date){date=it}
            Field("Amount",amount,numeric=true){amount=it}
            Field("Currency",currency){currency=it.uppercase(Locale.ROOT).take(3)}
            val value=runCatching{amount.positive()}.getOrNull()
            val possible=d.posted.filter { e->
                e.id==old?.entry || (e.currency==currency && value!=null && e.amount.abs().compareTo(value)==0 &&
                    e.id !in d.transferByEntry && d.receipts.none{it.entry==e.id})
            }
            Choose("Matching payment",linked,listOf("")+possible.map{it.id},{id->
                d.byId[id]?.let{it.label+" · "+it.day.display()} ?: "Unlinked"
            }){linked=it}
            Hint("A receipt can link to one existing payment. Saving it does not change your balance.")
            ActionButton("Save receipt","check",primary=true){
                m.validate{
                    require(title.isNotBlank() && currency.matches(Regex("[A-Z]{3}")))
                    val total=amount.nonempty()?.positive()?.exact()
                    require(linked.isEmpty() || possible.any{it.id==linked})
                    m.save(d,"Receipt saved"){
                        if(old==null) db.updateSql("""INSERT INTO mail_receipts(id,title,merchant,amount,currency,received_at_ms,
                            purchase_day,transaction_id) VALUES (?,?,?,?,?,?,?,?)""",
                            newId(),title,merchant,total,currency,nowMs,date.toString(),linked.nonempty())
                        else db.updateSql("""UPDATE mail_receipts SET title=?,merchant=?,amount=?,currency=?,
                            purchase_day=?,transaction_id=? WHERE id=?""",title,merchant,total,currency,date.toString(),linked.nonempty(),old.id)
                    }
                }
            }
            if(old!=null) ActionButton(if(old.excluded) "Restore receipt" else "Exclude receipt","archive"){
                m.save(d,"Receipt visibility changed"){db.updateSql("UPDATE mail_receipts SET excluded=? WHERE id=?",(!old.excluded).bit(),old.id)}
            }
        }
        Page.SUBSCRIPTIONS -> {
            val launcher=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
                if(uri!=null) m.save(d,"Subscription catalogue imported",stay=true,success="Subscriptions imported"){
                    val items=requireNotNull(m.host.contentResolver.openInputStream(uri)).use{PlaySubscriptionJson.read(it)}
                    require(items.isNotEmpty())
                    items.forEach{item->
                        db.updateSql("""INSERT OR IGNORE INTO subscriptions(id,title,amount,currency,renewal_at_ms,expires_at_ms,period,status)
                            VALUES (?,?,?,?,?,?,?,?)""",item.key,item.title,item.amount?.exact(),item.currency,
                            item.renewal?.let{EpochMillis.from(it)},item.expiration?.let{EpochMillis.from(it)},item.period?.toString(),item.state)
                        db.updateSql("""UPDATE subscriptions SET title=?,amount=?,currency=?,renewal_at_ms=?,
                            expires_at_ms=?,period=?,status=?,confirmed=1 WHERE id=?""",item.title,item.amount?.exact(),
                            item.currency,item.renewal?.let{EpochMillis.from(it)},item.expiration?.let{EpochMillis.from(it)},
                            item.period?.toString(),item.state,item.key)
                    }
                }
            }
            HelpRow("Import plans",HelpKey("subscription.import"))
            Hint("Renewals are forecasts. Import a local Play export or enter a plan manually.")
            ActionButton("Import JSON or ZIP","file"){launcher.launch(arrayOf("application/json","application/zip","application/octet-stream"))}
            Heading("Plans","Add plan"){m.go(Page.SUBSCRIPTION)}
            Collection(d.subscriptions,"No subscriptions yet."){item,split->
                val status=if(item.confirmed) item.status else "Needs review"
                Cell("repeat",item.title,status+" · "+(item.renewalMs?.local()?.toLocalDate()?.display() ?: "No renewal date"),
                    item.amount?.money(item.currency.orEmpty()),split=split){m.go(Page.SUBSCRIPTION,item.id)}
            }
        }
        else -> {
            val old=d.subscriptions.find{it.id==r.id}
            var name by remember {mutableStateOf(old?.title.orEmpty())}
            var price by remember {mutableStateOf(old?.amount?.editText().orEmpty())}
            var currency by remember {mutableStateOf(old?.currency ?: m.unit)}
            var renewal by remember {mutableStateOf(old?.renewalMs ?: if(old==null) EpochMillis.now() else null)}
            var term by remember {mutableStateOf(old?.period ?: "P1M")}
            var active by remember {mutableStateOf(old==null || old.status.uppercase() in listOf("ACTIVE","SUBSCRIPTION_STATE_ACTIVE"))}
            Field("Plan",name){name=it}
            Field("Price",price,numeric=true){price=it}
            Field("Currency",currency){currency=it.uppercase(Locale.ROOT).take(3)}
            Choose("Period",term,(listOf("P1W","P1M","P3M","P6M","P1Y")+term).distinct(),{
                when(it){"P1W"->"Weekly";"P1M"->"Monthly";"P3M"->"Quarterly";"P6M"->"Every six months";"P1Y"->"Yearly";else->it}
            }){term=it}
            SwitchRow("Active",active){active=it}
            SwitchRow("Set next renewal",renewal!=null){renewal=if(it) EpochMillis.now() else null}
            renewal?.let{MomentField("Next renewal",it){time->renewal=time}}
            old?.expiryMs?.let{PairLine("Expires",it.displayTime())}
            val projection=runCatching{PlaySubscription("",name,null,if(active) "ACTIVE" else "PAUSED",
                renewal?.let{EpochMillis.instant(it)},old?.expiryMs?.let{EpochMillis.instant(it)},price.positive(),currency,Period.parse(term),"")}.getOrNull()
            projection?.annualCost()?.let{PairLine("Annual estimate",it.setScale(2,RoundingMode.HALF_UP).money(currency))}
            projection?.renewalDates(LocalDate.now(),LocalDate.now().plusMonths(3))?.take(6)?.forEach{PairLine("Forecast",it.display())}
            if(old!=null) {
                val matches=d.banking.current.filter{d.banking.plans[it.key]==old.id}
                if(matches.isNotEmpty()) {
                    Heading("Linked bank movements")
                    matches.forEach { item->
                        Cell("bank",item.title.ifBlank{item.bank},item.day?.display() ?: item.bank,item.amount.money(item.currency)){
                            m.go(Route(Page.STATEMENT,statement=item))
                        }
                    }
                }
            }
            ActionButton("Save plan","check",primary=true){
                m.validate {
                    require(name.isNotBlank() && currency.matches(Regex("[A-Z]{3}")))
                    val total=price.nonempty()?.let(::decimal)?.also{require(it.signum()>=0)}?.exact()
                    val state=if(active) "ACTIVE" else "PAUSED"
                    m.save(d,"Subscription saved"){
                        if(old==null) db.updateSql("""INSERT INTO subscriptions(id,title,amount,currency,renewal_at_ms,period,status)
                            VALUES (?,?,?,?,?,?,?)""",newId(),name,total,currency,renewal,term,state)
                        else db.updateSql("""UPDATE subscriptions SET title=?,amount=?,currency=?,renewal_at_ms=?,
                            period=?,status=?,confirmed=1 WHERE id=?""",name,total,currency,renewal,term,state,old.id)
                    }
                }
            }
        }
    }
}

// Shared per route, independent of title, locale and row count.
internal val help_CATALOGUE = HelpKey("category.tags")
internal val help_PRODUCTS = HelpKey("product.stores")
internal val help_OWNED = HelpKey("purchased")
internal val help_RENAME = HelpKey("list.edit")
internal val help_SUBSCRIPTIONS = HelpKey("subscriptions")
internal val help_SUBSCRIPTION = HelpKey("subscription.edit")
internal val help_MAIL = HelpKey("receipt.list")
internal val help_RECEIPT = HelpKey("receipt.edit")
internal val help_PRICE = HelpKey("product.history")
