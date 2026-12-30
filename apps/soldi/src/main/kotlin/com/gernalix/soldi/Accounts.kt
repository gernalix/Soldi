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

internal fun Ledger.defaultAccount(m: WalletModel) =
    accounts.firstOrNull { it.currency==m.unit && it.included }?.id ?: accounts.firstOrNull()?.id.orEmpty()

@Composable internal fun NeedAccount(m: WalletModel, count: Int=1) {
    HelpRow("Accounts needed",HelpKey("account.required"))
    Empty("soldi",if(count==1) "Add an account to record payments." else "This operation needs two accounts.")
    ActionButton("Add account","plus",primary=true){m.go(Page.NEW_ACCOUNT)}
}

@Composable internal fun Accounts(m: WalletModel,d: Ledger) {
    Group {
        Cell("bank","Home banking",d.banking.fetchedAtMs?.let { "Offline copy · "+it.displayTime() } ?: "Optional · Off"){
            m.go(Page.BANKS)
        }
    }
    Heading("My accounts","Add account"){m.go(Page.NEW_ACCOUNT)}
    if(d.accounts.isEmpty()) NeedAccount(m) else {
        Group {
            d.accounts.forEachIndexed { index,a ->
                val detail=if(a.included) a.currency else "${a.currency} · Excluded from overview"
                Cell(listOf("card","soldi","archive")[index%3],a.name,detail,
                    d.balance(a,m.nowMs).money(a.currency),split=index>0){m.go(Page.ACCOUNT,a.id)}
            }
        }
        ActionButton("Transfer between accounts","repeat",primary=true){m.go(Page.TRANSFER)}
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            ActionButton("Cards","card",Modifier.weight(1f)){m.go(Page.CARDS)}
            ActionButton("Exchange","repeat",Modifier.weight(1f)){m.go(Page.EXCHANGE)}
        }
        Heading("Recent transfers")
        Transactions(m,d,d.posted.filter { d.transferByEntry[it.id]?.source==it.id },"No transfers yet.",true)
    }
}

@Composable internal fun AccountPages(m:WalletModel,d:Ledger,r:Route) {
    val a=d.byAccount[r.id]
    val initial=remember { d }
    if(r.page==Page.ACCOUNT && a!=null) {
        Pane(true) {
            Text(a.name,fontWeight=FontWeight.Bold,fontSize=20.sp)
            FitAmount(d.balance(a,m.nowMs).money(a.currency),32,modifier=Modifier.fillMaxWidth())
            PairLine("Opening balance",a.opening.money(a.currency))
            PairLine("Opened",if(a.openedAtMs==0L) "No start date" else a.openedAtMs.displayTime())
            PairLine("Overview",if(a.included) "Included" else "Excluded")
        }
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            ActionButton("Edit","edit",Modifier.weight(1f)){m.go(Page.EDIT_ACCOUNT,r.id)}
            ActionButton("Reconcile","check",Modifier.weight(1f)){m.go(Page.ADJUST,r.id)}
        }
        Group {
            Cell("card","Linked cards","${d.cards.count { it.account==a.id }} payment methods"){m.go(Page.CARDS,a.id)}
            Cell("repeat","Transfer from this account",split=true){m.go(Page.TRANSFER,extra=a.id)}
        }
        Heading("Transactions")
        Transactions(m,d,d.posted.filter { it.account==a.id },showDate=true)
    } else if(r.page==Page.ADJUST && a!=null) {
        val balance=d.balance(a,m.nowMs)
        var value by remember { mutableStateOf(balance.editText()) }
        Pane {
            PairLine("Recorded",balance.money(a.currency))
            Field("Actual balance (${a.currency})",value,numeric=true){value=it}
            val difference=runCatching { decimal(value)-balance }.getOrNull()
            if(difference!=null) PairLine("Adjustment",difference.money(a.currency,true))
            Hint("Confirming adds one adjustment. The opening balance stays the same.")
            ActionButton("Confirm adjustment","check",primary=true,enabled=difference!=null && difference.signum()!=0) {
                m.save(initial,"Balance reconciled"){reconcile(a.id,decimal(value))}
            }
        }
    } else {
        var name by remember { mutableStateOf(a?.name.orEmpty()) }
        var currency by remember { mutableStateOf(a?.currency ?: m.unit) }
        var opening by remember { mutableStateOf(a?.opening?.editText() ?: "0") }
        var included by remember { mutableStateOf(a?.included ?: true) }
        var since by remember { mutableLongStateOf(a?.openedAtMs ?: 0L) }
        Field("Account name",name){name=it}
        val locked=a!=null && (d.entries.any { it.account==a.id } || d.banking.mappings.values.any { it.account==a.id } ||
            d.rules.any { it.account==a.id || it.target==a.id })
        if(locked) Pane { PairLine("Currency",currency); Hint("Accounts with linked records keep their currency.") }
        else {
            Field("Currency code",currency){currency=it.uppercase(Locale.ROOT).take(3)}
            ChoiceBar(listOf("EUR","DKK","USD","GBP","SEK","NOK","CHF"),currency){currency=it}
        }
        Field("Opening balance",opening,numeric=true){opening=it}
        SwitchRow("Include in overview",included){included=it}
        SwitchRow("Set opening date",since!=0L){since=if(it) LocalDate.now().midnight() else 0L}
        if(since!=0L) MomentField("Opened",since){since=it}
        ActionButton("Save account","check",primary=true){
            m.validate("Enter a name, a three-letter currency and a valid opening balance.") {
                require(name.isNotBlank())
                java.util.Currency.getInstance(currency)
                val updated=Account(a?.id ?: newId(),name.trim(),currency,decimal(opening),since,included)
                m.save(initial,"Account saved",success="Account saved"){account(updated)}
            }
        }
    }
}

