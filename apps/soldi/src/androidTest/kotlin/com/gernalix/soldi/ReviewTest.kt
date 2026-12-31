package com.gernalix.soldi

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.gernalix.common.backup.BackupProtectionMode
import com.gernalix.common.backup.RestoreAction
import com.gernalix.common.settings.HelpGuide
import com.gernalix.common.settings.HelpKey
import com.gernalix.common.settings.SettingsActivity
import com.gernalix.common.settings.SettingsApplication
import com.gernalix.common.storage.EpochMillis
import com.gernalix.common.storage.ProfileDocuments
import java.io.File
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
private val app get()=instrumentation.targetContext.applicationContext as SettingsApplication
private val args get()=InstrumentationRegistry.getArguments()
private val device get()=UiDevice.getInstance(instrumentation)

private fun guard() {
    check(app.packageName=="com.gernalix.soldi.qa" && BuildConfig.BANK_SERVICE.isEmpty())
    check(args.getString("synthetic")=="true" && Build.VERSION.SDK_INT==35)
    check(Build.HARDWARE in setOf("ranchu","goldfish") || Build.MODEL.contains("sdk",true))
}

private fun capture(name:String) {
    instrumentation.waitForIdleSync()
    SystemClock.sleep(210)
    check(device.currentPackageName==app.packageName)
    val dir=File(app.cacheDir,"review").apply{mkdirs()}
    val target=File(dir,"$name.png")
    assertTrue(device.takeScreenshot(target) && target.length()>4096L)
}

@RunWith(AndroidJUnit4::class)
class ReviewTest {
    @get:Rule val ui=createAndroidComposeRule<SoldiActivity>()
    private val engine get()=app.backups
    private val profiles get()=engine.profiles
    private val folder="primary:Documents/SoldiProof"
    private val authority="com.android.externalstorage.documents"

    @Before fun init() {
        guard()
        ui.waitUntil(20000){ui.onAllNodesWithText("Overview").fetchSemanticsNodes().isNotEmpty()}
    }

    private fun shot(name:String) {
        ui.waitForIdle()
        capture(name)
    }

    private fun select(label:String)=ui.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().performClick()
    private fun selectValue(label:String)=ui.onNode(
        hasAnyAncestor(hasTestTag("value-list")) and hasText(label) and hasClickAction()
    ).assertIsDisplayed().performClick()
    private fun scroll(label:String)=ui.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed()
    // The row centre may be a linked value. Its leading icon always opens the original record.
    private fun openRecord(label:String) {
        scroll(label).performTouchInput { click(Offset(33.dp.toPx(),center.y)) }
        ui.waitForIdle()
    }
    private fun waitFor(label:String) {
        ui.waitUntil(15000){ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()}
    }
    private fun refresh(expected: Ledger) {
        val model=ui.activity.wallet
        ui.runOnIdle { model.refresh() }
        ui.waitUntil(15000){model.ledger?.revision==expected.revision && model.ledger?.profile==expected.profile}
        ui.waitForIdle()
    }

    private fun chooseFolder():Uri {
        val latch=CountDownLatch(1)
        var tree:Uri?=null
        ui.activityRule.scenario.onActivity { activity->
            val result=activity.activityResultRegistry.register("synthetic-import",ActivityResultContracts.OpenDocumentTree()){uri->
                tree=uri
                latch.countDown()
            }
            result.launch(DocumentsContract.buildDocumentUri(authority,folder))
        }
        for(text in listOf("Use this folder","Allow")) {
            val node=device.wait(Until.findObject(By.text(Pattern.compile(text,Pattern.CASE_INSENSITIVE))),15000)
            requireNotNull(node){"Missing system action $text"}.click()
        }
        check(latch.await(20,TimeUnit.SECONDS))
        val selected=requireNotNull(tree)
        assertEquals(folder,DocumentsContract.getTreeDocumentId(selected))
        app.contentResolver.takePersistableUriPermission(selected,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        return selected
    }

    private fun children(tree:Uri):Map<String,Uri> {
        val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,folder)
        val columns=arrayOf(Document.COLUMN_DISPLAY_NAME,Document.COLUMN_DOCUMENT_ID)
        return requireNotNull(app.contentResolver.query(children,columns,null,null,null)).use { cursor->
            buildMap {
                while(cursor.moveToNext()) put(cursor.getString(0),DocumentsContract.buildDocumentUriUsingTree(tree,cursor.getString(1)))
            }
        }
    }

    private fun equal(expected:String,actual:BigDecimal) {
        assertEquals("Expected $expected but read $actual",0,actual.compareTo(BigDecimal(expected)))
    }
    private fun originals(d:Ledger) {
        val payment=d.entries.single{it.title=="Groceries"}
        assertEquals(2,payment.lines.size)
        equal("-42.80",payment.amount)
        assertNotEquals(0,payment.linesTotal.compareTo(payment.amount.abs()))
        assertEquals(2,payment.attachments.size)
        val expected=File(app.filesDir,"originals").readLines()
        for(photo in payment.attachments) {
            val digest=ui.activity.wallet.original(d,photo.document){file->
                assertEquals(photo.bytes,file.length())
                MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString(""){"%02x".format(it)}
            }
            assertEquals(expected[if(photo.line==null) 0 else 1],digest)
        }
    }

