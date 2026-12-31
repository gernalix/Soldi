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
import androidx.compose.ui.platform.LocalConfiguration
import kotlinx.coroutines.*

import androidx.compose.ui.geometry.CornerRadius

internal fun Ledger.option(name: String,default: Boolean=false) = preferences[name]?.toBooleanStrictOrNull() ?: default
internal fun Ledger.accountLabel(id: String) = byAccount[id]?.let { it.name + " · " + it.currency } ?: "Choose account"
internal fun List<Entry>.income() = filter { it.amount.signum()>0 }.fold(BigDecimal.ZERO){acc,e-> acc+e.amount}
internal fun List<Entry>.expenses() = filter { it.amount.signum()<0 }.fold(BigDecimal.ZERO){acc,e-> acc-e.amount}
internal fun WalletModel.asOf() = minOf(nowMs,period.plusMonths(1).atDay(1).midnight()-1)
internal fun WalletModel.cutoff(d: Ledger) = if(d.option("hide_future")) nowMs else Long.MAX_VALUE

internal fun Entry.icon(): String {
    val result = ("$label $category").lowercase()
    return when {
        amount.signum()>0 -> "down"
        listOf("coffee","cafe","dining","café","restaurant").any { it in result } -> "coffee"
        listOf("grocer","shop","market","food").any { it in result } -> "shop"
        listOf("metro","transport","train","bus").any { it in result } -> "train"
        listOf("rent","home","housing").any { it in result } -> "home"
        "subscription" in result -> "repeat"
        else -> "card"
    }
}

@Composable internal fun MonthPicker(m: WalletModel,d: Ledger,showUnit: Boolean=true) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Tool("backArrow","Previous month"){m.period=m.period.minusMonths(1)}
        Row(Modifier.weight(1f).clip(CircleShape).clickable(role=Role.Button){open=true}.heightIn(min=44.dp),
            horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
            val locale=LocalConfiguration.current.locales[0]
            val compact=LocalDensity.current.fontScale>1.12f
            val period=if(compact) m.period.format(DateTimeFormatter.ofPattern("MMM uuuu",locale)) else m.period.display()
            FitAmount(period,16,modifier=Modifier.weight(1f,fill=false),minimum=12,align=TextAlign.Center)
            if(showUnit && d.currencies.size>1) {
                Spacer(Modifier.width(7.dp))
                Surface(color=colors.primaryContainer,shape=CircleShape) {
                    FitAmount(m.unit,12,colors.onPrimaryContainer,
                        Modifier.width(if(compact) 56.dp else 46.dp).padding(horizontal=5.dp,vertical=4.dp),
                        minimum=10,align=TextAlign.Center)
                }
            }
        }
        Tool("arrow","Next month"){m.period=m.period.plusMonths(1)}
    }
    if(open) {
        var year by remember { mutableIntStateOf(m.period.year) }
        var month by remember { mutableIntStateOf(m.period.monthValue) }
        var unit by remember { mutableStateOf(m.unit) }
        AlertDialog(onDismissRequest={open=false},title={HelpRow("Period",HelpKey("period.select"))},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Tool("backArrow","Previous year"){year--}
                    Text(year.toString(),Modifier.weight(1f),textAlign=TextAlign.Center,fontSize=20.sp)
                    Tool("arrow","Next year"){year++}
                }
                (1..12).chunked(3).forEach { months ->
                    Row { months.forEach { index ->
                        TextButton(onClick={month=index},modifier=Modifier.weight(1f).clip(CircleShape)
                            .background(if(index==month) colors.primaryContainer else Color.Transparent),
                            contentPadding=PaddingValues(2.dp)) {
                            Text(Month.of(index).getDisplayName(java.time.format.TextStyle.SHORT,LocalConfiguration.current.locales[0]))
                        }
                    } }
                }
                if(showUnit && d.currencies.size>1) Choose("Currency",unit,d.currencies){unit=it}
                TextButton(onClick={year=YearMonth.now().year;month=YearMonth.now().monthValue}) { Text("This month") }
            }
        },confirmButton={TextButton(onClick={m.period=YearMonth.of(year,month);m.unit=unit;open=false}){Text("Apply")}},
            dismissButton={TextButton(onClick={open=false}){Text("Cancel")}})
    }
}

