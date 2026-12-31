package com.gernalix.soldi

import android.view.LayoutInflater
import android.widget.DatePicker
import android.widget.TimePicker
import androidx.compose.ui.viewinterop.AndroidView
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

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.TextStyle

internal val colors @Composable get() = MaterialTheme.colorScheme
internal val positive @Composable get() = if (isSystemInDarkTheme()) Color(0xFF93E7B5) else Color(0xFF19704A)
internal val paper = RoundedCornerShape(23.dp)
internal val smallPaper = RoundedCornerShape(15.dp)
internal val thin @Composable get() = colors.outline.copy(alpha=.20f)

@Composable internal fun Glyph(name: String, edge: Int=22, tint: Color=LocalContentColor.current) {
    val path = remember(name) { PathParser().parsePathString(glyphs[name] ?: glyphs.getValue("list")).toPath() }
    Canvas(Modifier.size(edge.dp)) {
        scale(size.width/24f, size.height/24f, Offset.Zero) {
            drawPath(path, tint, style=Stroke(if(name in listOf("more","dots")) 3.4f else 1.85f,
                cap=StrokeCap.Round, join=StrokeJoin.Round))
        }
    }
}

@Composable internal fun Tool(icon: String, label: String, action: () -> Unit) {
    IconButton(onClick=action, modifier=Modifier.semantics { contentDescription=label }) { Glyph(icon) }
}

@Composable internal fun Stamp(icon: String, neutral: Boolean=false, gain: Boolean=false) {
    val shade = when { gain -> positive; neutral -> colors.onSurfaceVariant; else -> colors.primary }
    Box(Modifier.size(39.dp).clip(RoundedCornerShape(14.dp)).background(
        if(neutral && !gain) colors.onSurfaceVariant.copy(alpha=.085f) else shade.copy(alpha=.115f)),
        contentAlignment=Alignment.Center) { Glyph(icon,20,shade) }
}

@Composable internal fun Group(
    modifier: Modifier=Modifier, color: Color=colors.surfaceContainerLow,
    body: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier.fillMaxWidth(),color=color,contentColor=colors.onSurface,shape=paper) {
        Column(content=body)
    }
}

@Composable internal fun Pane(tinted: Boolean=false, body: @Composable ColumnScope.() -> Unit) {
    Group(color=if(tinted) colors.primaryContainer else colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(17.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=body)
    }
}

@Composable internal fun Hint(message: String, warning: Boolean=false) {
    Text(message,style=MaterialTheme.typography.bodyMedium,color=if(warning) colors.error else colors.onSurfaceVariant)
}

@Composable internal fun Heading(title: String, link: String?=null, click: () -> Unit={}) {
    Row(Modifier.fillMaxWidth().padding(start=2.dp).heightIn(min=if(link!=null) 42.dp else 30.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Text(title,Modifier.weight(1f),fontSize=19.sp,letterSpacing=(-.4).sp,fontWeight=FontWeight.SemiBold)
        if(link!=null) TextButton(onClick=click,contentPadding=PaddingValues(horizontal=4.dp)) {
            Text(link, fontWeight=FontWeight.SemiBold)
        }
    }
}

@Composable internal fun FitAmount(
    text: String, size: Int=22, color: Color=LocalContentColor.current,
    modifier: Modifier=Modifier, minimum: Int=13, align: TextAlign=TextAlign.Start,
) {
    BasicText(text,modifier,style=TextStyle(color=color, fontWeight=FontWeight.SemiBold, textAlign=align,
        letterSpacing=(if(size>25) -1.05 else -.25).sp, fontFeatureSettings="tnum"),
        maxLines=1,overflow=TextOverflow.Ellipsis,autoSize=TextAutoSize.StepBased(minimum.sp,size.sp,.5.sp))
}

@Composable internal fun Cell(
    icon: String, title: String, subtitle: String="", amount: String?=null, gain: Boolean=false,
    neutral: Boolean=false, split: Boolean=false, leading: (@Composable ()->Unit)?=null,
    fields: (@Composable ()->Unit)?=null, onClick: (() -> Unit)?=null,
) {
    if(split) HorizontalDivider(Modifier.padding(start=67.dp,end=12.dp),thickness=.75.dp,color=thin)
    BoxWithConstraints(Modifier.fillMaxWidth().then(if(onClick==null) Modifier else
        Modifier.clickable(role=Role.Button,onClickLabel=if(fields==null) null else "Open $title",onClick=onClick))) {
        val stack = amount!=null && (maxWidth<342.dp || LocalDensity.current.fontScale>1.16f || amount.length>15)
        Row(Modifier.fillMaxWidth().heightIn(min=68.dp).padding(horizontal=14.dp,vertical=11.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            if(leading==null) Stamp(icon,neutral,gain) else leading()
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                if(fields!=null) fields() else {
                    Text(title,fontSize=16.sp,letterSpacing=(-.17).sp,fontWeight=FontWeight.SemiBold,
                        lineHeight=20.sp,maxLines=3,overflow=TextOverflow.Ellipsis)
                    if(subtitle.isNotBlank()) Text(subtitle,fontSize=13.sp,lineHeight=17.sp,color=colors.onSurfaceVariant,
                        maxLines=3,overflow=TextOverflow.Ellipsis)
                }
                if(stack) Text(amount.orEmpty(),fontWeight=FontWeight.SemiBold,color=if(gain) positive else colors.onSurface)
            }
            if(amount!=null && !stack) Text(amount,fontSize=16.sp,letterSpacing=(-.3).sp,
                fontWeight=FontWeight.SemiBold,color=if(gain) positive else colors.onSurface)
            else if(amount==null && onClick!=null) Glyph("arrow",17,colors.onSurfaceVariant)
        }
    }
}

@Composable internal fun PairLine(name: String,value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical=2.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(name,Modifier.weight(.85f),color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium)
        Text(value,Modifier.weight(1.15f),textAlign=TextAlign.End,fontWeight=FontWeight.Medium,style=MaterialTheme.typography.bodyMedium)
    }
}