    private fun restored(d:Ledger) {
        assertEquals("Everyday",d.profileName)
        assertEquals(2,profiles.profiles().all.size)
        assertEquals(10,d.entries.size)
        assertEquals(3,d.accounts.size)
        equal("3995.86",d.total("EUR",EpochMillis.now()))
        equal("803.57",d.total("DKK",EpochMillis.now()))
        equal("3295.86",d.balance(d.accounts.single{it.name=="Everyday"},EpochMillis.now()))
        assertEquals(1,d.transfers.size)
        assertEquals(2,d.transferByEntry.size)
        assertEquals("4826",d.cards.single().lastFour)
        assertEquals(3,d.rules.size)
        assertEquals(3,d.exceptions.size)
        assertEquals(2,d.banking.banks.size)
        assertEquals(4,d.banking.current.size)
        assertEquals(1,d.banking.matches.size)
        assertEquals(2,d.banking.archives.size)
        assertEquals(1,d.owned.size)
        assertEquals(1,d.subscriptions.size)
        assertEquals(1,d.receipts.size)
        originals(d)
    }

    @Test fun migratedLedgerAndVerifiedAutomaticRestore() {
        val empty=profiles.ledger()
        assertTrue(empty.accounts.isEmpty() && empty.entries.isEmpty())
        assertNull(engine.status().folder)
        ui.onNodeWithTag("balance").assertIsDisplayed()
        shot("00-empty")
        val picker=chooseFolder()
        val key=File(app.filesDir,"hybrid.key").readLines().single{it.isNotBlank() && !it.startsWith("#")}.trim()
        val input=children(picker).getValue("migration.bundle.age")
        engine.restore(input,RestoreAction.ALL_PROFILES,empty.profile,key)
        val original=profiles.ledger()
        restored(original)
        val projection=File(app.filesDir,"projection.json")
        val startingRows=profiles.verifyProjection(original.profile,projection)
        val second=profiles.profiles().all.single{it.name=="Studio"}
        profiles.switchTo(second.id)
        val inactive=profiles.ledger()
        val secondRows=profiles.verifyProjection(inactive.profile,projection)
        assertEquals(startingRows.keys,secondRows.keys)
        assertEquals("Workshop",inactive.entries.single().title)
        equal("9.90",inactive.entries.single().amount)
        profiles.switchTo(original.profile)
        val active=profiles.ledger()
        refresh(active)
        ui.onNodeWithTag("balance").assertIsDisplayed()
        waitFor("Groceries")
        shot("01-overview")
        select("Accounts")
        ui.onNodeWithText("My accounts").assertIsDisplayed()
        shot("02-accounts")
        select("Recurring")
        ui.onNodeWithText("Recurring payments").assertIsDisplayed()
        shot("03-recurring")
        select("Spending")
        ui.onNodeWithText("Set budget").assertIsDisplayed()
        shot("04-spending")
        select("More")
        ui.onNodeWithText("Tools").assertIsDisplayed()
        shot("05-more")
        select("Overview")
        scroll("Home banking").performClick()
        waitFor("Access and refresh")
        shot("06-banking")
        openRecord("Metro pass")
        assertEquals(Page.STATEMENT,ui.activity.wallet.route.page)
        waitFor("Review possible duplicates")
        shot("07-review")
        scroll("Linked plan").assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").performClick()
        openRecord("Green Basket")
        ui.onNodeWithText("Related records").performScrollTo().assertIsDisplayed()
        scroll("Linked receipt").assertIsDisplayed()
        shot("27-statement")
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        openRecord("Groceries")
        assertEquals(Page.PAYMENT,ui.activity.wallet.route.page)
        waitFor("Confirmed total")
        shot("08-payment")
        ui.onNodeWithText("Receipt photos").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Attach image").performScrollTo()
        shot("09-photos")
        scroll("Create schedule").performClick()
        waitFor("Schedule from payment")
        shot("28-schedule")
        ui.onNodeWithContentDescription("Back").performClick()
        assertEquals(active.revision,profiles.revision())
        ui.onNodeWithContentDescription("Back").performClick()
        scroll("Expense").performClick()
        ui.onNodeWithTag("payment-title").performTextReplacement("Groce")
        scroll("Groceries").performClick()
        ui.onNodeWithTag("amount").assertTextContains("42.8")
        ui.onNodeWithContentDescription("Back").performClick()
        assertEquals(active.revision,profiles.revision())
        scroll("Expense").performClick()
        scroll("Save payment").performClick()
        waitFor("Enter a positive amount and a title. Check each item and the instalment count.")
        ui.onNodeWithTag("amount").performScrollTo()
        shot("10-error")
        ui.onNodeWithContentDescription("Dismiss error").performClick()
        ui.onNodeWithTag("amount").performTextReplacement("6.25")
        ui.onNodeWithTag("payment-title").performScrollTo().performClick().performTextReplacement("Lunch")
        device.waitForIdle(500)
        shot("11-entry")
        ui.onNodeWithTag("payment-title").performImeAction()
        scroll("Save payment").performClick()
        waitFor("Payment saved")
        shot("12-saved")
        val changed=profiles.ledger()
        assertEquals(11,changed.entries.size)
        equal("3989.61",changed.total("EUR",EpochMillis.now()))
        val lunch=changed.entries.single{it.title=="Lunch"}
        scroll("Edit").performClick()
        ui.onNodeWithTag("amount").performScrollTo().performTextReplacement("7.50")
        scroll("Save payment").performClick()
        waitFor("Payment saved")
        val edited=profiles.ledger()
        equal("-7.50",edited.byId.getValue(lunch.id).amount)
        equal("3988.36",edited.total("EUR",EpochMillis.now()))
        assertThrows(Exception::class.java){ engine.restore(input,RestoreAction.ALL_PROFILES,edited.profile,key) }
        assertEquals(edited.revision,profiles.revision())
        val editedRows=profiles.tableProofs(edited.profile)
        assertNotEquals(startingRows["finance_transactions"],editedRows["finance_transactions"])
        engine.recipient(File(app.filesDir,"hybrid.pub").readText().trim())
        engine.configureFolder(picker)
        assertEquals(BackupProtectionMode.ENCRYPTED,engine.status().choice.mode)
        val end=SystemClock.elapsedRealtime()+60000L
        while(engine.status().lastSuccessAtMs==null && SystemClock.elapsedRealtime()<end) SystemClock.sleep(250)
        assertNotNull("No automatic backup. Error "+engine.status().error,engine.status().lastSuccessAtMs)
        val backup=children(picker).filterKeys{it.startsWith(app.packageName+"-copy-")}.values.first()
        requireNotNull(app.contentResolver.openInputStream(backup)).use {
            assertEquals("age-encryption.org/v1",it.bufferedReader().readLine())
        }
        val verified=engine.status()
        assertFalse(verified.pending)
        profiles.edit(edited,"Exercise backup rollback"){ deleted(lunch.id,true) }
        equal("3995.86",profiles.ledger().total("EUR",EpochMillis.now()))
        // A commit schedules work. A recent verified copy still limits the automatic publication rate.
        assertTrue(engine.status().pending)
        SystemClock.sleep(3000)
        val pending=engine.status()
        assertTrue(pending.pending)
        assertEquals(verified.lastSuccessAtMs,pending.lastSuccessAtMs)
        assertEquals(verified.copies,pending.copies)
        assertTrue(engine.exportNow())
        val forced=engine.status()
        assertFalse(forced.pending)
        assertEquals(verified.copies+1,forced.copies)
        assertTrue(requireNotNull(forced.lastSuccessAtMs)>requireNotNull(verified.lastSuccessAtMs))
        assertEquals(2,children(picker).keys.count{it.startsWith(app.packageName+"-copy-")})
        engine.restore(backup,RestoreAction.ALL_PROFILES,edited.profile,key)
        val after=profiles.ledger()
        assertEquals(editedRows,profiles.tableProofs(after.profile))
        assertEquals(edited.entries,after.entries)
        assertEquals(edited.transfers,after.transfers)
        assertEquals(edited.rules,after.rules)
        assertEquals(edited.banking,after.banking)
        assertEquals(edited.cards,after.cards)
        equal("3988.36",after.total("EUR",EpochMillis.now()))
        originals(after)
        refresh(after)
        val model=ui.activity.wallet
        ui.runOnIdle { model.home(Page.OVERVIEW) }
        waitFor("Lunch")
        shot("13-restored")
        engine.configureFolder(null)
        profiles.switchTo(second.id)
        assertEquals(secondRows,profiles.tableProofs(second.id))
        profiles.switchTo(after.profile)
        File(app.cacheDir,"review/device.json").writeText(JSONObject().put("profiles",2)
            .put("entries",after.entries.size).put("originalsVerified",2).put("bankAccounts",after.banking.banks.size)
            .put("encrypted",true).put("autoExport",true).put("initialReimportBlocked",true)
            .put("pendingAfterEdit",pending.pending).put("manualBackupVerified",!forced.pending)
            .put("automaticCopyAtMs",verified.lastSuccessAtMs).put("manualCopyAtMs",forced.lastSuccessAtMs)
            .put("tablesPerProfile",startingRows.size).put("projectionChecks",2)
            .put("automaticRestoreChecks",2).put("integrityVerified",true)
            .put("activeAfterConversion",startingRows.receipt()).put("activeAfterEdit",editedRows.receipt())
            .put("inactiveAtBothRestores",secondRows.receipt())
            .put("atMs",EpochMillis.now()).put("app",args.getString("appRevision"))
            .put("common",args.getString("commonRevision")).toString())
    }

