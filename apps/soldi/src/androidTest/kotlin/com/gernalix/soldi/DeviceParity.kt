package com.gernalix.soldi

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.gernalix.common.storage.ProfileStore
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Independent observer of the actual databases restored by the Android backup engine.
 * The runner supplies only public synthetic row counts and digests, never its reader or schema. */
internal data class TableProof(val rows:Int,val sha256:String)

/** Persist no fixture content or credentials in the instrumentation receipt. */
internal fun Map<String,TableProof>.receipt():JSONObject = JSONObject().also { record ->
    for((table,proof) in this) record.put(table,JSONObject().put("rows",proof.rows).put("sha256",proof.sha256))
}

private fun ByteArray.digestHex():String {
    val digits="0123456789abcdef"
    return buildString {
        for(byte in MessageDigest.getInstance("SHA-256").digest(this@digestHex)) {
            val value=byte.toInt() and 255
            append(digits[value ushr 4])
            append(digits[value and 15])
        }
    }
}

private fun String.quotedText()=buildString {
    append('"')
    for(c in this@quotedText) {
        when(c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\t' -> append("\\t")
            '\r' -> append("\\r")
            '\b' -> append("\\b")
            '\u000c' -> append("\\f")
            in '\u0000'..'\u001f' -> append("\\u"+c.code.toString(16).padStart(4,'0'))
            else -> append(c)
        }
    }
    append('"')
}

private fun Cursor.rowProof():String = (0 until columnCount).joinToString(",","[","]"){ column ->
    when(getType(column)) {
        Cursor.FIELD_TYPE_NULL -> "null"
        Cursor.FIELD_TYPE_INTEGER -> getLong(column).toString()
        Cursor.FIELD_TYPE_STRING -> getString(column).quotedText()
        Cursor.FIELD_TYPE_BLOB -> getBlob(column).let {
            """{"bytes":${it.size},"sha256":"${it.digestHex()}"}"""
        }
        else -> error("A binary floating point value entered the restored profile")
    }
}.toByteArray(Charsets.UTF_8).digestHex()

private fun SQLiteDatabase.proof(table:String):TableProof {
    require(table.matches(Regex("[a-z][a-z0-9_]*")))
    val records=mutableListOf<String>()
    rawQuery("SELECT * FROM \"$table\"",null).use { rows ->
        while(rows.moveToNext()) records.add(rows.rowProof())
    }
    return TableProof(records.size,records.sorted().joinToString("").toByteArray(Charsets.UTF_8).digestHex())
}

internal fun ProfileStore.tableProofs(profile:String):Map<String,TableProof> = read(profile) {
    rawQuery("PRAGMA integrity_check",null).use { assertTrue(it.moveToNext() && it.getString(0)=="ok" && !it.moveToNext()) }
    rawQuery("PRAGMA foreign_key_check",null).use { assertTrue(!it.moveToNext()) }
    val names=mutableListOf<String>()
    rawQuery("""SELECT name FROM sqlite_master WHERE type='table'
        AND name NOT GLOB 'sqlite_*' AND name<>'android_metadata' ORDER BY name""",null).use { cursor ->
        while(cursor.moveToNext()) names.add(cursor.getString(0))
    }
    names.associateWith{ table -> proof(table) }
}

internal fun ProfileStore.verifyProjection(profile:String,expected:File):Map<String,TableProof> {
    val data=JSONObject(expected.readText()).getJSONObject(profile)
    val actual=tableProofs(profile)
    assertEquals(data.keys().asSequence().toSet(),actual.keys)
    assertEquals(18,actual.keys.count{it.startsWith("finance_")})
    for((table,proof) in actual) {
        val reference=data.getJSONObject(table)
        assertEquals("Restored count for $table",reference.getInt("rows"),proof.rows)
        assertEquals("Restored digest for $table",reference.getString("sha256"),proof.sha256)
    }
    return actual
}
