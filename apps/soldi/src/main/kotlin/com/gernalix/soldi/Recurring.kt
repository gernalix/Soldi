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

private fun Cadence.label()=name.lowercase().replaceFirstChar(Char::uppercase)

@Composable internal fun ScheduleList(m:WalletModel,d:Ledger,items:List<Due>) {
    Collection(items,"No payments scheduled.") { due,split->
        Cell("calendar",due.rule.title,due.date.display()+" · "+d.accountLabel(due.rule.account),
            due.amount.money(due.rule.currency,true),due.amount.signum()>0,split=split) {
            m.go(Route(Page.OCCURRENCE,due=due))
        }
    }
}

@Composable internal fun Recurring(m:WalletModel,d:Ledger) {
    Heading("Recurring payments")
    if(d.rules.isEmpty()) Empty("repeat","No recurring payments yet.") else Group {
        d.rules.forEachIndexed { index,rule->
            if(index>0) HorizontalDivider(Modifier.padding(start=62.dp),color=thin)
            Row(Modifier.fillMaxWidth().padding(end=12.dp),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    val day=when {
                        rule.lastWeekday -> "Last weekday"
                        rule.cadence==Cadence.MONTHLY -> "Day ${rule.day}"
                        else -> rule.start.display()
                    }
                    Cell("repeat",rule.title,rule.amount.money(rule.currency,true)+" · "+rule.cadence.label()+" · "+day) {
                        m.go(Page.RULE,rule.id)
                    }
                }
                Switch(rule.enabled,onCheckedChange={enabled->
                    m.save(d,"Recurring payment status changed",stay=true){rule(rule.copy(enabled=enabled))}
                },modifier=Modifier.semantics{contentDescription=rule.title+" active"})
            }
        }
    }
    ActionButton("Add recurring payment","plus",primary=true){m.go(Page.RULE)}
    MonthPicker(m,d,false)
    Heading("Scheduled","Calendar"){m.go(Page.CALENDAR)}
    val scheduled=d.due(m.period.atDay(1),m.period.atEndOfMonth())
    ScheduleList(m,d,scheduled)
    val today=LocalDate.now()
    val due=scheduled.filter{it.date<=today}
    var confirm by remember { mutableStateOf(false) }
    if(due.isNotEmpty()) ActionButton("Record due payments (${due.size})","check"){confirm=true}
    if(confirm) Confirm(HelpKey("recurring.record"),"Record due payments?","All due payments in this month will be posted once.","Confirm",{confirm=false}){
        confirm=false
        m.save(d,"Due payments posted",stay=true){due.forEach{post(it)}}
    }
    val skipped=d.exceptions.filter { (pair,value)->value.skip && YearMonth.from(pair.second)==m.period }
    if(skipped.isNotEmpty()) {
        Heading("Skipped")
        Group {
            skipped.keys.forEachIndexed { n,key->
                val rule=d.rules.find {it.id==key.first}
                if(rule!=null) Cell("history",rule.title,key.second.display()+" · Restore schedule",split=n>0) {
                    m.save(d,"Skipped payment restored",stay=true) {
                        db.updateSql("DELETE FROM finance_recurrence_overrides WHERE recurrence_id=? AND occurrence_day=? AND skipped=1",
                            key.first,key.second.toString())
                    }
                }
            }
        }
    }
    Group { Cell("notifications","Reminders and automatic posting","Manage on this device"){m.go(Page.REMINDERS)} }
}

