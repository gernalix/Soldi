package com.gernalix.soldi

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gernalix.common.settings.HelpKey
import kotlinx.coroutines.launch

internal val help_VALUES = HelpKey("search.values")
internal val help_RELATED = HelpKey("search.related")

/** One navigation entry per selection. Keep the viewport and disclosure state on Back, never the old matches. */
internal class ValueNavigation(val selected: FacetKey? = null) {
    val list = LazyListState()
    var query by mutableStateOf("")
    var closed by mutableStateOf(emptySet<String>())
    fun toggle(group: String) {
        closed = if (group in closed) closed - group else closed + group
    }
}

internal fun List<Facet>.paymentTitle(entry: Entry) = firstField(when {
    entry.title.isNotBlank() -> FacetKind.TITLE
    entry.merchant.isNotBlank() -> FacetKind.MERCHANT
    entry.store.isNotBlank() -> FacetKind.STORE
    else -> FacetKind.DIRECTION
})

@Composable internal fun ValueText(
    m: WalletModel, d: Ledger, value: Facet?, label: String,
    modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyMedium,
    normal: Color = LocalContentColor.current, lines: Int = Int.MAX_VALUE,
) {
    val active = value?.takeIf { d.facets.isLink(it) && m.route.values?.selected != it.key }
    val tag = active?.kind == FacetKind.TAG
    val target = if (active == null) Modifier else {
        val surface = if (tag) Modifier.clip(CircleShape).background(colors.primaryContainer) else Modifier
        surface.clickable(role=Role.Button, onClickLabel="Find records with the same " + active.caption.lowercase()) {
            m.related(active.key)
        }.then(if (tag) Modifier.padding(horizontal=11.dp,vertical=6.dp) else Modifier)
    }
    Text(label,modifier.then(target),style=style,maxLines=lines,overflow=TextOverflow.Ellipsis,
        color=when { tag -> colors.onPrimaryContainer; active!=null -> colors.primary; else -> normal },
        textDecoration=if (active!=null && !tag) TextDecoration.Underline else TextDecoration.None)
}

@Composable internal fun ValueTitle(m: WalletModel,d: Ledger,title: String,value: Facet?,large: Boolean=false) {
    ValueText(m,d,value,title,style=MaterialTheme.typography.titleMedium.copy(
        fontSize=if(large) 20.sp else 16.sp, lineHeight=if(large) 25.sp else 21.sp,
        letterSpacing=(-.17).sp,fontWeight=if(large) FontWeight.Bold else FontWeight.SemiBold),
        lines=if(large) Int.MAX_VALUE else 3)
}