    @Test fun contextualHelpAndNavigationWithoutNetwork() {
        val guide=SoldiSettings.contextualHelp
        val overview=requireNotNull(guide.resolve(HelpKey("overview")))
        assertEquals(4251L,overview.uiId)
        assertEquals("G100",guide.article(overview.uiId)?.id)
        assertNull(guide.article(-1))
        // Exercise the runtime reader on every packaged UI identity as well as the visible examples.
        val index=JSONObject(requireNotNull(SoldiSettings::class.java.getResourceAsStream("/guide/index.json"))
            .bufferedReader().use { it.readText() })
        val contexts=index.getJSONObject("contexts")
        val topics=index.getJSONObject("topics")
        assertTrue(contexts.length()>=100 && topics.length()>=50)
        assertEquals(topics.keys().asSequence().toSet(),guide.articles.keys)
        val seen=mutableSetOf<Long>()
        for(name in contexts.keys()) {
            val row=contexts.getJSONObject(name)
            val target=requireNotNull(guide.resolve(HelpKey(name)))
            assertTrue(target.uiId>0 && seen.add(target.uiId))
            assertEquals(row.getLong("id"),target.uiId)
            val ids=row.getJSONArray("topics")
            assertEquals(List(ids.length()){ids.getString(it)},target.topics)
            val article=requireNotNull(guide.article(target.uiId))
            assertEquals(ids.getString(0),article.id)
            assertEquals(topics.getJSONObject(article.id).getString("title"),article.title)
            assertTrue(article.body.isNotBlank())
        }
        val share=index.getString("share")
        val addresses=guide.articles.values.mapNotNull{ it.url }
        assertTrue(addresses.isNotEmpty())
        assertEquals(addresses.size,addresses.distinct().size)
        assertTrue(addresses.all { HelpGuide.publicAddress(it) && (it.startsWith(share+"#/") || it.startsWith(share+"/")) })
        assertNotNull(guide.article(overview.uiId)?.url)
        val fields=guide.articles.getValue("G195")
        assertTrue(requireNotNull(fields.url) in addresses)
        for (context in listOf("search.values","search.related","bank.values","transaction.values")) {
            val action=requireNotNull(guide.resolve(HelpKey(context)))
            assertEquals(fields.id,guide.article(action.uiId)?.id)
        }
        assertFalse(HelpGuide.publicAddress("https://example.invalid/s/guide"))
        assertFalse(HelpGuide.publicAddress("https://workflowy.com/"))
        ui.onNodeWithContentDescription("Help for Read Overview").assertIsDisplayed().performClick()
        waitFor("On-device guide")
        ui.onNodeWithText("Open online").assertIsDisplayed().performClick()
        waitFor("The online guide is unavailable. You can keep reading here.")
        shot("14-help")
        ui.onNodeWithText("Choose a month and currency").performScrollTo().performClick()
        waitFor("Read Overview")
        ui.onNodeWithText("Close").performClick()
        scroll("Expense").performClick()
        ui.onNodeWithContentDescription("Help for Record an expense or income").performClick()
        waitFor("On-device guide")
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithText("Payment date").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Help for Choose a date or time").assertIsDisplayed().performClick()
        waitFor("On-device guide")
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Account").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Help for Choose an option from a list").assertIsDisplayed()
        device.pressBack()
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Back").performClick()
        openRecord("Lunch")
        scroll("Delete transaction").performClick()
        ui.onNodeWithContentDescription("Help for Delete and recover a transaction").assertIsDisplayed()
        ui.onNodeWithText("Delete").performClick()
        waitFor("Moved to recently deleted")
        ui.onNodeWithText("Undo").performClick()
        waitFor("Restored")
        equal("3988.36",profiles.ledger().total("EUR",EpochMillis.now()))
        ui.onNodeWithContentDescription("Search").performClick()
        scroll("Photo gallery").performClick()
        waitFor("Find an object")
        val revision=profiles.revision()
        ui.waitUntil(15000){ui.onAllNodesWithContentDescription("Open Groceries",substring=true)
            .fetchSemanticsNodes().size>=2}
        shot("25-gallery")
        select("Find an object")
        ui.onNodeWithTag("Describe an object").performTextReplacement("Green basket")
        scroll("Find by description").performClick()
        waitFor("Download for photo search?")
        ui.onNode(hasContentDescription("Help for Find an object by description or photo") and
            hasAnyAncestor(isDialog())).assertIsDisplayed()
        shot("26-model")
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(revision,profiles.revision())
        assertTrue(profiles.visualVectors(profiles.ledger()).isEmpty())
    }

    @Test fun compactSystemTheme() {
        val config=ui.activity.resources.configuration
        assertEquals(320,config.screenWidthDp)
        assertEquals(1.30f,config.fontScale,.01f)
        assertTrue(config.isNightModeActive)
        ui.onNodeWithTag("balance").assertIsDisplayed()
        ui.onNodeWithContentDescription("Help for Read Overview").assertIsDisplayed()
        shot("15-narrow")
        for(label in listOf("EUR","Overview","Accounts","Recurring","Spending","More")) {
            val lines=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            ui.onNodeWithText(label,useUnmergedTree=true).performSemanticsAction(
                androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult
            ) { action-> assertTrue(action(lines)) }
            val result=lines.single()
            assertTrue("Clipped or wrapped: $label ${result.size} w=${result.didOverflowWidth} h=${result.didOverflowHeight}",result.let {
                it.lineCount==1 && !it.isLineEllipsized(0) && !it.hasVisualOverflow
            })
        }
        select("Accounts")
        shot("16-compactaccounts")
        select("Overview")
        scroll("Expense").performClick()
        ui.onNodeWithTag("amount").performClick().performTextReplacement("1,23")
        ui.onNodeWithTag("amount").performImeAction()
        scroll("Save payment").assertIsDisplayed()
        shot("22-compactform")
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithContentDescription("Search").performClick()
        scroll("Repeated values").performClick()
        waitFor("Find a value or field")
        ui.onNodeWithTag("value-list").assertIsDisplayed()
        shot("34-compactvalues")
    }

    @Test fun repeatedFieldsAreLocalAndNavigateAcrossMonths() {
        val start=profiles.ledger()
        val model=ui.activity.wallet
        val wallet=Account(name="Market wallet",currency="EUR")
        val today=EpochMillis.now().local().toLocalDate()
        fun beans()=Purchase(name="Coffee beans",quantity=BigDecimal("2.00"),price=BigDecimal("4.25"))
        val recent=Entry(account=wallet.id,title="Saturday basket",amount=BigDecimal("-12.50"),currency="EUR",
            atMs=today.midnight(),merchant="Corner Grocer",store="Riverside",category="Food",
            tags=setOf("Weekend","One visit"),notes="Collect at the side door",
            lines=listOf(beans(),Purchase(name="Olive bread",quantity=BigDecimal.ONE,price=BigDecimal("4"))))
        val older=recent.copy(id=newId(),title="Coffee refill",amount=BigDecimal("-8.50"),
            atMs=today.minusMonths(2).midnight(),tags=setOf("Weekend"),notes="",lines=listOf(beans()))
        val basket=start.banking.current.single{it.title=="Green Basket"}
        val metro=start.banking.current.single{it.title=="Metro pass"}
        assertEquals(basket.external,metro.external)
        val page="""{"transactions":[
            {"payment_method":"Contactless","creditor":{"name":"Sample label"},"token":"Hidden value","title":"4000 0000 0000 0001"},
            {"payment_method":"Contactless","debtor":{"name":"Sample label"},"token":"Hidden value","title":"4000 0000 0000 0001"}
        ]}"""
        profiles.edit(start,"Synthetic repeated fields"){
            account(wallet)
            payment(older)
            payment(recent)
            val doc=page.byteInputStream().use { ProfileDocuments.add(db,"sample.json","application/json",it) }
            val id=newId()
            db.updateSql("INSERT INTO bank_archive VALUES(?,?,?,?,?,?)",id,basket.external,basket.bank,
                "transactions_page",nowMs,doc.id)
            listOf(basket,metro).forEachIndexed { pos,row ->
                db.updateSql("INSERT INTO bank_archive_entries VALUES(?,?,?,?)",id,pos,row.reference,null)
            }
        }
        val added=profiles.ledger()
        refresh(added)
        val data=requireNotNull(model.ledger)
        assertFalse(data.facetSources.incomplete)
        val index=data.facets
        val method=index.browse("Contactless").single()
        assertEquals(2,index.count(method.key))
        assertEquals("payment_method",method.key.path)
        val bankResult=index.matching(method.key)
        assertEquals(setOf(basket.key,metro.key),bankResult.bank.map{it.key}.toSet())
        assertEquals(2,bankResult.payments.size)
        assertEquals(2,bankResult.lines.size)
        assertTrue(data.facetSources.archive.values.flatten().none{it.label.contains("Hidden") || it.label.contains("4000")})
        assertTrue(index.browse("Sample label").isEmpty())
        val time=requireNotNull(index.payment(recent).firstField(FacetKind.TIME))
        assertTrue(index.isLink(time))
        assertTrue(index.matching(time.key).payments.map{it.id}.containsAll(listOf(recent.id,older.id)))
        val tag=index.browse("#weekend").single()
        val matches=index.matching(tag.key)
        assertEquals(listOf(recent.id,older.id),matches.payments.map{it.id})
        assertEquals(3,matches.lines.size)
        assertTrue(matches.bank.isEmpty())
        assertEquals(2,index.matching(index.browse("Coffee beans").single().key).lines.size)
        ui.runOnIdle { model.openTransaction(recent.id) }
        waitFor("Saturday basket")
        ui.onNodeWithText("#One visit").assertHasNoClickAction()
        scroll("#Weekend").assertIsDisplayed()
        shot("29-links")
        ui.onNodeWithContentDescription("Help for Find records with the same value").performScrollTo().assertIsDisplayed()
        scroll("Corner Grocer").performClick()
        waitFor("Matching records")
        ui.onNodeWithTag("group-list").assertTextContains("2")
        ui.onNodeWithTag("matching-list").performScrollToNode(hasTestTag("group-shop"))
        ui.onNodeWithTag("group-shop").assertTextContains("3")
        shot("30-related")
        ui.onNodeWithTag("matching-list").performScrollToIndex(0)
        ui.onNodeWithTag("group-list").performClick()
        ui.onNodeWithTag("matching-list").performScrollToNode(hasText("Olive bread"))
        openRecord("Olive bread")
        waitFor("Saturday basket")
        assertEquals(recent.id,model.route.id)
        ui.onNodeWithContentDescription("Back").performClick()
        waitFor("Matching records")
        assertTrue("Transactions" in requireNotNull(model.route.values).closed)
        ui.onNodeWithContentDescription("Back").performClick()
        scroll("#Weekend").performClick()
        waitFor("Matching records")
        assertEquals(tag.key,model.route.values?.selected)
        ui.onNodeWithContentDescription("Help for Find records with the same value").performClick()
        waitFor("On-device guide")
        ui.onNodeWithText("Open online").assertIsDisplayed()
        shot("31-valuehelp")
        ui.onNodeWithText("Close").performClick()
        assertEquals(added.revision,profiles.revision())
        ui.runOnIdle { model.home(Page.OVERVIEW) }
        ui.onNodeWithContentDescription("Search").performClick()
        scroll("Repeated values").performClick()
        waitFor("Find a value or field")
        ui.onNode(hasAnyAncestor(hasTestTag("value-list")) and hasText("Corner Grocer")).assertIsDisplayed()
        shot("32-values")
        ui.onNodeWithTag("value-query").performTextReplacement("#wee")
        selectValue("#Weekend")
        waitFor("Matching records")
        assertEquals(tag.key,model.route.values?.selected)
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithTag("value-query").assertTextContains("#wee").performTextReplacement("Contactless")
        selectValue("Contactless")
        waitFor("Matching records")
        ui.onNodeWithTag("group-list").performClick()
        ui.onNodeWithTag("group-shop").performClick()
        ui.onNodeWithTag("matching-list").performScrollToNode(hasTestTag("group-bank"))
        ui.onNodeWithTag("group-bank").assertTextContains("2")
        shot("33-movements")
        ui.onNodeWithTag("matching-list").performScrollToNode(hasText("Green Basket"))
        openRecord("Green Basket")
        waitFor("View linked payment")
        ui.onNodeWithContentDescription("Help for Find records with the same value").performScrollTo().assertIsDisplayed()
        scroll("Contactless").performClick()
        assertEquals(method.key,model.route.values?.selected)
        assertEquals(added.revision,profiles.revision())
        ui.runOnIdle { model.related(tag.key) }
        profiles.edit(added,"Hide one purchase"){ deleted(older.id,true) }
        refresh(profiles.ledger())
        waitFor("This value is no longer repeated in this profile.")
        profiles.edit(profiles.ledger(),"Restore one purchase"){ deleted(older.id,false) }
        refresh(profiles.ledger())
        ui.onNodeWithTag("group-list").assertTextContains("2")
        profiles.switchTo(profiles.profiles().all.single{it.name=="Studio"}.id)
        refresh(profiles.ledger())
        assertTrue(model.root)
        assertNull(model.route.values)
        assertTrue(requireNotNull(model.ledger).facets.browse("#weekend").isEmpty())
        assertTrue(requireNotNull(model.ledger).facetSources.archive.isEmpty())
        profiles.switchTo(added.profile)
        refresh(profiles.ledger())
        assertEquals(2,requireNotNull(model.ledger).facets.count(tag.key))
        // An optional, damaged statement must not block opening the ledger or hide valid evidence.
        profiles.edit(profiles.ledger(),"Unreadable optional statement") {
            val doc="{".byteInputStream().use { ProfileDocuments.add(db,"partial.json","application/json",it) }
            val id=newId()
            db.updateSql("INSERT INTO bank_archive VALUES(?,?,?,?,?,?)",id,basket.external,basket.bank,
                "transactions_page",nowMs,doc.id)
            db.updateSql("INSERT INTO bank_archive_entries VALUES(?,?,?,?)",id,0,basket.reference,null)
        }
        refresh(profiles.ledger())
        val partial=requireNotNull(model.ledger)
        assertTrue(partial.facetSources.incomplete)
        assertEquals(2,partial.facets.matching(method.key).bank.size)
        ui.runOnIdle { model.browseValues() }
        ui.onNodeWithText("Some saved statements could not be indexed.").assertIsDisplayed()
        ui.onNodeWithTag("value-query").performTextReplacement("#unavailable")
        waitFor("No repeated values match this search.")
        ui.onNodeWithTag("value-query").performTextReplacement("#wee")
        selectValue("#Weekend")
        ui.onNodeWithTag("group-list").assertTextContains("2")
        println("Verified repeated fields, local profile, cross-month links, privacy, deduplication, navigation and refresh")
    }

    @Test fun bankMatchingAttachmentsInstalmentsAndStaleWriters() {
        val start=profiles.ledger()
        assertNull(BalanceAlerts.threshold(app,profiles.serviceScope()))
        val observed=EpochMillis.now()
        val movementAccount=start.banking.current.single{it.title=="Metro pass"}
        val local=start.byAccount.getValue(start.banking.mapping(movementAccount)!!.account)
        val booked=HistoricBalance(movementAccount.external,movementAccount.bank,observed,"EUR","ITBD",
            start.balance(local,observed)-BigDecimal("10.50"),observed.local().toLocalDate())
        fun exampleReading(vararg rows:HistoricBalance)=start.copy(banking=start.banking.copy(
            fetchedAtMs=observed,balances=rows.toList()))
        assertEquals(1,exampleReading(booked).differences(BigDecimal("10.50")).size)
        assertTrue(exampleReading(booked).differences(BigDecimal("10.51")).isEmpty())
        assertTrue(exampleReading(booked,booked).differences(BigDecimal.ZERO).isEmpty())
        assertTrue(exampleReading(booked.copy(seenMs=observed-1)).differences(BigDecimal.ZERO).isEmpty())
        assertTrue(exampleReading(booked.copy(kind="ITAV")).differences(BigDecimal.ZERO).isEmpty())
        val pending=start.banking.current.single{it.title=="Bistro"}
        val metro=start.banking.current.single{it.title=="Metro pass"}
        val newItem=start.banking.current.single{it.title=="Stationery"}
        val basket=start.banking.current.single{it.title=="Green Basket"}
        assertEquals(2,start.banking.sources.getValue(basket.key).size)
        val observedCard=start.banking.observedCards.getValue(basket.external).single()
        assertTrue(start.banking.sources.getValue(basket.key).all{it.card==observedCard})
        assertEquals("4826",start.cards.single{it.id==observedCard}.lastFour)
        val mail=start.receiptOptions(basket).single()
        assertEquals(basket.receiptKey,mail.bankReference)
        val monthlyPlan=start.planOptions(metro).single()
        assertEquals(monthlyPlan.id,start.banking.plans[metro.key])
        assertThrows(IllegalArgumentException::class.java){
            profiles.edit(start,"Reject unrelated reference"){linkEvidence(start,newItem,mail.id,monthlyPlan.id)}
        }
        check(!pending.booked && start.needsReview(metro) && newItem.booked)
        assertThrows(Exception::class.java){profiles.edit(start,"Reject pending"){match(start,pending,null,true)}}
        assertThrows(Exception::class.java){profiles.edit(start,"Review needed"){match(start,metro,null)}}
        val existing=start.candidates(metro).single()
        profiles.edit(start,"Confirm local match"){match(start,metro,existing.id)}
        val linked=profiles.ledger()
        assertEquals(start.entries,linked.entries)
        assertThrows(Exception::class.java){profiles.edit(start,"Out of date"){deleted(existing.id,true)}}
        profiles.edit(linked,"Unlink receipt only"){linkEvidence(linked,basket,null,null)}
        val unlinked=profiles.ledger()
        assertEquals(linked.entries,unlinked.entries)
        assertNull(unlinked.receipts.single().bankReference)
        assertEquals(mail.entry,unlinked.receipts.single().entry)
        profiles.edit(unlinked,"Restore receipt link"){linkEvidence(unlinked,basket,mail.id,null)}
        val restored=profiles.ledger()
        assertEquals(start.receipts,restored.receipts)
        assertEquals(start.banking.plans,restored.banking.plans)
        profiles.edit(restored,"Import booked movement"){match(restored,newItem,null)}
        val once=profiles.ledger()
        profiles.edit(once,"Second attempt"){match(once,newItem,null)}
        val twice=profiles.ledger()
        assertEquals(start.entries.size+1,twice.entries.size)
        assertEquals(once.entries,twice.entries)
        equal("3983.35",twice.total("EUR",EpochMillis.now()))
        val paid=twice.entries.single{it.title=="Groceries"}
        val dir=File(app.cacheDir,"captures").apply{mkdirs()}
        val invalidImage=File(dir,"renamed.png").apply { writeText("%PDF-1.6 synthetic") }
        val invalidUri=FileProvider.getUriForFile(app,app.packageName+".captures",invalidImage)
        assertThrows(IllegalArgumentException::class.java){
            profiles.edit(twice,"Reject mislabeled image"){ photo(app,invalidUri,paid.id,null) }
        }
        assertEquals(twice.revision,profiles.revision())
        assertEquals(paid,profiles.ledger().byId.getValue(paid.id))
        val image=File(dir,"synthetic.png")
        ui.activity.wallet.original(twice,paid.attachments.first().document){it.copyTo(image,overwrite=true)}
        val uri=FileProvider.getUriForFile(app,app.packageName+".captures",image)
        profiles.edit(twice,"Add photo without scanning"){photo(app,uri,paid.id,paid.lines.first().id)}
        val withPhoto=profiles.ledger()
        val originals=withPhoto.byId.getValue(paid.id).attachments
        assertEquals(3,originals.size)
        assertTrue(originals.single{it.id !in paid.attachments.map{a->a.id}}.indexedText.isBlank())
        assertEquals(twice.entries.size,withPhoto.entries.size)
        equal("3983.35",withPhoto.total("EUR",EpochMillis.now()))
        val transfer=withPhoto.transfers.single()
        profiles.edit(withPhoto,"Undo pair"){deleted(transfer.target,true)}
        val deletedPair=profiles.ledger()
        equal("4083.35",deletedPair.total("EUR",EpochMillis.now()))
        equal("62.35",deletedPair.total("DKK",EpochMillis.now()))
        profiles.edit(deletedPair,"Restore pair"){deleted(transfer.source,false)}
        val pair=profiles.ledger()
        equal("3983.35",pair.total("EUR",EpochMillis.now()))
        equal("803.57",pair.total("DKK",EpochMillis.now()))
        val order=Entry(account=paid.account,title="Three parts",amount=BigDecimal("-10"),currency="EUR",atMs=EpochMillis.now())
        profiles.edit(pair,"Split exactly"){payment(order,3)}
        val split=profiles.ledger().entries.filter{it.title=="Three parts"}
        assertEquals(3,split.size)
        equal("-10",split.fold(BigDecimal.ZERO){total,row->total+row.amount})
        assertEquals(listOf(1,2,3),split.mapNotNull{it.instalment}.sorted())
        val beforeVectors=profiles.ledger()
        val vector=FloatArray(512){ if(it==0) 1f else 0f }
        val example=paid.attachments.first().id
        assertTrue(profiles.visualVectors(beforeVectors).isEmpty())
        profiles.edit(beforeVectors,"Synthetic index"){ cacheVectors(mapOf(example to vector)) }
        val indexed=profiles.ledger()
        assertArrayEquals(vector,profiles.visualVectors(indexed).getValue(example),0f)
        assertEquals(beforeVectors.entries,indexed.entries)
        assertEquals(beforeVectors.owned,indexed.owned)
        val store=FinanceSemanticAssetStore(app)
        val small=File(dir,"integrity").apply{writeText("abc")}
        val hash="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertTrue(store.isCurrent(small,hash))
        small.writeText("modified")
        assertFalse(store.isCurrent(small,hash))
        val today=EpochMillis.now().local().toLocalDate()
        val monthly=Rule(title="Monthly groceries",account=paid.account,amount=BigDecimal("-10"),
            currency=paid.currency,start=today,tags=setOf("Household"))
        profiles.edit(indexed,"First occurrence override"){
            rule(monthly)
            exception(monthly,today,BigDecimal("-11"),null,false)
        }
        val exceptionDay=profiles.ledger()
        equal("-11",exceptionDay.due(today,today).single{it.rule.id==monthly.id}.amount)
        profiles.edit(exceptionDay,"All remaining occurrences"){ exception(monthly,today,BigDecimal("-12"),null,false,true) }
        val changed=profiles.ledger()
        val due=changed.due(today,today).single{it.rule.id==monthly.id}
        equal("-12",due.amount)
        profiles.edit(changed,"Post a scheduled payment"){ post(due) }
        val scheduled=profiles.ledger()
        assertTrue(scheduled.due(today,today).none{it.rule.id==monthly.id})
        assertThrows(IllegalArgumentException::class.java){profiles.edit(scheduled,"No double post"){post(due)}}
        assertEquals(scheduled.revision,profiles.revision())
        println("One booked import, pending rejected, one manual match, original photo and transfer pair verified")
    }
}

@RunWith(AndroidJUnit4::class)
class RevisionTest {
    @get:Rule val ui=createAndroidComposeRule<SettingsActivity>()
    @Test fun diagnosticsDisplayBothGitIdentities() {
        guard()
        val product=requireNotNull(args.getString("appRevision"))
        val shared=requireNotNull(args.getString("commonRevision"))
        assertNotEquals(product,shared)
        ui.waitUntil(15000){ui.onAllNodesWithText("Diagnostics").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithText("Diagnostics").performScrollTo().performClick()
        ui.onNodeWithText(product,substring=true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(shared,substring=true).assertIsDisplayed()
        ui.onNodeWithContentDescription("Help for Check the installed version and backup state").assertIsDisplayed()
        capture("23-revisions")
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Database & backup").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Help for Protect backups with a recovery key").performScrollTo().assertIsDisplayed()
        capture("24-backup")
    }
}
