package com.gernalix.soldi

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

import android.app.Application
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gernalix.common.settings.HelpKey
import com.gernalix.common.settings.HelpButton
import com.gernalix.common.settings.ProductTheme
import com.gernalix.common.settings.SettingsActivity
import com.gernalix.common.settings.SettingsApplication
import com.gernalix.common.storage.ProfileStore

internal enum class Page(val help: HelpKey,val label: String,val icon: String="list") {
    OVERVIEW(help_OVERVIEW,"Overview","home"), ACCOUNTS(help_ACCOUNTS,"Accounts","card"), RECURRING(help_RECURRING,"Recurring","repeat"),
    SPENDING(help_SPENDING,"Spending","pie"), MORE(help_MORE,"More","dots"),
    PAYMENT(help_PAYMENT,"Transaction"), NEW_EXPENSE(help_NEW_EXPENSE,"Expense"), NEW_INCOME(help_NEW_INCOME,"Income"), EDIT(help_EDIT,"Edit transaction"),
    ACCOUNT(help_ACCOUNT,"Account"), NEW_ACCOUNT(help_NEW_ACCOUNT,"Add account"), EDIT_ACCOUNT(help_EDIT_ACCOUNT,"Edit account"), ADJUST(help_ADJUST,"Reconcile balance"),
    CARDS(help_CARDS,"Cards","card"), CARD(help_CARD,"Card"), TRANSFER(help_TRANSFER,"Transfer","repeat"), EXCHANGE(help_EXCHANGE,"Currency exchange","repeat"),
    RULE(help_RULE,"Recurring payment"), OCCURRENCE(help_OCCURRENCE,"Scheduled payment"), CALENDAR(help_CALENDAR,"Calendar","calendar"),
    REMINDERS(help_REMINDERS,"Reminders","notifications"), BUDGET(help_BUDGET,"Monthly budget"), REPORTS(help_REPORTS,"Statistics","stats"),
    CATALOGUE(help_CATALOGUE,"Categories and tags","tag"), PRODUCTS(help_PRODUCTS,"Products and stores","shop"), OWNED(help_OWNED,"Purchased items","shop"),
    RENAME(help_RENAME,"Edit list"), SEARCH(help_SEARCH,"Search","search"), BIN(help_BIN,"Recently deleted","trash"), HISTORY(help_HISTORY,"History","history"),
    BANKS(help_BANKS,"Home banking","bank"), ASSOCIATION(help_ASSOCIATION,"Account link"), STATEMENT(help_STATEMENT,"Review movement"),
    BALANCES(help_BALANCES,"Bank history"), DOCUMENT(help_DOCUMENT,"Original document"), PHOTOS(help_PHOTOS,"Receipt photos","camera"),
    CAMERA(help_CAMERA,"Scan and review","camera"), IMAGE(help_IMAGE,"Original image"), SETTINGS(help_SETTINGS,"Display options","gear"),
    SUBSCRIPTIONS(help_SUBSCRIPTIONS,"Subscriptions","repeat"), SUBSCRIPTION(help_SUBSCRIPTION,"Subscription"), MAIL(help_MAIL,"Email receipts","mail"),
    RECEIPT(help_RECEIPT,"Receipt"), EVIDENCE(help_EVIDENCE,"Documents","file"), PRICE(help_PRICE,"Price history"),
    GALLERY(help_GALLERY,"Photo gallery","camera"), CHECKS(help_CHECKS,"Balance alerts","notifications"),
    VALUES(help_VALUES,"Repeated values","search"), RELATED(help_RELATED,"Matching records","list")
}
internal val homeTabs=Page.entries.take(5)

internal data class Route(
    val page: Page, val id: String="", val extra: String="", val seed: Entry?=null, val due: Due?=null,
    val scan: ParsedReceipt?=null, val exchange: RevolutScreenshotParser.Candidate?=null,
    val source: Uri?=null, val statement: Statement?=null, val values: ValueNavigation?=null,
)

