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

@Composable internal fun BankingPages(m:WalletModel,d:Ledger,r:Route) {
    val data=d.banking
    val settings=settingsAction("PRODUCT_SETTINGS")
    when(r.page) {
        Page.CHECKS -> AlertPreferences(m,d)
        Page.ASSOCIATION -> {
            val bank=data.banks.firstOrNull{it.id==r.id} ?: return
            val mapping=data.mappings[r.id to r.extra]
            val allowed=d.accounts.filter{it.currency==r.extra}
            var wallet by remember { mutableStateOf(mapping?.account.orEmpty()) }
            var card by remember { mutableStateOf(mapping?.card.orEmpty()) }
            val cards=d.cards.filter{it.account==null || it.account==wallet}
            Heading(bank.bank+" · "+r.extra)
            Pane {
                Hint("Choose the account for comparison and a default card for confirmed imports. This keeps both ledgers separate.")
                Choose("Local account",wallet,listOf("")+allowed.map{it.id},{if(it=="") "Unlinked" else d.accountLabel(it)}){
                    wallet=it;card=""
                }
                if(wallet.isNotEmpty() && cards.isNotEmpty()) Choose("Card (optional)",card,listOf("")+cards.map{it.id},
                    {id->cards.find{it.id==id}?.label ?: "No card"}){card=it}
                ActionButton("Save link","check",primary=true){
                    m.save(d,"Bank account link changed"){associate(r.id,r.extra,wallet.nonempty(),card.nonempty())}
                }
            }
            if(allowed.isEmpty()) ActionButton("Add account","plus"){m.go(Page.NEW_ACCOUNT)}
            val balance=data.balances.filter { it.external==r.id && it.currency==r.extra && it.kind=="ITBD" &&
                it.seenMs==data.fetchedAtMs }.singleOrNull()
            if(balance!=null && wallet.isNotBlank()) {
                val local=d.byAccount.getValue(wallet)
                val sameDay=balance.day==null || balance.day==balance.seenMs.local().toLocalDate()
                if(sameDay && balance.seenMs>=local.openedAtMs) {
                    val recorded=d.balance(local,balance.seenMs)
                    Pane {
                        PairLine("Booked",balance.value.money(r.extra))
                        PairLine("Local at reading",recorded.money(r.extra))
                        PairLine("Difference",(balance.value-recorded).money(r.extra,true))
                        Hint("As of "+balance.seenMs.displayTime()+". Pending and future entries may affect a comparison.")
                    }
                } else Hint("The dates differ. Check the original statement before adjusting your ledger.")
            }
            val observed=d.cards.filter{it.id in data.observedCards[r.id].orEmpty()}
            if(observed.isNotEmpty()){
                Heading("Cards in saved statements")
                Hint("A matching bank and last four digits are clues. Check the original before choosing a default card.")
                observed.forEach { card -> Cell("card",card.label,"Card details"){m.go(Page.CARD,card.id)} }
            }
            Heading("History")
            BalanceRows(data.balances.filter{it.external==r.id && it.currency==r.extra})
        }
        Page.STATEMENT -> {
            val item=data.current.singleOrNull { it.key==r.statement?.key }
                ?: return Empty("bank","This movement is no longer available.")
            val mapping=data.mapping(item)
            val linked=data.matches[item.key]?.let{d.byId[it]}
            Pane(true) {
                Text(item.title.ifBlank{item.bank},fontWeight=FontWeight.Bold,fontSize=20.sp)
                FitAmount(item.amount.money(item.currency,true),30,modifier=Modifier.fillMaxWidth())
                PairLine("Bank",item.bank)
                PairLine("Status",item.status.statusName())
                PairLine("Booking date",item.day?.display() ?: "Unknown")
                PairLine("First observed",item.seenMs.displayTime())
                if(mapping!=null) PairLine("Local",d.accountLabel(mapping.account))
            }
            when {
                linked!=null -> {
                    Hint(if(linked.deletedMs==null) "Already linked. This movement cannot be imported again." else
                        "This payment is in recently deleted. Recover the original to avoid a duplicate.")
                    ActionButton("View linked payment","card"){m.openTransaction(linked.id)}
                }
                !item.booked -> Hint("Only dated, booked movements with a non-zero amount can be imported.")
                mapping==null -> ActionButton("Link account","bank"){m.go(Page.ASSOCIATION,item.external,item.currency)}
                else -> {
                    val candidates=d.candidates(item)
                    val review=d.needsReview(item)
                    var reviewed by remember{mutableStateOf(false)}
                    var verify by remember{mutableStateOf(false)}
                    var selected by remember{mutableStateOf<String?>(null)}
                    if(review) Pane {
                        Text("Review possible duplicates",fontWeight=FontWeight.SemiBold)
                        Hint("Compare amounts, dates and pending items. Link an existing payment when it describes the same purchase.")
                    }
                    if(candidates.isNotEmpty()) {
                        Heading("Existing payments")
                        Group {
                            candidates.forEachIndexed { index,candidate->
                                val available=candidate.deletedMs==null && candidate.id !in data.matches.values
                                val action=when {
                                    candidate.deletedMs!=null -> "Recently deleted"
                                    available -> "Link payment"
                                    else -> "Already linked"
                                }
                                Cell("card",candidate.label,candidate.day.display()+" · "+action,
                                    candidate.amount.money(candidate.currency,true),split=index>0) {
                                    if(available){selected=candidate.id;verify=true} else m.openTransaction(candidate.id)
                                }
                            }
                        }
                    }
                    if(review) SwitchRow("This is a separate purchase",reviewed,
                        "I checked existing entries, deleted items and the bank statement."){reviewed=it}
                    ActionButton("Import as new payment","plus",primary=true,enabled=!review || reviewed){
                        selected=null;verify=true
                    }
                    if(verify) Confirm(if(selected==null) HelpKey("bank.import") else HelpKey("bank.link"),
                        if(selected==null) "Record this movement?" else "Link existing payment?",
                        if(selected==null) "One payment will change your balance by "+item.amount.money(item.currency,true)+"."
                        else "The existing entry and amount will stay unchanged.","Confirm",{verify=false}){
                        verify=false
                        val chosen=selected
                        m.save(d,"Bank statement reviewed",success="Movement linked"){match(d,item,chosen,reviewed)}
                    }
                }
            }
            StatementEvidence(m,d,item)
            Heading("Observed versions")
            Collection(data.history.filter{it.key==item.key},"No versions."){version,split->
                Cell("history",version.status.statusName(),version.seenMs.displayTime(),version.amount.money(version.currency,true),split=split)
            }
        }
        Page.BALANCES -> {
            Heading("Original statements")
            Collection(data.archives,"No archived documents."){record,split->
                Cell("file",record.title,record.dateMs.displayTime(),split=split){m.go(Page.DOCUMENT,record.document)}
            }
            Heading("Balance history")
            BalanceRows(data.balances)
        }
        else -> {
            var active by remember {mutableStateOf("")}
            var query by remember {mutableStateOf("")}
            var kind by remember {mutableStateOf("All")}
            Pane(true) {
                Text("Read-only access",fontSize=19.sp,fontWeight=FontWeight.SemiBold)
                Hint(data.fetchedAtMs?.let{"Last complete reading · "+it.displayTime()}
                    ?: "No offline statements yet. Access and automatic refresh are optional.")
                ActionButton("Access and refresh","gear",primary=true,action=settings)
                TextButton(onClick={m.go(Page.CHECKS)}) { Glyph("notifications",18);Spacer(Modifier.width(6.dp));Text("Balance alerts") }
            }
            Heading("Linked banks","History"){m.go(Page.BALANCES)}
            if(data.banks.isEmpty()) {
                HelpRow("First reading",HelpKey("bank.empty"))
                Empty("bank","Your accounts and balances will appear here.")
            } else Group {
                var index=0
                data.banks.forEachIndexed { n,bank->
                    val units=data.options(bank.id)
                    if(units.isEmpty()) Cell("bank",bank.bank,"No reported currency",split=index++>0)
                    units.forEach { unit->
                        val mapping=data.mappings[bank.id to unit]
                        val current=data.balances.filter { it.external==bank.id && it.currency==unit && it.seenMs==data.fetchedAtMs }
                        val balance=current.firstOrNull { it.kind=="ITBD" } ?: current.firstOrNull()
                        val local=mapping?.account?.let{d.byAccount[it]?.name} ?: "Link account"
                        val card=mapping?.card?.let{id->d.cards.find{it.id==id}?.lastFour}
                        val sub=listOfNotNull("Account ${n+1}",local,card?.let{"•• $it"},balance?.kind?.balanceName()).joinToString(" · ")
                        Cell("bank",bank.bank,sub,balance?.value?.money(unit) ?: unit,split=index++>0){m.go(Page.ASSOCIATION,bank.id,unit)}
                    }
                }
            }
            if(data.banks.isNotEmpty()) {
                Heading("Bank movements")
                Field("Filter offline movements",query){query=it}
                Choose("Bank account",active,listOf("")+data.banks.map{it.id},{id->
                    val n=data.banks.indexOfFirst{it.id==id}
                    if(n<0) "All accounts" else data.banks[n].bank+" · "+(n+1)
                }) {active=it}
                ChoiceBar(listOf("All","Booked","Pending","Unlinked"),kind){kind=it}
                val filtered=data.current.filter{ item->
                    (active=="" || active==item.external) &&
                    ("${item.bank} ${item.title} ${item.currency} ${item.amount.exact()} ${item.day}".contains(query.trim(),true)) &&
                    when(kind){"Booked"->item.booked;"Pending"->item.status=="PDNG";"Unlinked"->item.key !in data.matches;else->true}
                }
                Collection(filtered,"No matching bank movements."){ item,split->
                    val status=when { item.key in data.matches->"Linked";item.booked->"Review";item.status=="PDNG"->"Pending";else->item.status.statusName() }
                    val label=listOfNotNull(item.bank,item.day?.display(),status).joinToString(" · ")
                    Cell("card",item.title.ifBlank{item.bank},label,item.amount.money(item.currency,true),item.amount.signum()>0,
                        neutral=true,split=split){m.go(Route(Page.STATEMENT,statement=item))}
                }
            }
        }
    }
}