@Composable internal fun Empty(icon: String, caption: String) {
    Column(Modifier.fillMaxWidth().padding(horizontal=22.dp,vertical=22.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(9.dp)) {
        Glyph(icon,32,colors.onSurfaceVariant)
        Text(caption,textAlign=TextAlign.Center,style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant)
    }
}

@Composable internal fun ActionButton(
    text: String, icon: String="", modifier: Modifier=Modifier, primary: Boolean=false, destructive: Boolean=false,
    enabled: Boolean=true, action: () -> Unit,
) {
    val fg = when { destructive -> colors.error; primary -> colors.onPrimary; else -> colors.primary }
    val bg = when { destructive -> colors.error.copy(alpha=.10f); primary -> colors.primary; else -> colors.primaryContainer }
    Button(onClick=action, enabled=enabled,
        modifier=modifier.fillMaxWidth().heightIn(min=49.dp),contentPadding=PaddingValues(horizontal=12.dp,vertical=10.dp),
        colors=ButtonDefaults.buttonColors(containerColor=bg,contentColor=fg)) {
        if(icon!="") { Glyph(icon,19); Spacer(Modifier.width(6.dp)) }
        Text(text,textAlign=TextAlign.Center,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
    }
}

@Composable internal fun Field(
    label: String, value: String, modifier: Modifier=Modifier, numeric: Boolean=false, lines: Boolean=false,
    secret: Boolean=false, tag: String=label, onChange: (String) -> Unit,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(value,onValueChange=onChange,modifier=modifier.fillMaxWidth().testTag(tag),
        label={ Text(label) }, shape=smallPaper, singleLine=!lines,minLines=if(lines) 3 else 1,
        keyboardOptions=KeyboardOptions(
            keyboardType=when { secret -> KeyboardType.NumberPassword; numeric -> KeyboardType.Decimal; else -> KeyboardType.Text },
            imeAction=if(lines) ImeAction.Default else ImeAction.Done),
        keyboardActions=KeyboardActions(onDone={ focus.clearFocus() }),
        visualTransformation=if(secret) PasswordVisualTransformation() else VisualTransformation.None)
}

@Composable internal fun SwitchRow(label: String, checked: Boolean, detail: String="", change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).clickable(role=Role.Switch){ change(!checked) },
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label,fontWeight=FontWeight.Medium)
            if(detail.isNotBlank()) Hint(detail)
        }
        Switch(checked,onCheckedChange=change)
    }
}

@Composable internal fun <T> Choose(
    label: String, current: T, options: List<T>, describe: (T)->String={ it.toString() }, change:(T)->Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        Surface(onClick={ open=true },shape=smallPaper,modifier=Modifier.fillMaxWidth().heightIn(min=58.dp),
            color=colors.surfaceContainerLow,border=BorderStroke(1.dp,colors.outline)) {
            Row(Modifier.padding(horizontal=15.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label,fontSize=12.sp,color=colors.onSurfaceVariant)
                    Text(describe(current),fontSize=16.sp)
                }
                Glyph("arrow",16)
            }
        }
        DropdownMenu(expanded=open,onDismissRequest={ open=false },modifier=Modifier.heightIn(max=360.dp)) {
            HelpRow(label,HelpKey("menu.choose"),Modifier.padding(start=16.dp,end=4.dp))
            HorizontalDivider()
            options.forEach { option ->
                DropdownMenuItem(text={ Text(describe(option)) },onClick={ change(option);open=false },
                    trailingIcon={ if(option==current) Glyph("check",18) })
            }
        }
    }
}

