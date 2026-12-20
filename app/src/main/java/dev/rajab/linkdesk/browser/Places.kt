package dev.rajab.linkdesk.browser

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * The bookmarks and the history, in a small SQLite database. Every read and write runs in order
 * on one background thread; answers come back on the main thread. History older than
 * [KEEP_DAYS] days, or beyond [MAX_VISITS] visits, is dropped.
 */
class Places(context: Context) {
    /** A bookmark as stored, with its [id]. */
    data class Bookmark(val id: Long, val url: String, val title: String, val folder: String, val added: Long)

    private val helper = Helper(context.applicationContext)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "places").apply { priority = Thread.MIN_PRIORITY } }
    private val main = Handler(Looper.getMainLooper())

    private val _bookmarksChanged = MutableStateFlow(0)

    /** Changes whenever bookmarks are added, edited or removed, e.g. to update the star. */
    val bookmarksChanged: StateFlow<Int> = _bookmarksChanged.asStateFlow()

    init {
        run { db -> prune(db) }
    }

    // History.

    /** Records a visit to [url] now. */
    fun recordVisit(url: String) {
        val now = System.currentTimeMillis()
        run { db ->
            db.insert("visits", null, ContentValues().apply {
                put("url", url)
                put("time", now)
            })
            db.execSQL("INSERT OR IGNORE INTO pages (url) VALUES (?)", arrayOf(url))
            db.execSQL("UPDATE pages SET visits = visits + 1, last_visit = ? WHERE url = ?", arrayOf<Any>(now, url))
            updateFrecency(db, url, now)
        }
    }

    fun setTitle(url: String, title: String) {
        if (title.isBlank()) return
        run { db -> db.execSQL("UPDATE pages SET title = ? WHERE url = ?", arrayOf(title, url)) }
    }

    /** Which of [urls] were visited, for :visited link colours. */
    fun visited(urls: List<String>, answer: (BooleanArray) -> Unit) = query(answer, BooleanArray(urls.size)) { db ->
        val known = HashSet<String>()
        urls.distinct().chunked(SQL_VARIABLES).forEach { chunk ->
            db.rawQuery("SELECT url FROM pages WHERE visits > 0 AND url IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) known += cursor.getString(0)
            }
        }
        BooleanArray(urls.size) { urls[it] in known }
    }

    /** A page of the history: its entries, and where the next, older page starts if there is one. */
    data class HistoryPage(val items: List<HistoryItem>, val next: HistoryCursor?)

    /**
     * History entries matching [search], from the visits older than [before] (none: the newest),
     * at most [limit] visits, newest first.
     */
    fun history(search: String, before: HistoryCursor?, limit: Int, answer: (HistoryPage) -> Unit) =
        query(answer, HistoryPage(emptyList(), null)) { db ->
            val words = search.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val where = StringBuilder(if (before == null) "1" else "(v.time < ? OR (v.time = ? AND v.id < ?))")
            val args = mutableListOf<String>()
            if (before != null) args += listOf(before.time.toString(), before.time.toString(), before.id.toString())
            for (word in words) {
                where.append(" AND (lower(v.url) LIKE ? ESCAPE '\\' OR lower(p.title) LIKE ? ESCAPE '\\')")
                args += like(word)
                args += like(word)
            }
            val visits = mutableListOf<HistoryVisit>()
            db.rawQuery(
                "SELECT v.id, v.url, coalesce(p.title, ''), v.time FROM visits v LEFT JOIN pages p ON p.url = v.url WHERE $where ORDER BY v.time DESC, v.id DESC LIMIT ${limit + 1}",
                args.toTypedArray(),
            ).use { cursor ->
                while (cursor.moveToNext()) visits += HistoryVisit(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getLong(3))
            }
            val page = visits.take(limit)
            HistoryPage(
                HistoryDays.group(page.map { Triple(it.url, it.title, it.time) }, ZoneId.systemDefault()),
                HistoryDays.nextCursor(page, more = visits.size > limit),
            )
        }

    /** Removes [url] from the history (every visit). */
    fun deleteHistory(url: String, done: () -> Unit) = write(done) { db ->
        db.delete("visits", "url = ?", arrayOf(url))
        db.execSQL("UPDATE pages SET visits = 0, frecency = 0 WHERE url = ?", arrayOf(url))
        dropUnused(db)
    }

    /** Removes the visits since [since] (ms); 0 removes them all. */
    fun clearHistory(since: Long, done: () -> Unit) = write(done) { db ->
        db.delete("visits", "time >= ?", arrayOf(since.toString()))
        recount(db)
    }

    // Suggestions and the home page.

    /** Address bar suggestions for [text]. */
    fun suggest(text: String, answer: (List<PlaceEntry>) -> Unit) = query(answer, emptyList()) { db ->
        val word = text.trim().lowercase().split(Regex("\\s+")).maxByOrNull { it.length }.orEmpty()
        if (word.isEmpty()) return@query emptyList()
        val candidates = mutableListOf<PlaceEntry>()
        db.rawQuery(
            "SELECT url, title, frecency FROM pages WHERE visits > 0 AND (lower(url) LIKE ? ESCAPE '\\' OR lower(title) LIKE ? ESCAPE '\\') ORDER BY frecency DESC LIMIT 200",
            arrayOf(like(word), like(word)),
        ).use { cursor ->
            while (cursor.moveToNext()) candidates += PlaceEntry(cursor.getString(0), cursor.getString(1), cursor.getInt(2))
        }
        db.rawQuery(
            "SELECT url, title FROM bookmarks WHERE lower(url) LIKE ? ESCAPE '\\' OR lower(title) LIKE ? ESCAPE '\\' LIMIT 200",
            arrayOf(like(word), like(word)),
        ).use { cursor ->
            while (cursor.moveToNext()) candidates += PlaceEntry(cursor.getString(0), cursor.getString(1), 0, bookmarked = true)
        }
        Suggestions.rank(text, candidates)
    }

    /** The home page's most visited sites and newest bookmarks. */
    fun home(answer: (List<PlaceEntry>, List<Bookmark>) -> Unit) {
        query({ (top, recent) -> answer(top, recent) }, emptyList<PlaceEntry>() to emptyList<Bookmark>()) { db ->
            val pages = mutableListOf<PlaceEntry>()
            db.rawQuery("SELECT url, title, frecency FROM pages WHERE frecency > 0 ORDER BY frecency DESC LIMIT 100", null).use { cursor ->
                while (cursor.moveToNext()) pages += PlaceEntry(cursor.getString(0), cursor.getString(1), cursor.getInt(2))
            }
            TopSites.pick(pages) to bookmarks(db, "", "added DESC", TopSites.LIMIT)
        }
    }

    // Bookmarks.

    fun isBookmarked(url: String, answer: (Boolean) -> Unit) = query(answer, false) { db ->
        db.rawQuery("SELECT 1 FROM bookmarks WHERE url = ? LIMIT 1", arrayOf(url)).use { it.moveToFirst() }
    }

    /** Bookmarks [url] as [title], or removes its bookmarks if it has any; answers whether it is bookmarked now. */
    fun toggleBookmark(url: String, title: String, answer: (Boolean) -> Unit) = query(answer, false) { db ->
        val removed = db.delete("bookmarks", "url = ?", arrayOf(url))
        if (removed == 0) insertBookmark(db, BookmarkEntry(url, title.ifBlank { url }, "", System.currentTimeMillis()))
        updateFrecency(db, url, System.currentTimeMillis())
        changed()
        removed == 0
    }

    fun bookmarks(search: String, answer: (List<Bookmark>) -> Unit) = query(answer, emptyList()) { db ->
        bookmarks(db, search, "folder COLLATE NOCASE, title COLLATE NOCASE", Int.MAX_VALUE)
    }

    fun updateBookmark(id: Long, url: String, title: String, folder: String, done: () -> Unit) = write(done) { db ->
        db.update("bookmarks", ContentValues().apply {
            put("url", url)
            put("title", title.ifBlank { url })
            put("folder", folder.trim())
        }, "id = ?", arrayOf(id.toString()))
        changed()
    }

    fun deleteBookmark(id: Long, done: () -> Unit) = write(done) { db ->
        db.delete("bookmarks", "id = ?", arrayOf(id.toString()))
        changed()
    }

    /** Adds [entries], skipping those already bookmarked in the same folder; answers how many were added. */
    fun importBookmarks(entries: List<BookmarkEntry>, answer: (Int) -> Unit) = query(answer, 0) { db ->
        var added = 0
        db.beginTransaction()
        try {
            for (entry in entries) {
                val exists = db.rawQuery("SELECT 1 FROM bookmarks WHERE url = ? AND folder = ? LIMIT 1", arrayOf(entry.url, entry.folder)).use { it.moveToFirst() }
                if (exists) continue
                insertBookmark(db, entry.copy(added = entry.added.takeIf { it > 0 } ?: System.currentTimeMillis()))
                added++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (added > 0) changed()
        added
    }

    fun allBookmarks(answer: (List<BookmarkEntry>) -> Unit) = query(answer, emptyList()) { db ->
        bookmarks(db, "", "folder COLLATE NOCASE, added", Int.MAX_VALUE).map { BookmarkEntry(it.url, it.title, it.folder, it.added) }
    }

    // Storage.

    private fun insertBookmark(db: SQLiteDatabase, entry: BookmarkEntry) {
        db.insert("bookmarks", null, ContentValues().apply {
            put("url", entry.url)
            put("title", entry.title)
            put("folder", entry.folder)
            put("added", entry.added)
        })
    }

    private fun bookmarks(db: SQLiteDatabase, search: String, order: String, limit: Int): List<Bookmark> {
        val words = search.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val where = words.joinToString(" AND ") { "(lower(url) LIKE ? ESCAPE '\\' OR lower(title) LIKE ? ESCAPE '\\' OR lower(folder) LIKE ? ESCAPE '\\')" }
        val args = words.flatMap { listOf(like(it), like(it), like(it)) }
        val result = mutableListOf<Bookmark>()
        db.rawQuery(
            "SELECT id, url, title, folder, added FROM bookmarks ${if (where.isEmpty()) "" else "WHERE $where"} ORDER BY $order LIMIT $limit",
            args.toTypedArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) result += Bookmark(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getLong(4))
        }
        return result
    }

    private fun updateFrecency(db: SQLiteDatabase, url: String, now: Long) {
        val recent = mutableListOf<Long>()
        db.rawQuery("SELECT time FROM visits WHERE url = ? ORDER BY time DESC LIMIT ${Frecency.SAMPLE}", arrayOf(url)).use { cursor ->
            while (cursor.moveToNext()) recent += cursor.getLong(0)
        }
        val total = db.rawQuery("SELECT visits FROM pages WHERE url = ?", arrayOf(url)).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        val bookmarked = db.rawQuery("SELECT 1 FROM bookmarks WHERE url = ? LIMIT 1", arrayOf(url)).use { it.moveToFirst() }
        db.execSQL("UPDATE pages SET frecency = ? WHERE url = ?", arrayOf<Any>(Frecency.score(recent, total, now, bookmarked), url))
    }

    // Drops old history, then works out every page's counts and frecency again, as they fade with time.
    private fun prune(db: SQLiteDatabase) {
        val now = System.currentTimeMillis()
        db.delete("visits", "time < ?", arrayOf((now - KEEP_DAYS * DAY_MS).toString()))
        db.execSQL("DELETE FROM visits WHERE id NOT IN (SELECT id FROM visits ORDER BY time DESC LIMIT $MAX_VISITS)")
        recount(db)
    }

    private fun recount(db: SQLiteDatabase) {
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            db.execSQL("UPDATE pages SET visits = (SELECT count(*) FROM visits v WHERE v.url = pages.url), last_visit = coalesce((SELECT max(time) FROM visits v WHERE v.url = pages.url), 0)")
            dropUnused(db)
            val urls = mutableListOf<String>()
            db.rawQuery("SELECT url FROM pages", null).use { cursor -> while (cursor.moveToNext()) urls += cursor.getString(0) }
            urls.forEach { updateFrecency(db, it, now) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // Pages kept only for their title once neither visited nor bookmarked.
    private fun dropUnused(db: SQLiteDatabase) {
        db.execSQL("DELETE FROM pages WHERE visits = 0 AND url NOT IN (SELECT url FROM bookmarks)")
    }

    private fun changed() = main.post { _bookmarksChanged.value++ }

    private fun like(word: String) = "%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

    private fun run(work: (SQLiteDatabase) -> Unit) = worker.execute {
        try {
            work(helper.writableDatabase)
        } catch (e: Exception) {
            Log.w(TAG, "Places update failed", e)
        }
    }

    private fun write(done: () -> Unit, work: (SQLiteDatabase) -> Unit) = query({ done() }, Unit, work)

    private fun <T> query(answer: (T) -> Unit, fallback: T, work: (SQLiteDatabase) -> T) = worker.execute {
        val result = try {
            work(helper.writableDatabase)
        } catch (e: Exception) {
            Log.w(TAG, "Places query failed", e)
            fallback
        }
        main.post { answer(result) }
    }

    private class Helper(context: Context) : SQLiteOpenHelper(context, "places.db", null, 1) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.enableWriteAheadLogging()
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE pages (url TEXT PRIMARY KEY, title TEXT NOT NULL DEFAULT '', visits INTEGER NOT NULL DEFAULT 0, last_visit INTEGER NOT NULL DEFAULT 0, frecency INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE INDEX pages_frecency ON pages (frecency)")
            db.execSQL("CREATE TABLE visits (id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT NOT NULL, time INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX visits_time ON visits (time)")
            db.execSQL("CREATE INDEX visits_url ON visits (url)")
            db.execSQL("CREATE TABLE bookmarks (id INTEGER PRIMARY KEY AUTOINCREMENT, url TEXT NOT NULL, title TEXT NOT NULL, folder TEXT NOT NULL DEFAULT '', added INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX bookmarks_url ON bookmarks (url)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private companion object {
        const val TAG = "Places"
        const val KEEP_DAYS = 90
        const val MAX_VISITS = 100_000
        const val DAY_MS = 24 * 60 * 60 * 1000L

        // SQLite's limit on ? in one statement is 999 on older Android versions.
        const val SQL_VARIABLES = 500
    }
}
