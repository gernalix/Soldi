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

import android.graphics.Bitmap
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File

@Composable internal fun PhotoActions(m:WalletModel,scan:Boolean=false,visual:Boolean=false,chosen:(Uri)->Unit) {
    val context=LocalContext.current
    var captured by rememberSaveable { mutableStateOf<String?>(null) }
    val gallery=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri-> if(uri!=null) chosen(uri)}
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()){success->
        captured?.let { path ->
            val file=File(path)
            if(success && file.isFile) chosen(FileProvider.getUriForFile(context,context.packageName+".captures",file))
            else file.delete()
        }
        captured=null
    }
    if(visual) HelpRow("Find by photo",HelpKey("visual.query"))
    else HelpRow(if(scan) "Image for scanning" else "Add an original",if(scan) HelpKey("photo.scan") else HelpKey("photo.attach"))
    ActionButton(if(visual) "Choose comparison photo" else if(scan) "Scan an image" else "Attach image","camera",primary=!visual) {
        gallery.launch(arrayOf("image/*"))
    }
    ActionButton("Take photo","camera"){
        m.validate("No camera is available. You can choose an existing image.") {
            val parent=File(context.cacheDir,"captures").apply{mkdirs()}
            val file=File.createTempFile("photo-",".jpg",parent)
            captured=file.absolutePath
            camera.launch(FileProvider.getUriForFile(context,context.packageName+".captures",file))
        }
    }
}

@Composable internal fun Preview(m:WalletModel,d:Ledger,a:Attachment,large:Boolean=false,tile:Boolean=false) {
    var failed by remember(a.document){mutableStateOf(false)}
    val bitmap by produceState<Bitmap?>(null,a.document,large,d.profile) {
        try {value=withContext(Dispatchers.IO){m.decode(d,a.document,if(large) 2048 else 220)}}
        catch(c:CancellationException){throw c}
        catch(_:Exception){failed=true}
    }
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val surface = if(large) Modifier.fillMaxWidth().height(360.dp).clip(smallPaper)
        .pointerInput(a.document) {
            detectTransformGestures { _,pan,factor,_ ->
                zoom=(zoom*factor).coerceIn(1f,5f)
                val range=(zoom-1)/2
                offset=Offset((offset.x+pan.x).coerceIn(-size.width*range,size.width*range),
                    (offset.y+pan.y).coerceIn(-size.height*range,size.height*range))
            }
        } else if(tile) Modifier.fillMaxSize() else Modifier.size(72.dp).clip(smallPaper)
    Box(surface.background(colors.surfaceContainerHigh),contentAlignment=Alignment.Center) {
        val picture=bitmap
        when {
            failed -> Glyph("file")
            picture==null -> CircularProgressIndicator(Modifier.size(20.dp))
            else -> Image(picture.asImageBitmap(),a.title,Modifier.fillMaxSize().graphicsLayer(
                scaleX=zoom,scaleY=zoom,translationX=offset.x,translationY=offset.y),
                contentScale=if(large) ContentScale.Fit else ContentScale.Crop)
        }
    }
    if(failed && large) Hint("Preview unavailable. Save the verified original to inspect it.",true)
}

@Composable private fun PhotoList(m:WalletModel,d:Ledger,items:List<Attachment>) {
    Collection(items,"No images yet.",12){ a,split->
        val entry=d.byId.getValue(a.entry)
        val owner=entry.lines.find{it.id==a.line}?.name ?: entry.label
        if(split) HorizontalDivider(color=thin)
        Row(Modifier.fillMaxWidth().clickable{m.go(Page.IMAGE,a.id)}.padding(12.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Preview(m,d,a)
            Column(Modifier.weight(1f)) {
                Text(owner,fontWeight=FontWeight.SemiBold)
                Hint(listOf(a.title,entry.day.display()).filter{it.isNotBlank()}.joinToString(" · "))
            }
            Glyph("arrow",18)
        }
    }
}

@Composable private fun AttachTo(m:WalletModel,d:Ledger,entry:Entry) {
    var line by remember(entry.id) { mutableStateOf("") }
    if(entry.lines.isNotEmpty()) Choose("Attach to",line,listOf("")+entry.lines.map{it.id},
        {id->entry.lines.find{it.id==id}?.name ?: "Entire payment"}) {line=it}
    Hint("This saves the original on the selected payment. It will not scan the image or change your balance.")
    PhotoActions(m){uri->
        val target=line.nonempty()
        m.save(d,"Original photo attached",stay=true,success="Image attached") { photo(m.host,uri,entry.id,target) }
    }
}

@Composable internal fun PaymentPhotos(m:WalletModel,d:Ledger,entry:Entry) {
    HelpRow("Receipt photos",HelpKey("transaction.photos"))
    if(entry.attachments.isNotEmpty()) PhotoList(m,d,entry.attachments)
    AttachTo(m,d,entry)
}

@Composable private fun Scan(m:WalletModel,d:Ledger,fx:Boolean) {
    var processing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var source by remember { mutableStateOf<Uri?>(null) }
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    Pane(true) {
        if(fx) HelpRow("Read a transfer",HelpKey("exchange.scan"))
        else Text("Read a receipt",fontWeight=FontWeight.SemiBold)
        Hint("Text recognition runs on this device. Review and correct the text, then check the amounts before saving.")
    }
    if(processing) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
        PhotoActions(m,true){uri->
            source=uri
            processing=true
            scope.launch {
                val reader=TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                try {
                    val image=withContext(Dispatchers.IO){InputImage.fromFilePath(context,uri)}
                    val result=reader.process(image)
                    suspendCancellableCoroutine<Unit> { continuation ->
                        result.addOnCompleteListener { response->
                            if(continuation.isActive) {
                                if(response.isSuccessful) text=response.result.text.take(65536)
                                if(!response.isSuccessful || text.isBlank()) m.invalid("Text was unclear. Enter it manually or try another image.")
                                continuation.resumeWith(Result.success(Unit))
                            }
                        }
                    }
                } catch(c:CancellationException){throw c}
                catch(_:Exception){m.invalid("The image could not be read. You can still enter the text manually.")}
                finally {reader.close();processing=false}
            }
        }
        Field("Recognised text or manual entry",text,lines=true){text=it.take(65536)}
        ActionButton("Review details","check",primary=true,enabled=text.isNotBlank()) {
            if(fx) {
                val candidate=RevolutScreenshotParser.parse(text,d.accounts)
                if(candidate==null) m.invalid("Include one debit and one credit, each with a currency.")
                else m.go(Route(Page.EXCHANGE,exchange=candidate))
            } else {
                val scan=ReceiptParser().parse(text)
                m.go(Route(Page.NEW_EXPENSE,scan=scan,source=source))
            }
        }
        ActionButton("Enter manually","edit"){m.go(if(fx) Page.EXCHANGE else Page.NEW_EXPENSE)}
    }
}