@Composable internal fun CardPages(m:WalletModel,d:Ledger,r:Route) {
    if(r.page==Page.CARDS) {
        Heading(d.byAccount[r.id]?.name ?: "Payment methods","Add card"){m.go(Page.CARD,extra=r.id)}
        Collection(d.cards.filter { r.id.isBlank() || it.account==r.id },"No cards linked yet.") { c,split->
            val info=listOfNotNull(c.network.nonempty(),c.account?.let{d.byAccount[it]?.name},c.expiry.nonempty(),c.status.nonempty())
            Cell("card",c.label,info.joinToString(" · "),split=split){m.go(Page.CARD,c.id)}
        }
        return
    }
    val initial=remember { d }
    val card=d.cards.find{it.id==r.id}
    var name by remember { mutableStateOf(card?.name.orEmpty()) }
    var network by remember { mutableStateOf(card?.network.orEmpty()) }
    var bank by remember { mutableStateOf(card?.bank.orEmpty()) }
    var account by remember { mutableStateOf(card?.account ?: r.extra) }
    var digits by remember { mutableStateOf(card?.lastFour.orEmpty()) }
    var number by remember { mutableStateOf(card?.number.orEmpty()) }
    var expiry by remember { mutableStateOf(card?.expiry.orEmpty()) }
    var status by remember { mutableStateOf(card?.status ?: "Active") }
    var confirm by remember { mutableStateOf(false) }
    Field("Card name",name){name=it}
    Choose("Account",account,listOf("")+d.byAccount.keys,{ if(it=="") "Unassigned" else d.accountLabel(it) }) { account=it }
    Field("Network",network){network=it}
    Field("Bank",bank){bank=it}
    Field("Last four digits",digits,numeric=true){digits=it.filter(Char::isDigit).take(4)}
    Field("Expiry (MM/YY)",expiry){expiry=it}
    Choose("Status",status,(listOf("Active","Frozen","Cancelled","Expired")+status).distinct()){status=it}
    Hint("Last four digits are enough. Optional full numbers are private to the profile and its encrypted backups. Never enter a security code.")
    Field("Full number (optional)",number,secret=true){number=it}
    ActionButton("Save card","check",primary=true){
        val value=CardInfo(card?.id ?: newId(),name,network,bank,account.nonempty(),digits,expiry,status,number.nonempty())
        m.save(initial,"Card saved"){card(value)}
    }
    if(card!=null) {
        ActionButton("Remove card","trash",destructive=true){confirm=true}
        Heading("Card payments")
        Transactions(m,d,d.posted.filter { it.card==card.id },"No payments on this card.",true)
        if(confirm) Confirm(HelpKey("card.remove"),"Remove card?","Payments will remain on the account.","Remove",{confirm=false}) {
            confirm=false
            m.save(initial,"Card removed"){deleteCard(card.id)}
        }
    }
}

