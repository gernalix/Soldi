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
import androidx.work.*
import com.gernalix.common.settings.SettingsApplication
import com.gernalix.common.storage.EpochMillis
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** Opt-ins belong to this installation and service scope. Replacements never inherit them. */
internal object ReminderOptions {
    private const val WORK="soldi-payment-check"
    private fun prefs(context:Context)=context.getSharedPreferences("payment_options",Context.MODE_PRIVATE)
    fun read(context:Context,key:String,scope:String) = prefs(context).getBoolean("$key.$scope",false)
    fun set(context:Context,key:String,scope:String,value:Boolean) {
        prefs(context).edit().putBoolean("$key.$scope",value).apply()
        val manager=WorkManager.getInstance(context)
        if(prefs(context).all.values.any { it==true }) {
            manager.enqueueUniquePeriodicWork(WORK,ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ReminderWorker>(15, TimeUnit.MINUTES).build())
        } else manager.cancelUniqueWork(WORK)
    }
    fun allowed(c:Context) = Build.VERSION.SDK_INT<33 ||
        c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED
}

internal data class Reminder(val key:String,val atMs:Long,val label:String,val route:Route)
internal fun Ledger.reminders(day:LocalDate):List<Reminder> = buildList {
    posted.forEach{ e->e.reminderMs?.let { add(Reminder("entry."+e.id,it,e.label,Route(Page.PAYMENT,e.id))) } }
    due(day.minusDays(1),day.plusDays(365)).forEach { item->
        item.rule.reminderDays?.let { days->
            add(Reminder("rule."+item.rule.id+"."+item.date,item.date.minusDays(days.toLong()).midnight(),
                item.rule.title,Route(Page.OCCURRENCE,due=item)))
        }
    }
    subscriptions.filter { it.confirmed && it.status.uppercase() in setOf("ACTIVE","SUBSCRIPTION_STATE_ACTIVE") }
        .forEach { item->item.renewalMs?.let {
            add(Reminder("renewal."+item.id,it,item.title,Route(Page.SUBSCRIPTION,item.id)))
        } }
}.sortedBy { it.atMs }

class ReminderWorker(context:Context,params:WorkerParameters):Worker(context,params) {
    override fun doWork():Result {
        val app=applicationContext as SettingsApplication
        val profiles=app.backups.profiles
        return try {
            synchronized(profiles) {
                val scope=profiles.serviceScope()
                val notify=ReminderOptions.read(app,"remind",scope)
                val post=ReminderOptions.read(app,"post",scope)
                if(!notify && !post) return Result.success()
                val now=EpochMillis.now()
                val today=now.local().toLocalDate()
                val d=profiles.ledger()
                val auto=if(post) d.due(today.minusDays(30),today).filter {
                    it.date.midnight()>=app.getSharedPreferences("payment_options",Context.MODE_PRIVATE)
                        .getLong("startMs.$scope",Long.MAX_VALUE)
                } else emptyList()
                val alerts=if(notify && ReminderOptions.allowed(app)) {
                    val sent=profiles.read(d.profile){rows("SELECT reminder_key,due_at_ms FROM payment_reminders"){str(0) to getLong(1)}.toMap()}
                    d.reminders(today).filter{it.atMs in (now-DAY_MS)..now && sent[it.key]!=it.atMs}
                } else emptyList()
                if(auto.isNotEmpty() || alerts.isNotEmpty()) {
                    profiles.edit(d,"Checked scheduled payments") {
                        auto.forEach { post(it) }
                        alerts.forEach { db.updateSql("INSERT OR REPLACE INTO payment_reminders VALUES (?,?,?)",it.key,it.atMs,now) }
                    }
                }
                if(alerts.isNotEmpty()) notifyUser(app)
            }
            Result.success()
        } catch (_:Exception){Result.failure()}
    }

    private fun notifyUser(context:Context) {
        val channel="scheduled_payments"
        val manager=context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel,"Payment reminders",NotificationManager.IMPORTANCE_DEFAULT))
        val open=PendingIntent.getActivity(context,9,Intent(context,SoldiActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val message=Notification.Builder(context,channel).setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("Soldi").setContentText("Review your scheduled payments.")
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build()
        if(Build.VERSION.SDK_INT<33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)
            manager.notify(8,message)
    }
}