@Composable internal fun SaveOriginal(m:WalletModel,d:Ledger,document:String,name:String,mime:String) {
    val scope=rememberCoroutineScope()
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { target->
        if(target!=null) scope.launch {
            try {
                withContext(Dispatchers.IO){
                    m.original(d,document) { file->
                        requireNotNull(m.host.contentResolver.openOutputStream(target,"wt")).use { out->
                            file.inputStream().use{it.copyTo(out)}
                        }
                    }
                }
                m.notice="Original saved"
            } catch(c:CancellationException){throw c}
            catch(_:Exception){m.invalid("Could not save this original. Check storage and access.")}
        }
    }
    HelpRow("Export",HelpKey("document.export"))
    Hint("An exported copy is outside the encrypted backup. Choose a private location.")
    ActionButton("Save original","file"){save.launch(name.ifBlank{"Original"})}
}

@Composable internal fun PhotoPages(m:WalletModel,d:Ledger,r:Route) {
    when(r.page) {
        Page.CAMERA -> Scan(m,d,r.extra=="fx")
        Page.IMAGE -> {
            val a=d.entries.flatMap{it.attachments}.find{it.id==r.id} ?: return
            Preview(m,d,a,true)
            Pane {
                PairLine("Title",a.title)
                PairLine("Original","${a.mime} · ${a.bytes} bytes")
                a.indexedText.trim().takeIf{it.isNotEmpty()}?.let{Hint(it)}
            }
            ActionButton("Open payment","card"){m.openTransaction(a.entry)}
            SaveOriginal(m,d,a.document,a.title,a.mime)
        }
        Page.EVIDENCE -> {
            var name by remember { mutableStateOf("") }
            val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri->
                if(uri!=null) {
                    val title=name.trim()
                    m.save(d,"Purchase document added",stay=true){ addDocument(m.host,uri,title) }
                }
            }
            HelpRow("Import a document",HelpKey("document.import"))
            Field("Document name",name){name=it}
            ActionButton("Add document","plus",enabled=name.isNotBlank()){pick.launch(arrayOf("application/pdf","image/*","text/plain"))}
            Heading("Saved documents")
            Collection(d.documents+d.banking.archives,"No documents yet."){item,split->
                Cell("file",item.title,item.dateMs.displayTime(),split=split){m.go(Page.DOCUMENT,item.document)}
            }
        }
        Page.DOCUMENT -> {
            val file=(d.documents+d.banking.archives).firstOrNull{it.document==r.id} ?: return
            val bank=file in d.banking.archives
            Pane {
                Text(file.title,fontWeight=FontWeight.Bold)
                Hint(file.dateMs.displayTime())
            }
            if(bank) {
                val text by produceState("",file.document) {
                    value=withContext(Dispatchers.IO) {
                        runCatching {m.original(d,file.document) { original ->
                            original.bufferedReader().use { input->
                                val chars=CharArray(16384)
                                val n=input.read(chars)
                                if(n>0) String(chars,0,n) else ""
                            }
                        }}.getOrDefault("Preview unavailable")
                    }
                }
                Pane { Hint("Verified archive preview · first 16,384 characters"); Text(text,fontSize=13.sp) }
            }
            SaveOriginal(m,d,file.document,file.title,if(bank) "application/json" else "application/octet-stream")
        }
        else -> {
            ActionButton("Scan receipt","camera",primary=true){m.go(Page.CAMERA)}
            val payments=d.posted.filter{it.id !in d.transferByEntry}
            if(payments.isNotEmpty()) {
                var selected by remember { mutableStateOf(payments.first().id) }
                Heading("Attach to an existing payment")
                Choose("Payment",selected,payments.map{it.id},{id->
                    val e=d.byId.getValue(id)
                    "${e.label} · ${e.amount.money(e.currency)} · ${e.day.display()}"
                }){selected=it}
                d.byId[selected]?.let{AttachTo(m,d,it)}
            }
            Heading("All images","Gallery"){m.go(Page.GALLERY)}
            PhotoList(m,d,d.posted.flatMap{it.attachments})
        }
    }
}

// Shared per route, independent of title, locale and row count.
internal val help_DOCUMENT = HelpKey("document.view")
internal val help_PHOTOS = HelpKey("photos")
internal val help_CAMERA = HelpKey("receipt.scan")
internal val help_IMAGE = HelpKey("image")
internal val help_EVIDENCE = HelpKey("documents")
