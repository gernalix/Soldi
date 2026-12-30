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

import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import com.gernalix.common.settings.HelpKey

internal val help_GALLERY=HelpKey("photo.gallery")

@Composable internal fun Gallery(m:WalletModel,d:Ledger) {
    val items=remember(d.revision) { d.posted.flatMap{it.attachments}.filter { it.mime.startsWith("image/") } }
    if(items.isEmpty()) {
        Empty("camera","No photos on your saved payments yet.")
        ActionButton("Receipt photos","camera"){m.go(Page.PHOTOS)}
        return
    }
    var mode by remember { mutableStateOf("All photos") }
    ChoiceBar(listOf("All photos","Find an object"),mode){mode=it}
    if(mode=="All photos") {
        LazyVerticalGrid(columns=GridCells.Adaptive(86.dp),modifier=Modifier.fillMaxWidth().heightIn(max=530.dp),
            horizontalArrangement=Arrangement.spacedBy(5.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            items(items,key={it.id}) { a->
                val description="Open "+d.byId.getValue(a.entry).label+" · "+a.title
                Box(Modifier.aspectRatio(1f).clip(smallPaper).clickable(onClickLabel=description){ m.openTransaction(a.entry) }
                    .semantics{ contentDescription=description }) {
                    Preview(m,d,a,tile=true)
                }
            }
        }
        Hint("Tap any photo to open its payment.")
    } else VisualSearch(m,d)
}

@Composable private fun VisualSearch(m:WalletModel,d:Ledger) {
    val scope=rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var offered by remember { mutableStateOf(false) }
    var picture by remember { mutableStateOf<Uri?>(null) }
    var running by remember { mutableStateOf<Job?>(null) }
    var complete by remember { mutableIntStateOf(0) }
    var total by remember { mutableIntStateOf(0) }
    var result by remember { mutableStateOf<VisualResult?>(null) }
    fun search(download:Boolean=false) {
        if(running!=null) return
        val term=query
        val photo=picture
        result=null
        complete=0
        total=0
        m.error=null
        running=scope.launch {
            try {
                result=m.findPhotos(d,term,photo,download){n,size->withContext(Dispatchers.Main){complete=n;total=size}}
                if(result?.added!=0) m.refresh()
            } catch(c:CancellationException){throw c}
            catch(_:MissingPhotoModel){offered=true}
            catch(_:Exception){m.invalid("Photo search could not finish. Check the image, storage and model, or use ordinary search.")}
            catch(_:LinkageError){m.invalid("This device cannot run the image model. Use ordinary search.")}
            finally {running=null}
        }
    }
    HelpRow("Visual matches",HelpKey("visual.search"))
    Hint("Describe an object or choose a temporary photo. Similarity is an estimate. Check each payment before relying on a match.")
    if(running!=null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Hint(if(total==0) "Preparing on-device search…" else "Comparing photos · $complete / $total")
        TextButton(onClick={running?.cancel()}){ Text("Stop search") }
    } else {
        Field("Describe an object",query){query=it.take(128)}
        ActionButton("Find by description","search",primary=true,enabled=query.isNotBlank()) { picture=null;search() }
        PhotoActions(m,visual=true){uri->picture=uri;search()}
        result?.let { values->
            Heading("Possible matches · ${values.hits.size}")
            if(values.unreadable>0) Hint("${values.unreadable} images could not be compared. Check their originals.",true)
            Collection(values.hits,"No close matches. Try another description or photo.",10){hit,split->
                val e=d.byId.getValue(hit.photo.entry)
                if(split) HorizontalDivider(color=thin)
                Row(Modifier.fillMaxWidth().clickable{m.openTransaction(e.id)}.padding(12.dp),
                    horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
                    Preview(m,d,hit.photo)
                    Column(Modifier.weight(1f)){
                        Text(e.label,fontWeight=FontWeight.SemiBold)
                        Hint("Similarity · "+(hit.similarity.coerceIn(0f,1f)*100).toInt()+"%")
                    }
                }
            }
        }
    }
    if(offered) Confirm(HelpKey("visual.download"),"Download for photo search?",
        "Get TinyCLIP and its vocabulary from Hugging Face (about 27 MB). The host can see the download request. Photos and descriptions stay on this device. Local comparisons add a search index to this profile's backups.",
        "Download",{offered=false}) {offered=false;search(true)}
}
