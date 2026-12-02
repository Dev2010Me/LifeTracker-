package com.caltracker.app

import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

const val TICK = 0
const val UNTICK = 1
const val OTHER = 2
val CLS = arrayOf("Tick", "Untick", "Other")
val TABLES = listOf("calendars", "trackers", "statuses", "records")
fun uid() = UUID.randomUUID().toString()
fun inRange(t: Tracker, d: String) = (t.startD.isEmpty() || d >= t.startD) && (t.endD.isEmpty() || d <= t.endD)

data class Cal(val id: String, var name: String, var accent: Int, var bg: Int, var bgImage: String, var bgAlpha: Int, var active: Boolean)
data class Tracker(val id: String, val calId: String, var name: String, var state: Int, var startD: String, var endD: String, var remind: Boolean, var rh: Int, var rm: Int, var quick: Boolean)
data class Status(val id: String, val trackerId: String, var name: String, var cls: Int, var color: Int)

class Cnt {
    var tick = 0; var un = 0; var other = 0; var nr = 0
    fun add(c: Int?) { when (c) { TICK -> tick++; UNTICK -> un++; OTHER -> other++; else -> nr++ } }
    val total get() = tick + un + other + nr
    val pct: Double? get() = if (tick + un == 0) null else tick * 100.0 / (tick + un)
    fun pctText() = pct?.let { String.format(java.util.Locale.US, "%.1f%%", it) } ?: "N/A (no Tick/Untick records)"
}

/** Returns null when the backup is valid, otherwise a human readable problem. */
fun validate(o: JSONObject): String? = try {
    if (o.optString("format") != "caltracker-backup") "this is not a Calendar Tracker backup"
    else if (o.optInt("version", 0) != 1) "unsupported backup version"
    else {
        var err: String? = null
        for (t in TABLES) if (o.optJSONArray(t) == null) err = "missing section '$t'"
        if (err == null) {
            val ids = HashSet<String>(); val a = o.getJSONArray("trackers")
            for (i in 0 until a.length()) ids.add(a.getJSONObject(i).getString("id"))
            val r = o.getJSONArray("records")
            for (i in 0 until r.length()) { val x = r.getJSONObject(i); LocalDate.parse(x.getString("date")); x.getString("statusId"); if (x.getString("trackerId") !in ids) err = "a record points to an unknown tracker" }
        }
        err
    }
} catch (e: Exception) { "file is corrupted (${e.message})" }

fun parseCsv(src: String): List<List<String>> {
    val s = src.removePrefix("\uFEFF"); val rows = ArrayList<List<String>>(); var row = ArrayList<String>(); val f = StringBuilder(); var q = false; var i = 0
    while (i < s.length) {
        val ch = s[i]
        if (q) { if (ch == '"') { if (i + 1 < s.length && s[i + 1] == '"') { f.append('"'); i++ } else q = false } else f.append(ch) }
        else when (ch) {
            '"' -> q = true
            ',' -> { row.add(f.toString()); f.clear() }
            '\n' -> { row.add(f.toString()); f.clear(); rows.add(row); row = ArrayList() }
            '\r' -> {}
            else -> f.append(ch)
        }
        i++
    }
    if (f.isNotEmpty() || row.isNotEmpty()) { row.add(f.toString()); rows.add(row) }
    return rows.filter { r -> r.any { it.isNotBlank() } }
}

class Db private constructor(private val ctx: Context) : SQLiteOpenHelper(ctx, "tracker.db", null, 1) {
    companion object {
        @Volatile private var inst: Db? = null
        fun get(c: Context): Db = inst ?: synchronized(this) { inst ?: Db(c.applicationContext).also { inst = it } }
    }