@Composable private fun FlowAmount(icon: String,title: String,value: BigDecimal,unit: String,modifier: Modifier) {
    Column(modifier,verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)) {
            Glyph(icon,15)
            Text(title,fontSize=13.sp,lineHeight=17.sp)
        }
        FitAmount(value.money(unit),18,modifier=Modifier.fillMaxWidth(),minimum=12)
    }
}

@Composable private fun Balance(m: WalletModel,d: Ledger,flows: List<Entry>) {
    val dark=isSystemInDarkTheme()
    val bg=if(dark) Color(0xFFB5E9D1) else Color(0xFF174F39)
    val fg=if(dark) Color(0xFF123925) else Color.White
    val total=d.total(m.unit,m.asOf())
    Surface(Modifier.fillMaxWidth().testTag("balance"),shape=RoundedCornerShape(26.dp),color=bg,contentColor=fg) {
        Box {
            Canvas(Modifier.matchParentSize().clipToBoundsForCard()) {
                val center=Offset(size.width-51.dp.toPx(),size.height-109.dp.toPx())
                val bounds=Size(190.dp.toPx(),160.dp.toPx())
                rotate(-25f,center) {
                    repeat(11) { i ->
                        val pivot=center+Offset(0f,(i*7).dp.toPx())
                        rotate(5f*i,pivot) {
                            drawRoundRect(fg.copy(alpha=.145f),topLeft=pivot-Offset(bounds.width/2,bounds.height/2),
                                size=bounds,cornerRadius=CornerRadius(bounds.width*.45f,bounds.height*.45f),
                                style=Stroke(1.15.dp.toPx()))
                        }
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal=21.dp,vertical=20.dp)) {
                Text("Available balance",fontSize=15.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                FitAmount(total.money(m.unit),38,modifier=Modifier.fillMaxWidth(),minimum=19)
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                    FlowAmount("down","Income",flows.income(),m.unit,Modifier.weight(1f))
                    FlowAmount("up","Expenses",flows.expenses(),m.unit,Modifier.weight(1f))
                }
            }
        }
    }
}

private fun Modifier.clipToBoundsForCard() = this.clip(RoundedCornerShape(26.dp))

@Composable internal fun TransactionCell(m: WalletModel,d: Ledger,e: Entry,split: Boolean,showDate: Boolean=false) {
    val transfer=d.transferByEntry[e.id]
    val account=d.byAccount[e.account]?.let { if(d.option("show_account_currency") && it.currency!=m.unit)
        it.name+" ("+it.currency+")" else it.name }
    val kind=if(transfer!=null) "Transfer" else e.category.ifBlank { e.merchant }
    val part=e.instalment?.let{"$it/${e.instalments}"}
    val fields=d.facets.payment(e)
    val kindKey=when {
        transfer!=null -> FacetKind.DIRECTION
        e.category.isNotBlank() -> FacetKind.CATEGORY
        else -> FacetKind.MERCHANT
    }
    val suffix=listOfNotNull(part,if(e.atMs>m.nowMs) "Scheduled" else null).joinToString(" · ")
    val details=buildList {
        add(kind to fields.firstField(kindKey))
        if (e.merchant.isNotBlank() && e.merchant != kind && e.merchant != e.label)
            add(e.merchant to fields.firstField(FacetKind.MERCHANT))
        add(account.orEmpty() to fields.firstField(FacetKind.ACCOUNT))
        fields.firstField(FacetKind.CARD)?.let { card ->
            add(card.label.substringAfterLast(" · ").replace(' ','\u00a0') to card)
        }
        if (showDate) add(e.day.display() to fields.firstField(FacetKind.DATE))
    }
    Cell(if(transfer!=null) "repeat" else e.icon(),e.label,amount=e.amount.money(e.currency,true),
        gain=e.amount.signum()>0,neutral=true,split=split,
        fields={
            ValueTitle(m,d,e.label,fields.paymentTitle(e))
            ValueSummary(m,d,details,suffix)
            ValueTags(m,d,fields)
        },leading=e.attachments.firstOrNull{
            it.line==null && it.mime.startsWith("image/")
        }?.let { photo -> @Composable { Box(Modifier.size(42.dp).clip(smallPaper)){ Preview(m,d,photo,tile=true) } } }
    ){m.openTransaction(e.id)}
}

@Composable internal fun Transactions(
    m: WalletModel,d: Ledger,items: List<Entry>,caption: String="No transactions in this period.",showDate: Boolean=false,
) {
    val group=d.option("group_by_day") || d.option("daily_balance")
    if(!group || items.isEmpty()) Collection(items,caption) { row,split->TransactionCell(m,d,row,split,showDate) }
    else {
        var limit by remember(items) { mutableIntStateOf(40) }
        items.take(limit).groupBy { it.day }.forEach { (day, rows) ->
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(day.display(),Modifier.weight(1f),fontWeight=FontWeight.SemiBold,color=colors.onSurfaceVariant)
                if(d.option("daily_balance")) Text(d.total(m.unit,day.plusDays(1).midnight()-1).money(m.unit),
                    fontWeight=FontWeight.SemiBold,color=colors.primary)
            }
            Group { rows.forEachIndexed { index,e -> TransactionCell(m,d,e,index!=0) } }
        }
        if(items.size>limit) ActionButton("Show more","plus"){limit+=40}
    }
}

