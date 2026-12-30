package com.gernalix.soldi

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.gernalix.common.storage.ProfileStore
import java.math.BigDecimal
import java.security.MessageDigest

internal fun Ledger.differences(minimum:BigDecimal):Set<String> {
    require(minimum.signum()>=0)
    val stamp=banking.fetchedAtMs ?: return emptySet()
    val current=banking.balances.filter { it.seenMs==stamp && it.kind=="ITBD" }.groupBy { it.external to it.currency }
    return banking.mappings.mapNotNull { (key,mapping)->
        val booked=current[key]?.singleOrNull() ?: return@mapNotNull null
        val local=byAccount[mapping.account] ?: return@mapNotNull null
        if(local.currency!=booked.currency || local.openedAtMs>stamp ||
            (booked.day!=null && booked.day!=stamp.local().toLocalDate())) return@mapNotNull null
        val recorded=balance(local,stamp)
        val difference=(booked.value-recorded).abs()
        if(difference.signum()==0 || difference<minimum) return@mapNotNull null
        val text=listOf(booked.external,local.id,local.currency,booked.value.exact(),recorded.exact()).joinToString("\u0000")
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString(""){"%02x".format(it)}
    }.toSet()
}

internal data class DifferenceState(val observed:Set<String> = emptySet(),val notified:Set<String> = emptySet()) {
    fun pending(next:Set<String>)=(observed intersect next)-notified
    fun after(next:Set<String>,delivered:Boolean)=DifferenceState(next,
        (notified intersect next) + if(delivered) pending(next) else emptySet())
}

/** Independent installation and profile opt-in. Uses only newly accepted complete readings.
 * Never starts a bank request or changes ledger entries. */
internal object BalanceAlerts {
    private const val CHANNEL="balance_review"
    private const val NOTICE=23
    private fun prefs(context:Context)=context.getSharedPreferences("balance_options",Context.MODE_PRIVATE)
    fun threshold(context:Context,scope:String):BigDecimal? =
        prefs(context).getString("minimum.$scope",null)?.let(::decimal)

    fun configure(context:Context,scope:String,minimum:BigDecimal?) {
        require(minimum==null || minimum.signum()>=0)
        prefs(context).edit().putString("minimum.$scope",minimum?.exact())
            .remove("observed.$scope").remove("notified.$scope").apply()
        context.getSystemService(NotificationManager::class.java).cancel(scope,NOTICE)
    }

    fun accept(context:Context,profiles:ProfileStore,scope:String) {
        val minimum=threshold(context,scope) ?: return
        if(scope!=profiles.serviceScope()) return
        val prefs=prefs(context)
        val previous=DifferenceState(prefs.getStringSet("observed.$scope",null).orEmpty().toSet(),
            prefs.getStringSet("notified.$scope",null).orEmpty().toSet())
        val changes=profiles.ledger().differences(minimum)
        val sent=previous.pending(changes).isNotEmpty() && deliver(context,scope)
        val after=previous.after(changes,sent)
        prefs.edit().putStringSet("observed.$scope",after.observed).putStringSet("notified.$scope",after.notified).apply()
    }

    private fun deliver(context:Context,scope:String):Boolean {
        if(Build.VERSION.SDK_INT>=33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            !=PackageManager.PERMISSION_GRANTED) return false
        val manager=context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Balance checks",NotificationManager.IMPORTANCE_DEFAULT))
        if(!manager.areNotificationsEnabled() || manager.getNotificationChannel(CHANNEL).importance==NotificationManager.IMPORTANCE_NONE)
            return false
        val open=PendingIntent.getActivity(context,NOTICE,Intent(context,SoldiActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val notice=Notification.Builder(context,CHANNEL).setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Soldi").setContentText("Review linked accounts in Home banking.")
            .setVisibility(Notification.VISIBILITY_SECRET).setAutoCancel(true).setContentIntent(open).build()
        manager.notify(scope,NOTICE,notice)
        return true
    }
}
