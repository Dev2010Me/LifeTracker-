package com.caltracker.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executors

object Prefs { fun get(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE) }

object Notifs {
    const val CH = "reminders"
    private fun am(c: Context) = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private fun nm(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    fun channel(c: Context) { nm(c).createNotificationChannel(NotificationChannel(CH, "Reminders", NotificationManager.IMPORTANCE_DEFAULT)) }
    private fun pi(c: Context, id: String) = PendingIntent.getBroadcast(c, id.hashCode(), Intent(c, ReminderReceiver::class.java).putExtra("id", id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun schedule(c: Context, id: String, h: Int, m: Int) {
        val now = LocalDateTime.now(); var t = now.withHour(h).withMinute(m).withSecond(0).withNano(0)
        if (!t.isAfter(now)) t = t.plusDays(1)
        val ms = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(); val a = am(c)
        if (Build.VERSION.SDK_INT < 31 || a.canScheduleExactAlarms()) a.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi(c, id))
        else a.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, pi(c, id))
    }
    fun cancel(c: Context, id: String) = am(c).cancel(pi(c, id))
    fun update(c: Context, t: Tracker) { if (t.remind && t.state == 0) schedule(c, t.id, t.rh, t.rm) else cancel(c, t.id) }
    fun rescheduleAll(c: Context) {
        val db = Db.get(c)
        for (cal in db.cals().filter { it.active }) for (t in db.trackers(cal.id)) update(c, t)
        val p = Prefs.get(c)
        if (p.getBoolean("gRemind", false)) schedule(c, "global", p.getInt("gH", 20), p.getInt("gM", 0)) else cancel(c, "global")
    }
    @Suppress("DEPRECATION")
    fun post(c: Context, nid: Int, title: String, text: String, acts: List<Pair<String, PendingIntent>>) {
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(c, CH).setSmallIcon(R.drawable.ic_calendar).setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true)
        acts.forEach { b.addAction(0, it.first, it.second) }
        nm(c).notify(nid, b.build())
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getStringExtra("id") ?: return
        val db = Db.get(c); val today = LocalDate.now().toString(); val p = Prefs.get(c)
        if (id == "global") {
            if (!p.getBoolean("gRemind", false)) return
            Notifs.schedule(c, "global", p.getInt("gH", 20), p.getInt("gM", 0))
            val n = db.pendingToday()
            if (n.isNotEmpty()) Notifs.post(c, "global".hashCode(), "Daily check-in", "${n.size} tracker(s) not reported today: " + n.joinToString(", ") { it.name }, emptyList())
            return
        }
        val t = db.tracker(id) ?: return
        if (!t.remind) return
        Notifs.schedule(c, id, t.rh, t.rm)
        if (t.state != 0 || !inRange(t, today) || db.rec(id, today) != null) return // already reported: stay quiet
        val acts = if (t.quick) db.statuses(id).take(3).map { s ->
            s.name to PendingIntent.getBroadcast(c, (id + s.id).hashCode(), Intent(c, ActionReceiver::class.java).putExtra("t", id).putExtra("s", s.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        } else emptyList()
        Notifs.post(c, id.hashCode(), t.name, "Not reported yet today", acts)
    }
}

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val t = i.getStringExtra("t") ?: return; val s = i.getStringExtra("s") ?: return
        Db.get(c).setRec(t, LocalDate.now().toString(), s) // also dismisses the notification
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { Notifs.rescheduleAll(c) }
}

object Backup {
    private val h = Handler(Looper.getMainLooper())
    private val ex = Executors.newSingleThreadExecutor()
    fun schedule(c: Context) { val a = c.applicationContext; h.removeCallbacksAndMessages(null); h.postDelayed({ ex.execute { run(a) } }, 3000) }

    fun folder(c: Context): DocumentFile? {
        val s = Prefs.get(c).getString("folder", "") ?: ""
        if (s.isEmpty()) return null
        return try { DocumentFile.fromTreeUri(c, Uri.parse(s))?.takeIf { it.canWrite() } } catch (e: Exception) { null }
    }

    /** Writes a verified recovery copy. The previous valid copy is kept until the new one is verified. */
    fun run(c: Context): String {
        val p = Prefs.get(c); val stamp = LocalDateTime.now().toString().take(16).replace('T', ' ')
        return try {
            val json = Db.get(c).dump().toString()
            if (validate(JSONObject(json)) != null) error("self-check failed")
            val dir = File(c.filesDir, "recovery").apply { mkdirs() }
            val tmp = File(dir, "tmp.json"); tmp.writeText(json)
            if (validate(JSONObject(tmp.readText())) != null) error("verification failed")
            File(dir, "prev.json").delete(); File(dir, "latest.json").renameTo(File(dir, "prev.json")); tmp.renameTo(File(dir, "latest.json"))
            var where = "app storage"
            val f = folder(c)
            if (f != null) { try { writeSaf(c, f, json); where = "recovery folder + app storage" } catch (e: Exception) { where = "app storage only (folder error: ${e.message})" } }
            else if ((p.getString("folder", "") ?: "").isNotEmpty()) where = "app storage only (recovery folder not accessible)"
            p.edit().putString("lastBackup", "$stamp · $where").apply(); "Backup saved: $where"
        } catch (e: Exception) { p.edit().putString("lastBackup", "$stamp · FAILED: ${e.message}").apply(); "Backup failed: ${e.message}" }
    }

    private fun writeSaf(c: Context, d: DocumentFile, json: String) {
        d.findFile("recovery_tmp.json")?.delete()
        val tmp = d.createFile("application/json", "recovery_tmp.json") ?: error("cannot create file")
        c.contentResolver.openOutputStream(tmp.uri, "wt")!!.use { it.write(json.toByteArray()) }
        val back = c.contentResolver.openInputStream(tmp.uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
        if (validate(JSONObject(back)) != null) { tmp.delete(); error("verification failed") }
        d.findFile("recovery_prev.json")?.delete()
        d.findFile("recovery_latest.json")?.renameTo("recovery_prev.json")
        tmp.renameTo("recovery_latest.json")
    }

    fun recoveryFiles(c: Context): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>(); val f = folder(c)
        for (n in listOf("latest", "prev")) {
            try { f?.findFile("recovery_$n.json")?.let { d -> out.add("Recovery folder · $n" to c.contentResolver.openInputStream(d.uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }) } } catch (e: Exception) {}
            val lf = File(c.filesDir, "recovery/$n.json"); if (lf.exists()) out.add("App storage · $n" to lf.readText())
        }
        return out
    }
}