@Composable internal fun RulePages(m:WalletModel,d:Ledger,r:Route) {
    val initial=remember { d }
    if(r.page==Page.OCCURRENCE) {
        val due=r.due ?: return
        val rule=due.rule
        var value by remember { mutableStateOf(due.amount.abs().editText()) }
        var received by remember { mutableStateOf(due.received?.editText().orEmpty()) }
        Pane(true) {
            Text(rule.title,fontWeight=FontWeight.Bold,fontSize=20.sp)
            PairLine("Date",due.date.display())
            PairLine("Account",d.accountLabel(rule.account))
            PairLine("Amount",due.amount.money(rule.currency,true))
            rule.target?.let{PairLine("Destination",d.accountLabel(it))}
        }
        if(due.date<=LocalDate.now()) ActionButton("Record payment","check",primary=true){
            m.save(initial,"Scheduled payment recorded",success="Payment recorded"){post(due)}
        }
        Heading("Change schedule")
        Field("Amount (${rule.currency})",value,numeric=true){value=it}
        if(rule.target!=null) Field("Received",received,numeric=true){received=it}
        fun change(following:Boolean) {
            m.validate {
                val total=if(rule.kind=="INCOME") value.positive() else -value.positive()
                val target=if(rule.target==null) null else received.positive()
                m.save(initial,"Schedule updated") { exception(rule,due.date,total,target,false,following) }
            }
        }
        ActionButton("Only this payment","edit"){change(false)}
        ActionButton("This and following","repeat"){change(true)}
        ActionButton("Skip payment","close",destructive=true){
            m.save(initial,"Payment skipped"){exception(rule,due.date,null,null,true)}
        }
        return
    }
    if(d.accounts.isEmpty()) {NeedAccount(m);return}
    val existing=d.rules.find{it.id==r.id}
    val old=remember(r) { existing ?: r.seed?.let{entry->
        val pair=d.transferByEntry[entry.id]
        val source=pair?.let{d.byId.getValue(it.source)} ?: entry
        source.scheduleAfter(LocalDate.now(),pair,pair?.let{d.byId.getValue(it.target)})
    } }
    if(r.seed!=null) {
        HelpRow("Schedule from payment",HelpKey("recurring.template"))
        Hint("Check the first date and amounts. Saving keeps the original payment unchanged.")
    }
    var title by remember {mutableStateOf(old?.title.orEmpty())}
    var kind by remember {mutableStateOf(old?.kind ?: "EXPENSE")}
    var account by remember {mutableStateOf(old?.account ?: d.defaultAccount(m))}
    var amount by remember {mutableStateOf(old?.amount?.abs()?.editText().orEmpty())}
    var target by remember {mutableStateOf(old?.target ?: d.accounts.firstOrNull{it.id!=account}?.id.orEmpty())}
    var received by remember {mutableStateOf(old?.received?.editText().orEmpty())}
    var rate by remember {mutableStateOf(old?.quote?.editText().orEmpty())}
    var fee by remember {mutableStateOf(old?.fee?.editText().orEmpty())}
    var start by remember {mutableStateOf(old?.start ?: LocalDate.now())}
    var end by remember {mutableStateOf(old?.end)}
    var cadence by remember {mutableStateOf(old?.cadence ?: Cadence.MONTHLY)}
    var day by remember {mutableStateOf((old?.day ?: start.dayOfMonth).toString())}
    var last by remember {mutableStateOf(old?.lastWeekday ?: false)}
    var reminders by remember {mutableStateOf(old?.reminderDays?.toString().orEmpty())}
    var category by remember {mutableStateOf(old?.category.orEmpty())}
    var notes by remember {mutableStateOf(old?.notes.orEmpty())}
    var tags by remember {mutableStateOf(old?.tags?.joinToString(", ").orEmpty())}
    var merchant by remember {mutableStateOf(old?.merchant.orEmpty())}
    var place by remember {mutableStateOf(old?.store.orEmpty())}
    var party by remember {mutableStateOf(old?.counterparty.orEmpty())}
    val unit=d.byAccount.getValue(account).currency
    val transfer=kind=="TRANSFER"
    val types=if(d.accounts.size>=2) listOf("EXPENSE","INCOME","TRANSFER") else listOf("EXPENSE","INCOME")
    Choose("Type",kind,types,{it.lowercase().replaceFirstChar(Char::uppercase)}){kind=it}
    Field("Title",title){title=it}
    Choose("Account",account,d.byAccount.keys.toList(),d::accountLabel){
        account=it
        if(target==account) target=d.accounts.firstOrNull{a->a.id!=account}?.id.orEmpty()
    }
    Field("Amount ($unit)",amount,numeric=true){amount=it}
    if(transfer) {
        Choose("Receiving account",target,d.byAccount.keys.filter{it!=account},d::accountLabel){target=it}
        Field("Received",received,numeric=true){received=it}
        Field("Quoted rate (optional)",rate,numeric=true){rate=it}
        Field("Included fee (optional)",fee,numeric=true){fee=it}
    }
    Choose("Repeat",cadence,Cadence.entries.toList(),{it.label()}){cadence=it}
    DateField("First day",start){start=it;if(existing==null) day=it.dayOfMonth.toString()}
    if(cadence==Cadence.MONTHLY) {
        SwitchRow("Last weekday of each month",last){last=it}
        if(!last) Field("Day of month (1–31)",day,numeric=true){day=it}
    }
    SwitchRow("Set an end date",end!=null){end=if(it) start.plusYears(1) else null}
    end?.let{DateField("Last day",it){dayValue->end=dayValue}}
    Field("Reminder days before (optional)",reminders,numeric=true){reminders=it}
    Field("Category",category){category=it}
    Suggestions(d.categories,category){category=it}
    Field("Tags, separated by commas",tags){tags=it}
    Field("Merchant",merchant){merchant=it}
    Field("Store",place){place=it}
    Field("Counterparty",party){party=it}
    Field("Notes",notes,lines=true){notes=it}
    ActionButton("Save recurring payment","check",primary=true) {
        m.validate("Check the amount, accounts, dates, day of month and reminder days.") {
            val value=if(kind=="INCOME") amount.positive() else -amount.positive()
            val n=if(last || cadence!=Cadence.MONTHLY) start.dayOfMonth else day.toInt()
            require(n in 1..31 && title.isNotBlank())
            val charge=if(transfer) fee.nonempty()?.let(::decimal) else null
            require(charge==null || charge.signum()>=0)
            val item=Rule(old?.id ?: newId(),title,account,value,unit,start,end,cadence,n,last && cadence==Cadence.MONTHLY,
                old?.enabled ?: true,reminders.nonempty()?.toInt()?.also { require(it in 0..365) },
                if(transfer) target else null,if(transfer) received.positive() else null,
                if(transfer) rate.optionalRate() else null,charge,if(charge!=null) old?.feeCurrency ?: unit else null,
                merchant,party,place,category,notes,tags.tagSet())
            m.save(initial,"Recurring payment saved"){rule(item)}
        }
    }
    if(existing!=null && old!=null) {
        ActionButton(if(old.enabled) "Pause schedule" else "Resume schedule",if(old.enabled) "pause" else "play"){
            m.save(initial,"Recurring payment status changed"){rule(old.copy(enabled=!old.enabled))}
        }
        Heading("Posted payments")
        Transactions(m,d,d.posted.filter{it.rule==old.id},"No posted payments.",true)
    }
}