@Composable internal fun TransferForm(m:WalletModel,d:Ledger,r:Route) {
    if(d.accounts.size<2) { NeedAccount(m,2);return }
    val initial=remember { d }
    val link=d.transferByEntry[r.id]
    val repeat=r.extra=="repeat"
    val a=link?.source?.let(d.byId::get)
    val b=link?.target?.let(d.byId::get)
    val scan=r.exchange
    var source by remember { mutableStateOf(a?.account ?: scan?.sourceAccountId ?: r.extra.takeIf{it in d.byAccount} ?: d.defaultAccount(m)) }
    var target by remember { mutableStateOf(b?.account ?: scan?.targetAccountId ?: d.accounts.firstOrNull {
        it.id!=source && (r.page!=Page.EXCHANGE || it.currency!=d.byAccount[source]?.currency)
    }?.id ?: d.accounts.first { it.id!=source }.id) }
    var title by remember { mutableStateOf(a?.label ?: if(r.page==Page.EXCHANGE) "Currency exchange" else "Transfer") }
    var sent by remember { mutableStateOf(a?.amount?.abs()?.editText() ?: scan?.sourceAmount.orEmpty()) }
    var received by remember { mutableStateOf(b?.amount?.editText() ?: scan?.targetAmount.orEmpty()) }
    var rate by remember { mutableStateOf(link?.quote?.editText() ?: scan?.quotedRate.orEmpty()) }
    var fee by remember { mutableStateOf(link?.fee?.editText() ?: scan?.feeAmount.orEmpty()) }
    var feeUnit by remember { mutableStateOf(link?.feeCurrency ?: scan?.feeCurrency ?: d.byAccount.getValue(source).currency) }
    var notes by remember { mutableStateOf(a?.notes.orEmpty()) }
    var at by remember { mutableLongStateOf(if(repeat) EpochMillis.now() else a?.atMs ?: EpochMillis.now()) }
    val from=d.byAccount.getValue(source)
    val to=d.byAccount.getValue(target)
    if(scan!=null) Pane(true){HelpRow("Check transfer",HelpKey("exchange.review"));Hint("Scan preview · Check both accounts, amounts, rate and fee before confirming.")}
    if(link==null && scan==null) Group { Cell("camera","Scan exchange screenshot","Review the result before saving"){m.go(Page.CAMERA,extra="fx")} }
    Field("Title",title){title=it}
    Choose("From",source,d.byAccount.keys.toList(),d::accountLabel){
        source=it
        if(target==it) target=d.accounts.first{other->other.id!=it}.id
        feeUnit=d.byAccount.getValue(it).currency
    }
    Field("Total debited (${from.currency})",sent,numeric=true){sent=it}
    Choose("To",target,d.byAccount.keys.filter{it!=source},d::accountLabel){target=it;feeUnit=from.currency}
    Field("Received (${to.currency})",received,numeric=true){received=it}
    if(from.currency!=to.currency) Field("Quoted rate (optional)",rate,numeric=true){rate=it}
    val effective=runCatching { received.positive().divide(sent.positive(),10,RoundingMode.HALF_EVEN).editText() }.getOrNull()
    if(effective!=null) Pane { PairLine("Effective rate","1 ${from.currency} = $effective ${to.currency}") }
    Field("Included fee (optional)",fee,numeric=true){fee=it}
    if(fee.isNotBlank()) Choose("Fee currency",feeUnit,listOf(from.currency,to.currency).distinct()){feeUnit=it}
    Hint("The fee is already in the total debit. Both sides are saved together.")
    MomentField("Transfer date",at){at=it}
    Field("Notes",notes,lines=true){notes=it}
    ActionButton(if(scan==null) "Save transfer" else "Confirm transfer","check",primary=true){
        m.validate("Choose two accounts and enter positive amounts. Check the fee and quoted rate."){
            require(title.isNotBlank() && source!=target)
            fun leg(previous:Entry?,account: Account,value: BigDecimal): Entry {
                val seed=if(repeat) previous?.repeated(at) else previous
                return (seed ?: Entry(account=account.id,title=title,amount=value,currency=account.currency,atMs=at)).copy(
                    title=title,account=account.id,currency=account.currency,amount=value,atMs=at,notes=notes,
                    card=seed?.card?.takeIf{seed.account==account.id})
            }
            val debit=leg(a,from,-sent.positive())
            val credit=leg(b,to,received.positive())
            val charge=fee.nonempty()?.let(::decimal)
            require(charge==null || charge.signum()>=0)
            val relation=Transfer(if(repeat) newId() else link?.id ?: newId(),debit.id,credit.id,
                if(from.currency==to.currency) null else rate.optionalRate(),charge,if(charge!=null) feeUnit else null)
            m.save(initial,"Transfer saved",Route(Page.PAYMENT,debit.id),success="Transfer saved"){
                transfer(debit,credit,relation)
            }
        }
    }
}

// Shared per route, independent of title, locale and row count.
internal val help_ACCOUNTS = HelpKey("accounts")
internal val help_ACCOUNT = HelpKey("account.detail")
internal val help_NEW_ACCOUNT = HelpKey("account.add")
internal val help_EDIT_ACCOUNT = HelpKey("account.edit")
internal val help_ADJUST = HelpKey("account.reconcile")
internal val help_CARDS = HelpKey("cards")
internal val help_CARD = HelpKey("card.edit")
internal val help_TRANSFER = HelpKey("transfer")
internal val help_EXCHANGE = HelpKey("exchange")