internal class WalletModel(application: Application) : AndroidViewModel(application) {
    val host = application as SettingsApplication
    val store: ProfileStore get() = host.backups.profiles
    var ledger by mutableStateOf<Ledger?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var notice by mutableStateOf<String?>(null)
    var undo by mutableStateOf<String?>(null)
    var nowMs by mutableLongStateOf(EpochMillis.now())
    var period by mutableStateOf(YearMonth.now())
    var unit by mutableStateOf("EUR")
    var tab by mutableStateOf(Page.OVERVIEW)
        private set
    private val stack = mutableStateListOf<Route>()
    val route: Route get() = stack.lastOrNull() ?: Route(tab)
    val root get() = stack.isEmpty()
    private var reload: Job? = null
    private val archives = StatementFieldCache(java.io.File(host.cacheDir,"verified"))
    private fun snapshot() = store.ledger(archives).also { it.facets }
    fun browseValues() = go(Route(Page.VALUES,values=ValueNavigation()))
    fun related(key: FacetKey) {
        if (route.values?.selected == key || ledger?.facets?.selected(key) == null) return
        go(Route(Page.RELATED,values=ValueNavigation(key)))
    }

    private fun clear() { error=null;notice=null;undo=null }
    fun home(page: Page) { if(!busy) { clear();stack.clear();tab=page } }
    fun back() {
        if(busy) return
        clear()
        if(stack.isNotEmpty()) stack.removeAt(stack.lastIndex) else tab=Page.OVERVIEW
    }
    fun go(page: Page, id: String="", extra: String="") = go(Route(page,id,extra))
    fun go(route: Route) { if(!busy) { clear();stack.add(route) } }
    fun openTransaction(id: String) = go(Page.PAYMENT,id)
    private fun show(value: Ledger) {
        if(ledger?.profile!=value.profile) {
            clear()
            stack.clear()
            tab=Page.OVERVIEW
            period=YearMonth.now()
            unit="EUR"
        }
        ledger=value
        if(unit !in value.currencies) unit=value.currencies.firstOrNull() ?: "EUR"
        nowMs=EpochMillis.now()
    }
    fun removeExpiredCaptures() {
        viewModelScope.launch(Dispatchers.IO) {
            val cutoff = EpochMillis.now() - DAY_MS
            java.io.File(host.cacheDir,"captures").listFiles()?.filter {
                it.isFile && it.name.startsWith("photo-") && it.lastModified() < cutoff
            }?.forEach { it.delete() }
        }
    }

    fun refresh() {
        if(busy) return
        reload?.cancel()
        reload=viewModelScope.launch {
            try {
                val data=withContext(Dispatchers.IO) { snapshot() }
                show(data)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_:Exception) {
                ledger=null
                error="Could not read the active profile. Your saved data is still in place."
            }
        }
    }
    fun invalid(reason: String="Check the required fields, amount, dates and account.") { error=reason;notice=null }
    fun validate(message: String="Check the required fields, amount, dates and account.", run:()->Unit) {
        try { run() } catch (_:Exception) { invalid(message) }
    }
    fun save(
        snapshot: Ledger, description: String, destination: Route?=null, stay: Boolean=false,
        undoId: String?=null, success: String="Saved", change: LedgerWriter.()->Unit,
    ) {
        if(busy) return
        clear();busy=true;reload?.cancel()
        viewModelScope.launch {
            try {
                val data = withContext(Dispatchers.IO) {
                    store.edit(snapshot,description,change)
                    this@WalletModel.snapshot()
                }
                show(data)
                if(!stay && stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
                if(destination!=null) {
                    while(stack.isNotEmpty() && (stack.last().page==destination.page || stack.last().page==Page.CAMERA))
                        stack.removeAt(stack.lastIndex)
                    if(destination.page in homeTabs) {
                        stack.clear()
                        tab=destination.page
                    } else stack.add(destination)
                }
                notice=success
                undo=undoId
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_:Exception) {
                invalid("Could not save. Check the linked records, amount and dates. Reopen this form if the profile changed.")
            } finally { busy=false }
        }
    }
    fun trash(data: Ledger, entry: Entry, deleted: Boolean) {
        save(data,if(deleted) "Transaction moved to bin" else "Transaction restored",
            if(deleted) Route(Page.OVERVIEW) else null,
            undoId=if(deleted) entry.id else null, success=if(deleted) "Moved to recently deleted" else "Restored") {
            deleted(entry.id,deleted)
        }
    }
}

class SoldiActivity : ComponentActivity() {
    internal val wallet by viewModels<WalletModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if(!BuildConfig.DEBUG || BuildConfig.BANK_SERVICE.isNotEmpty())
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        wallet.removeExpiredCaptures()
        setContent { ProductTheme { Wallet(wallet) } }
    }
    override fun onResume() { super.onResume(); wallet.refresh() }
}

