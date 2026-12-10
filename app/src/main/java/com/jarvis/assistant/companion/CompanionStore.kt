package com.jarvis.assistant.companion

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Private local store for the personal-companion features. */
class CompanionStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext, "jarvis_companion.db", null, 1,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE task (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE journal (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, created INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE ledger (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, cents INTEGER NOT NULL, category TEXT, note TEXT, created INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE list_item (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 has no migrations yet. Keep existing companion data intact.
    }

    fun addTask(text: String): Boolean = insert("task", ContentValues().apply {
        put("text", text.trim()); put("created", System.currentTimeMillis())
    }) >= 0

    fun listTasks(): List<String> = readableDatabase.rawQuery(
        "SELECT text FROM task WHERE done = 0 ORDER BY id", null,
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    fun completeTask(text: String): Boolean = writableDatabase.update(
        "task", ContentValues().apply { put("done", 1) },
        "done = 0 AND lower(text) LIKE ?", arrayOf("%${text.trim().lowercase()}%"),
    ) > 0

    fun addJournal(text: String): Boolean = insert("journal", ContentValues().apply {
        put("text", text.trim()); put("created", System.currentTimeMillis())
    }) >= 0

    fun latestJournal(): String? = readableDatabase.rawQuery(
        "SELECT text FROM journal ORDER BY id DESC LIMIT 1", null,
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    fun addLedger(kind: String, cents: Long, category: String, note: String): Boolean = insert(
        "ledger", ContentValues().apply {
            put("kind", kind); put("cents", cents); put("category", category); put("note", note)
            put("created", System.currentTimeMillis())
        },
    ) >= 0

    fun ledgerTotal(kind: String): Long = readableDatabase.rawQuery(
        "SELECT COALESCE(SUM(cents), 0) FROM ledger WHERE kind = ?", arrayOf(kind),
    ).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    fun addListItem(text: String): Boolean = insert("list_item", ContentValues().apply {
        put("text", text.trim()); put("created", System.currentTimeMillis())
    }) >= 0

    fun listItems(): List<String> = readableDatabase.rawQuery(
        "SELECT text FROM list_item WHERE done = 0 ORDER BY id", null,
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    fun checkListItem(text: String): Boolean = writableDatabase.update(
        "list_item", ContentValues().apply { put("done", 1) },
        "done = 0 AND lower(text) LIKE ?", arrayOf("%${text.trim().lowercase()}%"),
    ) > 0

    private fun insert(table: String, values: ContentValues): Long = writableDatabase.insert(table, null, values)
}
