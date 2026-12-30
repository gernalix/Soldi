package com.gernalix.soldi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import com.gernalix.common.storage.ProfileDocuments
import java.io.File

/** The attachment path has no recognizer and does not call payment(). */
internal fun LedgerWriter.photo(context: Context, source: Uri, entry: String, line: String?): String {
    require(source.scheme=="content")
    val resolver=context.contentResolver
    val opts=BitmapFactory.Options().apply {inJustDecodeBounds=true}
    val title=if(line==null) "Payment photo" else "Item photo"
    val doc=requireNotNull(resolver.openInputStream(source)).buffered().use { input ->
        // Validate the captured bytes themselves. A provider can change between two opens.
        input.mark(4 * 1024 * 1024)
        BitmapFactory.decodeStream(input,null,opts)
        require(opts.outWidth>0 && opts.outHeight>0 && opts.outMimeType?.startsWith("image/")==true)
        input.reset()
        ProfileDocuments.add(db,title,requireNotNull(opts.outMimeType),input)
    }
    val id=newId()
    require(doc.bytes>0)
    db.updateSql("INSERT INTO finance_attachments VALUES (?,?,?,?,?,?,?)",id,entry,
        if(line==null) "PHOTO" else "PHOTO_ITEM",line,title,doc.id,nowMs)
    return id
}

internal fun LedgerWriter.addDocument(context: Context, source: Uri, name: String) {
    require(source.scheme=="content")
    val resolver=context.contentResolver
    val mime=resolver.getType(source) ?: "application/octet-stream"
    val doc=requireNotNull(resolver.openInputStream(source)).use { ProfileDocuments.add(db,name,mime,it) }
    require(doc.bytes>0)
    db.updateSql("INSERT INTO purchase_evidence VALUES (?,?,?,?)",newId(),name,doc.id,nowMs)
}

internal fun <T> WalletModel.original(d:Ledger,id:String,action:(File)->T): T {
    val directory=File(host.cacheDir,"verified").apply{mkdirs()}
    val (_,file)=store.read(d.profile){ProfileDocuments.extract(this,id,directory)}
    return try { action(file) } finally { file.delete() }
}

internal fun WalletModel.decode(d:Ledger,id:String,width:Int): Bitmap = original(d,id) { file->
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder,info,_->
        val max=maxOf(info.size.width,info.size.height)
        require(max>0 && width>0)
        decoder.setTargetSampleSize(1+(max-1)/width)
        decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
    }
}