@Composable internal fun Overview(m: WalletModel,d: Ledger) {
    MonthPicker(m,d)
    val month=d.month(m.period,m.unit,m.cutoff(d)).filter { !d.option("ignore_transfers") || it.id !in d.transferByEntry }
    Balance(m,d,d.flows(m.period,m.unit,m.cutoff(d)))
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        ActionButton("Expense","minus",Modifier.weight(1f),primary=true){m.go(Page.NEW_EXPENSE)}
        ActionButton("Income","plus",Modifier.weight(1f)){m.go(Page.NEW_INCOME)}
    }
    Column(verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Heading("Transactions","Home banking"){m.go(Page.BANKS)}
        if(d.accounts.isEmpty()) {
            Group {
                HelpRow("Get started",HelpKey("overview.first"),Modifier.padding(start=16.dp,end=4.dp))
                Empty("soldi","Add your first account or restore an encrypted backup.")
                Column(Modifier.padding(start=16.dp,end=16.dp,bottom=15.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    ActionButton("Add account","plus",primary=true){m.go(Page.NEW_ACCOUNT)}
                    TextButton(onClick=settingsAction("BACKUP_SETTINGS"),modifier=Modifier.align(Alignment.CenterHorizontally)) {
                        Text("Backup and restore")
                    }
                }
            }
        } else Transactions(m,d,month)
    }
}

@Composable internal fun More(m: WalletModel,d: Ledger) {
    val settings=settingsAction()
    val backup=settingsAction("BACKUP_SETTINGS")
    val rows = listOf(
        Page.BANKS to "Read-only balances and movements", Page.CALENDAR to "Daily balances and scheduled payments",
        Page.CARDS to "Payment methods by account", Page.PHOTOS to "Attach an image or review scanned items",
        Page.OWNED to "Products and original purchase records",Page.EXCHANGE to "Quoted rate, fees and amount received",
        Page.CATALOGUE to "Group and filter transactions",Page.SUBSCRIPTIONS to "Review imported renewal dates",
        Page.MAIL to "Match a receipt to one payment",Page.REMINDERS to "One-off and recurring payments")
    Heading("Tools")
    Group { rows.forEachIndexed { n,(page,label) -> Cell(page.icon,page.label,label,split=n>0){m.go(page)} } }
    Heading("Your records")
    Group { listOf(Page.PRODUCTS,Page.REPORTS,Page.SEARCH,Page.EVIDENCE,Page.HISTORY,Page.BIN).forEachIndexed { n,page ->
        Cell(page.icon,page.label,split=n>0){m.go(page)}
    } }
    Heading("Preferences")
    Group {
        Cell("filter","Display options","Grouping, balances and currency"){m.go(Page.SETTINGS)}
        Cell("archive","Backup and restore","Encrypted copies and recovery",split=true,onClick=backup)
        Cell("gear","Settings","${d.profileName} · Profiles, privacy and diagnostics",split=true,onClick=settings)
    }
}

// Shared per route, independent of title, locale and row count.
internal val help_OVERVIEW = HelpKey("overview")
internal val help_MORE = HelpKey("more")