@Composable private fun BalanceRows(rows:List<HistoricBalance>) {
    Collection(rows,"No balance history."){item,split->
        Cell("bank",item.bank+" · "+item.kind.balanceName(),item.seenMs.displayTime(),item.value.money(item.currency),split=split)
    }
}

// Shared per route, independent of title, locale and row count.
internal val help_BANKS = HelpKey("bank.home")
internal val help_ASSOCIATION = HelpKey("bank.account")
internal val help_STATEMENT = HelpKey("bank.review")
internal val help_BALANCES = HelpKey("bank.history")

internal val help_CHECKS=HelpKey("bank.difference")

private fun String.statusName()=when(this){
    "BOOK"->"Booked"
    "PDNG"->"Pending"
    "RJCT"->"Rejected"
    "CNCL"->"Cancelled"
    "HOLD"->"On hold"
    "SCHD"->"Scheduled"
    "OTHR"->"Other"
    else->this
}

private fun String.balanceName()=when(this){
    "ITBD"->"Booked"
    "ITAV"->"Available"
    "CLBD"->"Closing booked"
    "CLAV"->"Closing available"
    "OPBD"->"Opening booked"
    else->this
}

@Composable private fun AlertPreferences(m:WalletModel,d:Ledger) {
    val context=LocalContext.current
    val scope=remember(d.profile,d.revision){m.store.serviceScope()}
    var enabled by remember(scope){mutableStateOf(BalanceAlerts.threshold(context,scope))}
    var text by remember(scope){mutableStateOf(enabled?.editText() ?: "10")}
    var pending by remember { mutableStateOf<BigDecimal?>(null) }
    fun set(value:BigDecimal?) {
        if(scope!=m.store.serviceScope()) { m.invalid("The active profile has changed. Reopen this page.");return }
        BalanceAlerts.configure(context,scope,value)
        enabled=value
        m.notice=if(value==null) "Alerts off" else "Balance alerts saved"
    }
    val request=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        if(granted) pending?.let(::set) else m.invalid("Allow notifications in Android to receive balance alerts.")
        pending=null
    }
    Pane(true) {
        HelpRow("Notification permission",HelpKey("bank.difference.permission"))
        Text(if(enabled==null) "Off" else if(ReminderOptions.allowed(context)) "On for this profile" else "Notifications blocked",
            fontWeight=FontWeight.Bold)
        Hint("Two successive complete readings must show the same difference between a linked booked balance and your records. Alerts never request a reading or change your payments.")
    }
    Field("Minimum difference",text,numeric=true){text=it}
    Hint("This number applies separately in each account's currency. Zero includes any non-zero difference.")
    ActionButton(if(enabled==null) "Enable alerts" else "Save minimum","notifications",primary=true){
        m.validate("Enter a non-negative number."){
            val value=decimal(text).also { require(it.signum()>=0) }
            if(android.os.Build.VERSION.SDK_INT>=33 && !ReminderOptions.allowed(context)){
                pending=value;request.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            } else set(value)
        }
    }
    if(enabled!=null) ActionButton("Turn off alerts","close"){set(null)}
    Hint("Notifications omit account names and amounts. Open Home banking to review differences before reconciling.")
}