/** Break between fields. Never make the amount, an arbitrary number or the entire row the field link. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ValueSummary(
    m: WalletModel, d: Ledger, parts: List<Pair<String,Facet?>>, suffix: String = "",
) {
    val style = MaterialTheme.typography.bodySmall.copy(fontSize=13.sp,lineHeight=18.sp)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
        for ((text,value) in parts) {
            if (text.isBlank()) continue
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                if (value != null && d.facets.isLink(value)) Glyph(value.kind.icon,14,colors.primary)
                ValueText(m,d,value,text,style=style,normal=colors.onSurfaceVariant,lines=2)
            }
        }
        if (suffix.isNotBlank()) Text(suffix,style=style,color=colors.onSurfaceVariant)
    }
}

@Composable internal fun ValueLine(
    m: WalletModel, d: Ledger, value: Facet?, caption: String = value?.caption.orEmpty(),
    label: String = value?.display.orEmpty(),
) {
    if (label.isBlank()) return
    Row(Modifier.fillMaxWidth().padding(vertical=2.dp),horizontalArrangement=Arrangement.spacedBy(10.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Text(caption,Modifier.weight(.85f),color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium)
        Box(Modifier.weight(1.15f),contentAlignment=Alignment.CenterEnd) {
            ValueText(m,d,value,label,style=MaterialTheme.typography.bodyMedium.copy(
                textAlign=TextAlign.End,fontWeight=FontWeight.Medium))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ValueTags(m: WalletModel,d: Ledger,values: List<Facet>) {
    val tags = values.filter { it.kind == FacetKind.TAG }
    if (tags.isEmpty()) return
    FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(7.dp),
        itemVerticalAlignment=Alignment.CenterVertically) {
        for (tag in tags) ValueText(m,d,tag,tag.display,style=MaterialTheme.typography.labelLarge)
    }
}

@Composable internal fun PaymentFields(m: WalletModel,d: Ledger,e: Entry,values: List<Facet>) {
    for (kind in listOf(FacetKind.ACCOUNT,FacetKind.DIRECTION,FacetKind.CATEGORY,
        FacetKind.MERCHANT,FacetKind.STORE,FacetKind.COUNTERPARTY)) {
        ValueLine(m,d,values.firstField(kind))
    }
    ValueTags(m,d,values)
    ValueLine(m,d,values.firstField(FacetKind.NOTES))
    d.cards.firstOrNull { it.id==e.card }?.let {
        ValueLine(m,d,values.firstField(FacetKind.CARD),label=it.label)
    }
}

@Composable internal fun PurchaseLine(m: WalletModel,d: Ledger,e: Entry,item: Purchase) {
    val fields=d.facets.line(item)
    Row(Modifier.fillMaxWidth().padding(vertical=3.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            ValueText(m,d,fields.firstField(FacetKind.PRODUCT),item.name,style=MaterialTheme.typography.titleSmall)
            Row(verticalAlignment=Alignment.CenterVertically) {
                ValueText(m,d,fields.firstField(FacetKind.QUANTITY),item.quantity.editText(),normal=colors.onSurfaceVariant)
                Hint(" × " + item.price.money(e.currency))
            }
        }
        Text((item.price*item.quantity).money(e.currency),fontWeight=FontWeight.Medium)
    }
}

@Composable internal fun OtherValues(m: WalletModel,d: Ledger,values: List<Facet>,bank: Boolean) {
    val kinds = if (bank) setOf(FacetKind.CARD,FacetKind.CURRENCY,FacetKind.DIRECTION,FacetKind.RAW)
        else setOf(FacetKind.SOURCE,FacetKind.CURRENCY,FacetKind.MACRO,FacetKind.RECURRENCE,
            FacetKind.BANK,FacetKind.STATUS,FacetKind.DESCRIPTION,FacetKind.RAW)
    val calendar = if (bank) emptySet() else setOf(FacetKind.WEEKDAY,FacetKind.WEEK,FacetKind.MONTH,
        FacetKind.YEAR,FacetKind.DAY_TYPE,FacetKind.HOUR,FacetKind.PERIOD,FacetKind.INTERVAL)
    val details = values.filter { value ->
        if (value.kind in calendar || value.kind == FacetKind.RAW) d.facets.isLink(value)
        else value.kind in kinds
    }
    if (details.isEmpty() && !d.facetSources.incomplete) return
    HelpRow("More details",if (bank) HelpKey("bank.values") else HelpKey("transaction.values"))
    Pane {
        for (value in details) ValueLine(m,d,value)
        if (d.facetSources.incomplete) Hint("Some saved statements could not be indexed. Other records are still available.")
    }
}

@Composable internal fun MovementCell(
    m: WalletModel,d: Ledger,record: MovementRecord,split: Boolean,action: String = "",
) {
    val item = record.row
    val fields = record.fields
    val date = item?.day?.display() ?: record.observedMs.displayTime()
    val state = fields.firstField(FacetKind.STATUS)
    val titleField = if (item?.title.isNullOrBlank()) null else fields.firstField(FacetKind.DESCRIPTION)
    Cell("card",record.title,amount=item?.amount?.money(item.currency,true),gain=(item?.amount?.signum() ?: 0)>0,
        neutral=true,split=split,fields={
            ValueTitle(m,d,record.title,titleField)
            ValueSummary(m,d,listOf(record.bank to fields.firstField(FacetKind.BANK),
                state?.display.orEmpty() to state),listOf(date,action).filter(String::isNotBlank).joinToString(" · "))
        }) {
        if (item!=null) m.go(Route(Page.STATEMENT,statement=item))
        else record.source?.let { m.go(Page.DOCUMENT,it.document) }
    }
}

@Composable private fun ValueBrowser(m: WalletModel,d: Ledger,navigation: ValueNavigation,gap: Dp) {
    val matches = remember(d.facets,navigation.query) { d.facets.browse(navigation.query) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().padding(horizontal=gap),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Field("Find a value or field",navigation.query,tag="value-query") {
            navigation.query=it
            scope.launch { navigation.list.scrollToItem(0) }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("value-list"),state=navigation.list,
            contentPadding=PaddingValues(bottom=18.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            item {
                Hint("Across all dates in this profile. Use # to see tags. A linked payment and bank movement count once.")
                if (d.facetSources.incomplete) Hint("Some saved statements could not be indexed.")
            }
            if (matches.isEmpty()) item {
                Empty("search",if (navigation.query.isBlank()) "Values appear here when two records share them."
                    else "No repeated values match this search.")
            }
            items(matches) { value ->
                Surface(shape=smallPaper,color=colors.surfaceContainerLow,
                    modifier=Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="Show matching records") {
                        m.related(value.key)
                    }) {
                    Row(Modifier.padding(14.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Stamp(value.kind.icon)
                        Column(Modifier.weight(1f)) {
                            Text(value.caption,style=MaterialTheme.typography.labelMedium,color=colors.onSurfaceVariant)
                            Text(value.display,color=colors.primary,fontWeight=FontWeight.SemiBold,maxLines=3,
                                overflow=TextOverflow.Ellipsis,textDecoration=TextDecoration.Underline)
                        }
                        Text(d.facets.count(value.key).toString(),fontWeight=FontWeight.SemiBold)
                        Glyph("arrow",16)
                    }
                }
            }
        }
    }
}

@Composable private fun ResultHeading(nav: ValueNavigation,title: String,count: Int,icon: String) {
    val closed=title in nav.closed
    Surface(color=colors.surface,modifier=Modifier.fillMaxWidth()) {
        Surface(color=colors.primaryContainer,shape=smallPaper,modifier=Modifier.padding(vertical=4.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min=52.dp).testTag("group-$icon")
                .clickable(role=Role.Button,onClickLabel=if(closed) "Expand" else "Collapse"){ nav.toggle(title) }
                .semantics { heading(); stateDescription=if(closed) "Collapsed" else "Expanded" }
                .padding(horizontal=13.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                Glyph(icon,19)
                Text(title,Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
                Text(count.toString(),fontWeight=FontWeight.Bold)
                Glyph(if(closed) "plus" else "minus",18)
            }
        }
    }
}

@Composable private fun ItemResult(m: WalletModel,d: Ledger,row: PurchasedLine) {
    val entry=row.payment
    val item=row.item
    val fields=d.facets.line(item)
    Cell("shop",item.name,amount=(item.quantity*item.price).money(entry.currency),fields={
        ValueTitle(m,d,item.name,fields.firstField(FacetKind.PRODUCT))
        ValueSummary(m,d,listOf(item.quantity.editText() to fields.firstField(FacetKind.QUANTITY),
            entry.label to d.facets.payment(entry).paymentTitle(entry),
            entry.day.display() to d.facets.payment(entry).firstField(FacetKind.DATE)))
    }) { m.openTransaction(entry.id) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun ValuePages(m: WalletModel,d: Ledger,navigation: ValueNavigation,gap: Dp) {
    val key=navigation.selected
    if (key==null) return ValueBrowser(m,d,navigation,gap)
    val active=d.facets.selected(key)
    if (active==null) {
        Column(Modifier.fillMaxWidth().padding(gap)) {
            Empty("search","This value is no longer repeated in this profile.")
            ActionButton("Browse other values","search"){ m.browseValues() }
        }
        return
    }
    val result=remember(d.facets,key){d.facets.matching(key)}
    val outline=Modifier.border(1.dp,thin,paper)
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=gap).testTag("matching-list"),state=navigation.list,
        contentPadding=PaddingValues(bottom=24.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
        item("value") {
            Pane {
                Text(active.caption,style=MaterialTheme.typography.labelLarge,color=colors.primary)
                Text(active.display,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
                Hint("All dates · This profile")
                if (d.facetSources.incomplete) Hint("Some saved statements could not be indexed.")
            }
        }
        if (result.payments.isNotEmpty()) {
            stickyHeader(key="payments") { ResultHeading(navigation,"Transactions",result.payments.size,"list") }
            if ("Transactions" !in navigation.closed) {
                itemsIndexed(result.payments,key={_,e -> "t-" + e.id}) { _,e ->
                    Group(outline) { TransactionCell(m,d,e,false,true) }
                }
            }
        }
        if (result.lines.isNotEmpty()) {
            stickyHeader(key="products") { ResultHeading(navigation,"Purchased items",result.lines.size,"shop") }
            if ("Purchased items" !in navigation.closed) {
                items(result.lines,key={ "p-" + it.item.id }) { row -> Group(outline) { ItemResult(m,d,row) } }
            }
        }
        if (result.bank.isNotEmpty()) {
            stickyHeader(key="movements") { ResultHeading(navigation,"Bank movements",result.bank.size,"bank") }
            if ("Bank movements" !in navigation.closed) {
                items(result.bank) { item -> Group(outline) { MovementCell(m,d,item,false) } }
            }
        }
    }
}
