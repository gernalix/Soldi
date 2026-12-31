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

private fun BigDecimal.part(total: BigDecimal) =
    if(total.signum()==0) 0f else divide(total,6,RoundingMode.HALF_EVEN).toFloat()

@Composable internal fun Spending(m:WalletModel,d:Ledger) {
    MonthPicker(m,d)
    val entries=d.flows(m.period,m.unit,m.cutoff(d))
    val spent=entries.expenses()
    val limit=d.budgets.find { it.month==m.period && it.currency==m.unit }?.amount
    Heading(m.period.month.getDisplayName(java.time.format.TextStyle.FULL,LocalConfiguration.current.locales[0]),
        if(limit==null) "Set budget" else "Edit budget"){m.go(Page.BUDGET)}
    Pane(true) {
        FitAmount(spent.money(m.unit),34,modifier=Modifier.fillMaxWidth())
        if(limit==null) Hint("Expenses this month") else {
            Hint("of ${limit.money(m.unit)} this month")
            Track(spent.part(limit))
            PairLine(if(limit>=spent) "Remaining" else "Over budget",(limit-spent).abs().money(m.unit))
        }
    }
    var mode by remember { mutableStateOf("Category") }
    ChoiceBar(listOf("Category","Tag","Store","Account"),mode){mode=it}
    val split=entries.filter{it.amount.signum()<0}.flatMap { item->
        when(mode) {
            "Account" -> listOf(d.byAccount.getValue(item.account).name)
            "Tag" -> item.tags.ifEmpty{setOf("Untagged")}.toList()
            "Store" -> listOf(item.store.ifBlank{item.merchant.ifBlank{"No store"}})
            else -> listOf(item.category.ifBlank{"Uncategorised"})
        }.map { label->label to item }
    }.groupBy({it.first},{it.second}).mapValues { it.value.expenses() }.entries.sortedByDescending {it.value}
    Heading("By "+mode.lowercase(),"Statistics"){m.go(Page.REPORTS)}
    if(split.isEmpty()) Empty("pie","No expenses yet.") else Pane {
        if(mode=="Tag") Hint("An expense can carry more than one tag.")
        split.forEach { (label,total)->
            PairLine(label,total.money(m.unit))
            Track(total.part(spent))
        }
    }
}

@Composable internal fun SpendingPages(m:WalletModel,d:Ledger,r:Route) {
    if(r.page==Page.BUDGET) {
        val current=d.budgets.find{it.month==m.period && it.currency==m.unit}
        var amount by remember { mutableStateOf(current?.amount?.editText().orEmpty()) }
        var months by remember {mutableStateOf("1")}
        Heading(m.period.display())
        Field("Budget (${m.unit})",amount,numeric=true){amount=it}
        Field("Number of months",months,numeric=true){months=it}
        Hint("This sets the same limit for each selected month in ${m.unit}. Existing limits in that period will be replaced.")
        ActionButton("Save budget","check",primary=true){
            m.validate("Enter a positive budget and 1 to 120 months."){
                val total=amount.positive()
                val count=months.toInt().also{require(it in 1..120)}
                val start=m.period
                val unit=m.unit
                m.save(d,"Budget saved"){repeat(count){budget(start.plusMonths(it.toLong()),unit,total)}}
            }
        }
        if(current!=null) ActionButton("Remove this limit","trash",destructive=true){
            m.save(d,"Budget removed"){db.updateSql("DELETE FROM budgets WHERE month=? AND currency=?",current.month.toString(),current.currency)}
        }
        return
    }
    MonthPicker(m,d)
    val months=(5 downTo 0).map{m.period.minusMonths(it.toLong())}
    val entries=months.map{d.flows(it,m.unit,m.cutoff(d))}
    val largest=entries.maxOf{maxOf(it.income(),it.expenses())}
    val all=entries.flatten()
    val green=colors.primary
    val gold=if(isSystemInDarkTheme()) Color(0xFFFFC574) else Color(0xFF985417)
    Heading("Last six months")
    Pane {
        PairLine("Income",all.income().money(m.unit))
        PairLine("Expenses",all.expenses().money(m.unit))
        PairLine("Net flow",(all.income()-all.expenses()).money(m.unit))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("● Income",color=green)
            Text("● Expenses",color=gold)
        }
        Canvas(Modifier.fillMaxWidth().height(126.dp).semantics{contentDescription="Monthly figures follow the chart"}) {
            val width=size.width/entries.size
            entries.forEachIndexed { index,rows->
                listOf(rows.income() to green,rows.expenses() to gold).forEachIndexed { j,(value,ink)->
                    val h=size.height*value.part(largest)
                    drawRoundRect(ink,Offset(width*(index+.22f+j*.31f),size.height-h),
                        Size(width*.25f,h),androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
                }
            }
        }
        Row { months.forEach { month->
            Text(month.month.getDisplayName(java.time.format.TextStyle.SHORT,LocalConfiguration.current.locales[0]),
                Modifier.weight(1f),fontSize=12.sp,textAlign=TextAlign.Center,maxLines=1)
        } }
    }
    Heading("Monthly figures")
    Group {
        months.forEachIndexed { i,month->
            Cell("stats",month.display(),entries[i].income().money(m.unit,true)+"   "+(-entries[i].expenses()).money(m.unit),
                split=i>0){m.period=month;m.home(Page.SPENDING)}
        }
    }
}