@Composable internal fun settingsAction(suffix: String=""): ()->Unit {
    val context=LocalContext.current
    return {
        context.startActivity(Intent(context,SettingsActivity::class.java).apply {
            if(suffix.isNotEmpty()) action=context.packageName+"."+suffix
        })
    }
}

@Composable private fun Header(model: WalletModel) {
    val page=model.route.page
    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp).heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically) {
        if(model.root) {
            Spacer(Modifier.width(10.dp))
            Glyph("soldi",26,colors.primary)
            Spacer(Modifier.width(10.dp))
        } else Tool("back","Back"){model.back()}
        Text(if(model.root) "Soldi" else page.label,Modifier.weight(1f),fontSize=if(model.root) 25.sp else 21.sp,
            fontWeight=FontWeight.Bold,letterSpacing=(-.6).sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        HelpButton(page.help)
        if(model.root) Tool("search","Search"){model.go(Page.SEARCH)}
        if(model.root || page==Page.BANKS) Tool("gear","Settings",settingsAction())
    }
}

@Composable private fun Navigation(model: WalletModel) {
    Surface(Modifier.fillMaxWidth(),color=colors.surfaceContainerLow) {
        Column {
            HorizontalDivider(color=thin,thickness=.5.dp)
            Row(Modifier.fillMaxWidth().padding(top=6.dp,bottom=7.dp)) {
                homeTabs.forEach { tab ->
                    val active = tab==model.tab
                    val ink=if(active) colors.primary else colors.onSurfaceVariant
                    Column(Modifier.weight(1f).clip(smallPaper).clickable(role=Role.Tab){ model.home(tab) }
                        .semantics{ selected=active }.padding(vertical=3.dp),horizontalAlignment=Alignment.CenterHorizontally,
                        verticalArrangement=Arrangement.spacedBy(3.dp)) {
                        Box(Modifier.widthIn(max=62.dp).fillMaxWidth(.90f).height(32.dp).clip(CircleShape)
                            .background(if(active) colors.primaryContainer else Color.Transparent),
                            contentAlignment=Alignment.Center) { Glyph(tab.icon,22,ink) }
                        FitAmount(tab.label,12,ink,Modifier.fillMaxWidth().padding(horizontal=3.dp),minimum=9,align=TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable private fun Wallet(model: WalletModel) {
    val ledger=model.ledger
    val route=model.route
    val focus=LocalFocusManager.current
    BackHandler(enabled=!model.root || model.tab!=Page.OVERVIEW || model.busy) { model.back() }
    LaunchedEffect(route) { focus.clearFocus() }
    LaunchedEffect(ledger?.profile) {
        while(isActive) { delay(30000);model.nowMs=EpochMillis.now() }
    }
    LaunchedEffect(model.notice) {
        if(model.notice!=null) { delay(if(model.undo==null) 4200 else 9000);model.notice=null;model.undo=null }
    }
    Surface(Modifier.fillMaxSize(),color=colors.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment=Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max=680.dp).fillMaxSize()) {
                Header(model)
                if(model.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                model.error?.let { message ->
                    Surface(color=colors.errorContainer,shape=smallPaper,modifier=Modifier.padding(horizontal=14.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(message,Modifier.weight(1f).padding(12.dp).semantics{liveRegion=LiveRegionMode.Assertive},
                                style=MaterialTheme.typography.bodyMedium,color=colors.onErrorContainer)
                            HelpButton(HelpKey("wallet.error"))
                            if(ledger!=null) Tool("close","Dismiss error"){model.error=null}
                        }
                    }
                }
                model.notice?.let { message ->
                    Surface(color=colors.primaryContainer,shape=smallPaper,modifier=Modifier.padding(horizontal=14.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text(message,Modifier.weight(1f).padding(12.dp).semantics{liveRegion=LiveRegionMode.Polite},
                                color=colors.onPrimaryContainer,fontWeight=FontWeight.Medium)
                            val entry=model.undo?.let { ledger?.byId?.get(it) }
                            if(entry!=null && ledger!=null) TextButton(onClick={model.trash(ledger,entry,false)}) { Text("Undo") }
                            HelpButton(HelpKey("wallet.saved"))
                            Tool("close","Dismiss message"){model.notice=null}
                        }
                    }
                }
                if(ledger==null) {
                    if(model.error==null) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){ CircularProgressIndicator() }
                    else {
                        HelpRow("Reopen the profile",HelpKey("wallet.recover"))
                        ActionButton("Try again","repeat"){model.refresh()}
                        ActionButton("Backup and restore","archive",action=settingsAction("BACKUP_SETTINGS"))
                    }
                } else {
                    key(ledger.profile,route) {
                        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                            val gap=if(maxWidth<355.dp) 12.dp else 17.dp
                            if(route.page==Page.VALUES || route.page==Page.RELATED) {
                                Pages(model,ledger,route,gap)
                            } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=gap)
                                .padding(top=5.dp,bottom=24.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
                                Pages(model,ledger,route,gap)
                            }
                        }
                    }
                    if(model.root) Navigation(model)
                }
            }
        }
    }
}

@Composable private fun Pages(m: WalletModel,d: Ledger,r: Route,gap: Dp) {
    when(r.page) {
        Page.VALUES,Page.RELATED -> ValuePages(m,d,requireNotNull(r.values),gap)
        Page.OVERVIEW -> Overview(m,d)
        Page.ACCOUNTS -> Accounts(m,d)
        Page.RECURRING -> Recurring(m,d)
        Page.SPENDING -> Spending(m,d)
        Page.MORE -> More(m,d)
        Page.NEW_EXPENSE,Page.NEW_INCOME,Page.EDIT -> PaymentForm(m,d,r)
        Page.PAYMENT -> DetailPayment(m,d,r.id)
        Page.ACCOUNT,Page.NEW_ACCOUNT,Page.EDIT_ACCOUNT,Page.ADJUST -> AccountPages(m,d,r)
        Page.GALLERY -> Gallery(m,d)
        Page.CARDS,Page.CARD -> CardPages(m,d,r)
        Page.TRANSFER,Page.EXCHANGE -> TransferForm(m,d,r)
        Page.RULE,Page.OCCURRENCE -> RulePages(m,d,r)
        Page.REMINDERS -> Reminders(m,d)
        Page.CALENDAR -> CalendarPage(m,d)
        Page.BUDGET,Page.REPORTS -> SpendingPages(m,d,r)
        Page.CATALOGUE,Page.PRODUCTS,Page.RENAME,Page.OWNED,Page.PRICE -> Catalogue(m,d,r)
        Page.SEARCH,Page.BIN,Page.HISTORY,Page.SETTINGS -> FindPages(m,d,r)
        Page.BANKS,Page.ASSOCIATION,Page.STATEMENT,Page.BALANCES,Page.CHECKS -> BankingPages(m,d,r)
        Page.PHOTOS,Page.CAMERA,Page.IMAGE,Page.DOCUMENT,Page.EVIDENCE -> PhotoPages(m,d,r)
        Page.SUBSCRIPTIONS,Page.SUBSCRIPTION,Page.MAIL,Page.RECEIPT -> EvidencePages(m,d,r)
    }
}