@Composable private fun StatementEvidence(m:WalletModel,d:Ledger,item:Statement) {
    val source=d.banking.sources[item.key].orEmpty()
    val receipts=d.receiptOptions(item)
    val existing=receipts.filter{it.bankReference==item.receiptKey}
    val plans=d.planOptions(item)
    val active=d.banking.plans[item.key]
    if(source.isEmpty() && receipts.isEmpty() && plans.isEmpty()) return
    HelpRow("Related records",HelpKey("bank.evidence"))
    if(source.isNotEmpty()) {
        if(source.mapNotNull{it.card}.distinct().size>1) Hint("Different cards appear in the saved versions. Check each original.")
        Group {
            source.forEachIndexed { index,row->
                val name=d.cards.find{it.id==row.card}?.label ?: "Statement document"
                Cell("file",name,row.dateMs.displayTime()+" · Row "+(row.position+1),split=index>0){
                    m.go(Page.DOCUMENT,row.document)
                }
            }
        }
    }
    existing.forEach { record->Cell("mail",record.title,"Linked receipt"){m.go(Page.RECEIPT,record.id)} }
    plans.find{it.id==active}?.let { plan->Cell("repeat",plan.title,"Linked plan"){m.go(Page.SUBSCRIPTION,plan.id)} }
    if(existing.size>1) return Hint("Several receipts refer to this movement. Existing links have been kept.")
    if(receipts.isEmpty() && plans.isEmpty()) return
    var receipt by remember(item,d.revision) { mutableStateOf(existing.singleOrNull()?.id.orEmpty()) }
    var plan by remember(item,d.revision) { mutableStateOf(active.orEmpty()) }
    Pane {
        Hint("Check the amount and purchase before linking. These references do not post a payment.")
        if(receipts.isNotEmpty()) Choose("Email receipt",receipt,listOf("")+receipts.map{it.id},{id->
            receipts.firstOrNull{it.id==id}?.let{it.title+" · "+it.day.display()} ?: "Unlinked"
        }){receipt=it}
        if(plans.isNotEmpty()) Choose("Subscription",plan,listOf("")+plans.map{it.id},{id->
            plans.firstOrNull{it.id==id}?.title ?: "Unlinked"
        }){plan=it}
        val changed=receipt.nonempty()!=existing.singleOrNull()?.id || plan.nonempty()!=active
        ActionButton("Save references","check",enabled=changed){
            m.save(d,"Statement references changed",stay=true){linkEvidence(d,item,receipt.nonempty(),plan.nonempty())}
        }
    }
}