@Composable internal fun FindPages(m:WalletModel,d:Ledger,r:Route) {
    when(r.page) {
        Page.BIN -> {
            Hint("Both sides of a transfer are restored together. Original documents stay attached.")
            Transactions(m,d,d.entries.filter{it.deletedMs!=null}.sortedByDescending{it.deletedMs},"Nothing to recover.",true)
        }
        Page.HISTORY -> {
            var query by remember{mutableStateOf("")}
            Field("Filter history",query){query=it.take(512)}
            var rows by remember { mutableStateOf(emptyList<com.gernalix.common.storage.HistoryEvent>()) }
            var end by remember{mutableStateOf(false)}
            var page by remember(query){mutableIntStateOf(0)}
            LaunchedEffect(query,page,d.revision) {
                try {
                    val previous=if(page==0) null else rows.lastOrNull()
                    val batch=withContext(Dispatchers.IO){m.store.history(d.profile,previous,50,query)}
                    rows=if(page==0) batch else rows+batch
                    end=batch.size<50
                } catch(c:CancellationException){throw c}
                catch(_:Exception){m.invalid("Could not read history.")}
            }
            Collection(rows,"No matching history.",maxOf(50,rows.size)){event,split->
                Cell("history",event.description,event.timestampMs.displayTime(),split=split)
            }
            if(!end) ActionButton("Earlier events","history"){page++}
        }
        Page.SETTINGS -> {
            Pane {
                listOf("daily_balance" to "Daily balance","hide_future" to "Hide future payments",
                    "ignore_transfers" to "Hide transfers on overview","show_account_currency" to "Show account currency",
                    "group_by_day" to "Group by day").forEach { (key,title)->
                    SwitchRow(title,d.option(key)){ value->
                        m.save(d,"Display option updated",stay=true){preference(key,value.toString())}
                    }
                }
            }
            Hint("Income and expense totals always exclude internal transfers. The payment list can show both sides.")
        }
        else -> Search(m,d,r)
    }
}