@Composable internal fun HelpRow(label:String, help:HelpKey, modifier:Modifier=Modifier) {
    Row(modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f),fontWeight=FontWeight.SemiBold)
        HelpButton(help)
    }
}

@Composable internal fun DateField(label: String, date: LocalDate, change:(LocalDate)->Unit) {
    var open by remember { mutableStateOf(false) }
    Group { Cell("calendar",label,date.display()) { open=true } }
    if(open) {
        var selected by remember { mutableStateOf(date) }
        AlertDialog(onDismissRequest={open=false},title={HelpRow(label,HelpKey("date.select"))},
            text={ AndroidView(modifier=Modifier.horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState()),
                factory={ context->
                    (LayoutInflater.from(context).inflate(R.layout.civil_day,null) as DatePicker).apply {
                        init(date.year,date.monthValue-1,date.dayOfMonth) { _,year,month,day ->
                            selected=LocalDate.of(year,month+1,day)
                        }
                    }
                }) },
            confirmButton={ TextButton(onClick={change(selected);open=false}){Text("Apply")} },
            dismissButton={ TextButton(onClick={open=false}){Text("Cancel")} })
    }
}

@Composable internal fun MomentField(label: String, time: Long, change:(Long)->Unit) {
    val value=time.local()
    var open by remember { mutableStateOf(false) }
    fun applyTime(local: LocalDateTime) = change(EpochMillis.from(local.atZone(ZoneId.systemDefault()).toInstant()))
    DateField(label,value.toLocalDate()){applyTime(LocalDateTime.of(it,value.toLocalTime()))}
    Group {
        Cell("clock","Time",value.toLocalTime().format(DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))) {
            open=true
        }
    }
    if(open) {
        var selected by remember { mutableStateOf(value) }
        AlertDialog(onDismissRequest={open=false},title={HelpRow("Time",HelpKey("time.select"))},
            text={AndroidView(modifier=Modifier.horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState()),
                factory={ context->
                    (LayoutInflater.from(context).inflate(R.layout.local_clock,null) as TimePicker).apply {
                        setIs24HourView(android.text.format.DateFormat.is24HourFormat(context))
                        hour=value.hour
                        minute=value.minute
                        setOnTimeChangedListener { _, h, m-> selected=value.withHour(h).withMinute(m).withSecond(0).withNano(0) }
                    }
                })},
            confirmButton={TextButton(onClick={applyTime(selected);open=false}){Text("Apply")}},
            dismissButton={TextButton(onClick={open=false}){Text("Cancel")}})
    }
}

@Composable internal fun ChoiceBar(choices: List<String>, current: String, onChange:(String)->Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        choices.distinct().forEach { label ->
            FilterChip(selected=current==label,onClick={ onChange(label) },label={ Text(label) },shape=CircleShape)
        }
    }
}

@Composable internal fun Confirm(help:HelpKey, title: String, detail: String, primary: String, cancel:()->Unit, action:()->Unit) {
    AlertDialog(onDismissRequest=cancel,title={HelpRow(title,help)},text={Text(detail,Modifier.verticalScroll(rememberScrollState()))},
        confirmButton={ TextButton(onClick=action) { Text(primary) } },
        dismissButton={ TextButton(onClick=cancel){Text("Cancel")} })
}

@Composable internal fun Track(fraction: Float) {
    val fill = if(fraction>1f) colors.error else colors.primary
    Box(Modifier.fillMaxWidth().height(9.dp).clip(CircleShape).background(fill.copy(alpha=.13f))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f,1f)).fillMaxHeight().clip(CircleShape).background(fill))
    }
}

@Composable internal fun <T> Collection(
    items: List<T>, caption: String, limit: Int=40, item: @Composable (T,Boolean)->Unit,
) {
    var shown by remember(items) { mutableIntStateOf(limit) }
    if(items.isEmpty()) Empty("list",caption) else {
        Group { items.take(shown).forEachIndexed { index, value -> item(value,index>0) } }
        if(shown < items.size) ActionButton("Show more (${items.size-shown})","plus") { shown+=limit }
    }
}