    override fun onCreate(d: SQLiteDatabase) {
        d.execSQL("CREATE TABLE calendars(id TEXT PRIMARY KEY,name TEXT,accent INT,bg INT,bgImage TEXT,bgAlpha INT,active INT,deleted INT DEFAULT 0)")
        d.execSQL("CREATE TABLE trackers(id TEXT PRIMARY KEY,calId TEXT,name TEXT,state INT,startD TEXT,endD TEXT,remind INT,rh INT,rm INT,quick INT,deleted INT DEFAULT 0)")
        d.execSQL("CREATE TABLE statuses(id TEXT PRIMARY KEY,trackerId TEXT,name TEXT,cls INT,color INT,deleted INT DEFAULT 0)")
        d.execSQL("CREATE TABLE records(trackerId TEXT,date TEXT,statusId TEXT,PRIMARY KEY(trackerId,date))")
    }
    override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) {}

    private fun changed() = Backup.schedule(ctx)
    private fun <T> q(sql: String, a: Array<String> = emptyArray(), f: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, a).use { c -> val l = ArrayList<T>(); while (c.moveToNext()) l.add(f(c)); l }
    private fun upsert(t: String, id: String, cv: ContentValues) {
        val w = writableDatabase
        if (w.update(t, cv, "id=?", arrayOf(id)) == 0) { cv.put("id", id); w.insert(t, null, cv) }
        changed()
    }
    private fun trk(c: Cursor) = Tracker(c.getString(0), c.getString(1), c.getString(2), c.getInt(3), c.getString(4) ?: "", c.getString(5) ?: "", c.getInt(6) == 1, c.getInt(7), c.getInt(8), c.getInt(9) == 1)
    private val TCOLS = "id,calId,name,state,startD,endD,remind,rh,rm,quick"
    private fun sts(c: Cursor) = Status(c.getString(0), c.getString(1), c.getString(2), c.getInt(3), c.getInt(4))

    // ---- reads
    fun cals() = q("SELECT id,name,accent,bg,bgImage,bgAlpha,active FROM calendars WHERE deleted=0 ORDER BY rowid") {
        Cal(it.getString(0), it.getString(1), it.getInt(2), it.getInt(3), it.getString(4) ?: "", it.getInt(5), it.getInt(6) == 1) }
    fun trackers(calId: String) = q("SELECT $TCOLS FROM trackers WHERE deleted=0 AND calId=? ORDER BY rowid", arrayOf(calId)) { trk(it) }
    fun tracker(id: String) = q("SELECT t.id,t.calId,t.name,t.state,t.startD,t.endD,t.remind,t.rh,t.rm,t.quick FROM trackers t JOIN calendars c ON c.id=t.calId WHERE t.id=? AND t.deleted=0 AND c.deleted=0 AND c.active=1", arrayOf(id)) { trk(it) }.firstOrNull()
    fun statuses(tid: String) = q("SELECT id,trackerId,name,cls,color FROM statuses WHERE trackerId=? AND deleted=0 ORDER BY rowid", arrayOf(tid)) { sts(it) }
    /** All statuses including deleted ones, so history keeps its names. */
    fun statusMap(tid: String): Map<String, Status> = q("SELECT id,trackerId,name,cls,color FROM statuses WHERE trackerId=?", arrayOf(tid)) { sts(it) }.associateBy { it.id }
    fun rec(tid: String, date: String): String? = q("SELECT statusId FROM records WHERE trackerId=? AND date=?", arrayOf(tid, date)) { it.getString(0) }.firstOrNull()
    fun recs(tid: String, from: String, to: String): Map<String, String> =
        q("SELECT date,statusId FROM records WHERE trackerId=? AND date BETWEEN ? AND ?", arrayOf(tid, from, to)) { it.getString(0) to it.getString(1) }.toMap()
    fun pendingToday(): List<Tracker> {
        val d = LocalDate.now().toString()
        return cals().filter { it.active }.flatMap { c -> trackers(c.id).filter { it.state == 0 && inRange(it, d) && rec(it.id, d) == null } }
    }

    // ---- writes
    fun setRec(tid: String, date: String, sid: String?) {
        val w = writableDatabase
        if (sid == null) w.delete("records", "trackerId=? AND date=?", arrayOf(tid, date))
        else w.insertWithOnConflict("records", null, ContentValues().apply { put("trackerId", tid); put("date", date); put("statusId", sid) }, SQLiteDatabase.CONFLICT_REPLACE)
        if (sid != null && date == LocalDate.now().toString()) (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(tid.hashCode())
        changed()
    }
    fun saveCal(c: Cal) = upsert("calendars", c.id, ContentValues().apply { put("name", c.name); put("accent", c.accent); put("bg", c.bg); put("bgImage", c.bgImage); put("bgAlpha", c.bgAlpha); put("active", if (c.active) 1 else 0) })
    fun deleteCal(id: String) { writableDatabase.execSQL("UPDATE calendars SET deleted=1 WHERE id=?", arrayOf(id)); changed() }
    fun saveTracker(t: Tracker) = upsert("trackers", t.id, ContentValues().apply { put("calId", t.calId); put("name", t.name); put("state", t.state); put("startD", t.startD); put("endD", t.endD); put("remind", if (t.remind) 1 else 0); put("rh", t.rh); put("rm", t.rm); put("quick", if (t.quick) 1 else 0) })
    fun deleteTracker(id: String) { writableDatabase.execSQL("UPDATE trackers SET deleted=1 WHERE id=?", arrayOf(id)); changed() }
    fun saveStatus(s: Status) = upsert("statuses", s.id, ContentValues().apply { put("trackerId", s.trackerId); put("name", s.name); put("cls", s.cls); put("color", s.color) })
    fun deleteStatus(id: String) { writableDatabase.execSQL("UPDATE statuses SET deleted=1 WHERE id=?", arrayOf(id)); changed() }
    fun addTemplate(tid: String, kind: Int) {
        val g = 0xFF2E9E5B.toInt(); val r = 0xFFD64545.toInt(); val grey = 0xFF8A94A6.toInt()
        val l = when (kind) {
            0 -> listOf(Triple("Present", TICK, g), Triple("Absent", UNTICK, r), Triple("Tuition", TICK, 0xFF3F7CD8.toInt()), Triple("No School", OTHER, grey), Triple("Holiday", OTHER, 0xFFF9A825.toInt()), Triple("Leave", OTHER, 0xFF7B1FA2.toInt()))
            1 -> listOf(Triple("Done", TICK, g), Triple("Missed", UNTICK, r), Triple("Rest day", OTHER, grey))
            else -> emptyList()
        }
        l.forEach { saveStatus(Status(uid(), tid, it.first, it.second, it.third)) }
    }

    // ---- export / import
    private fun cq(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
    fun csv(trackerId: String?): String {
        val sb = StringBuilder("calendar,tracker,date,status,classification\n")
        val sql = "SELECT c.name,t.name,r.date,COALESCE(s.name,''),s.cls FROM records r JOIN trackers t ON t.id=r.trackerId JOIN calendars c ON c.id=t.calId LEFT JOIN statuses s ON s.id=r.statusId WHERE t.deleted=0 AND c.deleted=0" +
            (if (trackerId != null) " AND t.id=?" else "") + " ORDER BY c.name,t.name,r.date"
        q(sql, if (trackerId != null) arrayOf(trackerId) else emptyArray()) {
            listOf(cq(it.getString(0)), cq(it.getString(1)), it.getString(2), cq(it.getString(3)), if (it.isNull(4)) "" else CLS[it.getInt(4)]).joinToString(",")
        }.forEach { sb.append(it).append('\n') }
        return sb.toString()
    }
    fun importCsv(text: String): String {
        val rows = parseCsv(text); require(rows.isNotEmpty()) { "empty file" }
        val h = rows[0].map { it.trim().lowercase() }
        val ci = h.indexOf("calendar"); val ti = h.indexOf("tracker"); val di = h.indexOf("date"); val si = h.indexOf("status"); val ki = h.indexOf("classification")
        require(ci >= 0 && ti >= 0 && di >= 0 && si >= 0) { "expected columns: calendar,tracker,date,status,classification" }
        val cals = cals(); var add = 0; var dup = 0; var bad = 0
        for (r in rows.drop(1)) {
            try {
                val cal = cals.first { it.name == r[ci].trim() }; val tr = trackers(cal.id).first { it.name == r[ti].trim() }
                val date = LocalDate.parse(r[di].trim()).toString(); val sn = r[si].trim()
                var st = statuses(tr.id).firstOrNull { it.name.equals(sn, true) }
                if (st == null) {
                    val k = if (ki >= 0) CLS.indexOfFirst { it.equals(r[ki].trim(), true) } else -1
                    if (k < 0) { bad++; continue }
                    st = Status(uid(), tr.id, sn, k, intArrayOf(0xFF2E9E5B.toInt(), 0xFFD64545.toInt(), 0xFF8A94A6.toInt())[k]); saveStatus(st)
                }
                if (rec(tr.id, date) != null) dup++ else { setRec(tr.id, date, st.id); add++ }
            } catch (e: Exception) { bad++ }
        }
        return "Imported $add record(s). Skipped $dup existing and $bad unmatched or invalid row(s). Existing records were not overwritten."
    }
    fun dump(): JSONObject {
        val o = JSONObject().put("format", "caltracker-backup").put("version", 1).put("created", LocalDateTime.now().toString())
        for (t in TABLES) {
            val arr = JSONArray()
            readableDatabase.rawQuery("SELECT * FROM $t", null).use { c ->
                while (c.moveToNext()) {
                    val r = JSONObject()
                    for (i in 0 until c.columnCount) r.put(c.getColumnName(i), when (c.getType(i)) { Cursor.FIELD_TYPE_INTEGER -> c.getLong(i); Cursor.FIELD_TYPE_NULL -> JSONObject.NULL; else -> c.getString(i) })
                    arr.put(r)
                }
            }
            o.put(t, arr)
        }
        val s = JSONObject()
        Prefs.get(ctx).all.forEach { (k, v) -> if (k != "folder" && k != "lastBackup" && v != null) s.put(k, v) }
        return o.put("settings", s)
    }
    fun restore(o: JSONObject, replace: Boolean): String {
        val w = writableDatabase; var add = 0; var dup = 0
        w.beginTransaction()
        try {
            if (replace) TABLES.reversed().forEach { w.delete(it, null, null) }
            for (t in TABLES) {
                val a = o.getJSONArray(t)
                for (i in 0 until a.length()) {
                    val r = a.getJSONObject(i); val cv = ContentValues()
                    r.keys().forEach { k -> when (val v = r.get(k)) { JSONObject.NULL -> cv.putNull(k); is Number -> cv.put(k, v.toLong()); else -> cv.put(k, v.toString()) } }
                    if (w.insertWithOnConflict(t, null, cv, SQLiteDatabase.CONFLICT_IGNORE) == -1L) dup++ else add++
                }
            }
            w.setTransactionSuccessful()
        } finally { w.endTransaction() }
        if (replace) o.optJSONObject("settings")?.let { s ->
            val e = Prefs.get(ctx).edit()
            s.keys().forEach { k -> when (val v = s.get(k)) { is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v); is String -> e.putString(k, v) } }
            e.apply()
        }
        changed()
        return "Imported $add new item(s). Skipped $dup that already existed."
    }
}