@Composable private fun Search(m:WalletModel,d:Ledger,r:Route) {
    var query by remember {mutableStateOf(r.id)}
    var account by remember {mutableStateOf("")}
    var kind by remember {mutableStateOf("All")}
    var period by remember {mutableStateOf(false)}
    var tag by remember {mutableStateOf("")}
    var category by remember {mutableStateOf("")}
    var extra by remember {mutableStateOf(false)}
    var minimum by remember {mutableStateOf("")}
    var maximum by remember {mutableStateOf("")}
    var name by remember {mutableStateOf("")}
    Heading("Search records","Photo gallery"){m.go(Page.GALLERY)}
    ActionButton("Repeated values","list"){ m.browseValues() }
    Field("Search transactions and items",query){query=it}
    ChoiceBar(listOf("All","Expense","Income","Transfer"),kind){kind=it}
    TextButton(onClick={extra=!extra}) { Glyph("filter",18);Spacer(Modifier.width(6.dp));Text(if(extra) "Hide filters" else "Filters and saved searches") }
    if(extra) {
        HelpRow("Search filters",HelpKey("search.filters"))
        Choose("Account",account,listOf("")+d.byAccount.keys,{if(it.isBlank()) "All accounts" else d.accountLabel(it)}){account=it}
        Choose("Category",category,listOf("")+d.categories,{it.ifBlank{"All categories"}}){category=it}
        Choose("Tag",tag,listOf("")+d.tags,{it.ifBlank{"All tags"}}){tag=it}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Field("Min amount",minimum,Modifier.weight(1f),numeric=true){minimum=it}
            Field("Max amount",maximum,Modifier.weight(1f),numeric=true){maximum=it}
        }
        SwitchRow("Limit to one month",period){period=it}
        if(period) MonthPicker(m,d,false)
        Heading("Saved searches")
        Field("Search name",name){name=it}
        ActionButton("Save filters","plus",enabled=name.isNotBlank()){
            val criteria=org.json.JSONObject().put("q",query).put("account",account).put("category",category)
                .put("tag",tag).put("kind",kind).put("min",minimum).put("max",maximum)
                .put("month",if(period) m.period.toString() else "").toString()
            val title=name.trim()
            m.save(d,"Search saved",stay=true){db.updateSql("INSERT OR REPLACE INTO saved_searches VALUES (?,?)",title,criteria)}
        }
        if(d.searches.isNotEmpty()) Group {
            d.searches.forEach { (title,json)->
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        Cell("search",title){
                            m.validate("This filter is no longer valid.") {
                                val data=org.json.JSONObject(json)
                                query=data.getString("q")
                                account=data.getString("account").takeIf{it in d.byAccount}.orEmpty()
                                tag=data.getString("tag").takeIf{it in d.tags}.orEmpty()
                                category=data.getString("category").takeIf{it in d.categories}.orEmpty()
                                kind=data.getString("kind")
                                minimum=data.getString("min")
                                maximum=data.getString("max")
                                period=data.getString("month").isNotBlank()
                                if(period) m.period=YearMonth.parse(data.getString("month"))
                                name=title;extra=false
                            }
                        }
                    }
                    Tool("trash","Delete saved search"){
                        m.save(d,"Saved search removed",stay=true){db.updateSql("DELETE FROM saved_searches WHERE name=?",title)}
                    }
                }
            }
        }
    }
    val min=runCatching{decimal(minimum)}.getOrNull()
    val max=runCatching{decimal(maximum)}.getOrNull()
    if((minimum.isNotBlank() && min==null)||(maximum.isNotBlank() && max==null)) Hint("Use a decimal amount.",true)
    val results=remember(d.revision,query,account,kind,period,m.period,tag,category,min,max) {
        d.search(query).filter { row->
            (account.isBlank() || account==row.account) && (category.isBlank() || category==row.category) &&
            (tag.isBlank() || tag in row.tags) && (!period || YearMonth.from(row.day)==m.period) &&
            (min==null || row.amount.abs()>=min) && (max==null || row.amount.abs()<=max) &&
            when(kind) {
                "Expense" -> row.amount.signum()<0 && row.id !in d.transferByEntry
                "Income" -> row.amount.signum()>0 && row.id !in d.transferByEntry
                "Transfer" -> row.id in d.transferByEntry
                else -> true
            }
        }
    }
    Heading("Results · ${results.size}")
    Transactions(m,d,results,"No matching transactions.",true)
}

// Shared per route, independent of title, locale and row count.
internal val help_SPENDING = HelpKey("spending")
internal val help_BUDGET = HelpKey("budget")
internal val help_REPORTS = HelpKey("statistics")
internal val help_SEARCH = HelpKey("search")
internal val help_BIN = HelpKey("deleted")
internal val help_HISTORY = HelpKey("history")
internal val help_SETTINGS = HelpKey("display")