@Composable internal fun CalendarPage(m:WalletModel,d:Ledger) {
    MonthPicker(m,d)
    val first=m.period.atDay(1)
    val today=LocalDate.now()
    var selected by remember(m.period) {mutableStateOf(if(YearMonth.from(today)==m.period) today else first)}
    val posted=d.month(m.period,m.unit,m.cutoff(d)).groupBy {it.day}
    val due=d.due(first,m.period.atEndOfMonth()).filter{it.rule.currency==m.unit || d.byAccount[it.rule.target]?.currency==m.unit}
    val start=java.time.temporal.WeekFields.of(LocalConfiguration.current.locales[0]).firstDayOfWeek
    val offset=Math.floorMod(first.dayOfWeek.value-start.value,7)
    Pane {
        Row {
            (0..6).forEach { index->
                Text(start.plus(index.toLong()).getDisplayName(java.time.format.TextStyle.NARROW,LocalConfiguration.current.locales[0]),
                    Modifier.weight(1f),textAlign=TextAlign.Center,color=colors.onSurfaceVariant)
            }
        }
        (1-offset..(m.period.lengthOfMonth()+6)).toList().chunked(7).filter { it.first()<=m.period.lengthOfMonth() }.forEach { week->
            Row {
                for(index in 0..6) {
                    val number=week.getOrNull(index) ?: 0
                    if(number !in 1..m.period.lengthOfMonth()) Spacer(Modifier.weight(1f)) else {
                        val day=m.period.atDay(number)
                        val active=day==selected
                        val marked=posted.containsKey(day) || due.any{it.date==day}
                        Column(Modifier.weight(1f).clip(smallPaper).background(if(active) colors.primary else Color.Transparent)
                            .clickable{selected=day}.semantics{contentDescription=day.display()}.padding(vertical=5.dp),
                            horizontalAlignment=Alignment.CenterHorizontally) {
                            Text(number.toString(),color=if(active) colors.onPrimary else colors.onSurface,fontSize=14.sp)
                            Box(Modifier.size(4.dp).clip(CircleShape).background(if(!marked) Color.Transparent
                                else if(active) colors.onPrimary else colors.primary))
                        }
                    }
                }
            }
        }
    }
    Heading(selected.display())
    Pane(true) {PairLine("Closing balance",d.total(m.unit,selected.plusDays(1).midnight()-1).money(m.unit))}
    Transactions(m,d,posted[selected].orEmpty(),"No transactions on this day.")
    Heading("Scheduled payments")
    ScheduleList(m,d,due.filter{it.date==selected})
}


@Composable internal fun Reminders(m:WalletModel,d:Ledger) {
    val context=LocalContext.current
    val scope=remember(d.profile,d.revision){m.store.serviceScope()}
    var enabled by remember(scope){mutableStateOf(ReminderOptions.read(context,"remind",scope) && ReminderOptions.allowed(context))}
    var post by remember(scope){mutableStateOf(ReminderOptions.read(context,"post",scope))}
    var confirm by remember { mutableStateOf(false) }
    fun toggle(value:Boolean) {
        enabled=value
        ReminderOptions.set(context,"remind",scope,value)
    }
    val request=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        toggle(granted)
        if(!granted) m.invalid("Allow notifications in Android to receive reminders.")
    }
    Pane {
        HelpRow("Device permissions",HelpKey("reminders.permission"))
        SwitchRow("Payment notifications",enabled,"Local reminders for this profile on this device.") {
            if(it && !ReminderOptions.allowed(context) && android.os.Build.VERSION.SDK_INT>=33)
                request.launch(android.Manifest.permission.POST_NOTIFICATIONS) else toggle(it)
        }
        SwitchRow("Record due payments",post,"Post scheduled entries automatically from today.") {
            if(it) confirm=true else {
                post=false
                ReminderOptions.set(context,"post",scope,false)
            }
        }
        Hint("Android runs checks in the background. Timing may vary. Open Recurring for older missed payments.")
    }
    if(confirm) Confirm(HelpKey("posting.automatic"),"Post automatically?","Due payments from today will change your balance. Earlier entries stay unchanged.",
        "Enable",{confirm=false}){
        confirm=false;post=true
        context.getSharedPreferences("payment_options",android.content.Context.MODE_PRIVATE)
            .edit().putLong("startMs.$scope",LocalDate.now().midnight()).apply()
        ReminderOptions.set(context,"post",scope,true)
    }
    Heading("Upcoming")
    Collection(d.reminders(LocalDate.now()).filter{it.atMs>m.nowMs-DAY_MS},"No reminders scheduled."){item,split->
        Cell("notifications",item.label,item.atMs.displayTime(),split=split){m.go(item.route)}
    }
    ActionButton("Add recurring payment","plus"){m.go(Page.RULE)}
}

// Shared per route, independent of title, locale and row count.
internal val help_RECURRING = HelpKey("recurring")
internal val help_RULE = HelpKey("recurring.edit")
internal val help_OCCURRENCE = HelpKey("recurring.occurrence")
internal val help_CALENDAR = HelpKey("calendar")
internal val help_REMINDERS = HelpKey("reminders")
