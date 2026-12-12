package com.jarvis.assistant

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Chat history, long-term facts and notes. All stored on the phone in SQLite. */
class Memory(ctx: Context) : SQLiteOpenHelper(ctx, "jarvis.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE msgs(id INTEGER PRIMARY KEY AUTOINCREMENT, role TEXT, content TEXT, ts INTEGER)")
        db.execSQL("CREATE TABLE facts(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT, ts INTEGER)")
        db.execSQL("CREATE TABLE notes(id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT, ts INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    private fun msgValues(role: String, content: String, ts: Long): ContentValues {
        val v = ContentValues()
        v.put("role", role)
        v.put("content", content)
        v.put("ts", ts)
        return v
    }

    private fun textValues(text: String): ContentValues {
        val v = ContentValues()
        v.put("text", text)
        v.put("ts", System.currentTimeMillis())
        return v
    }

    @Synchronized
    fun addPair(user: String, assistant: String) {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            db.insert("msgs", null, msgValues("user", user, now))
            db.insert("msgs", null, msgValues("assistant", assistant, now + 1))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Last n messages (oldest first), always starting with a user message. */
    @Synchronized
    fun recent(n: Int): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        readableDatabase.rawQuery(
            "SELECT role, content FROM msgs ORDER BY id DESC LIMIT ?", arrayOf(n.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(Pair(c.getString(0), c.getString(1)))
        }
        out.reverse()
        while (out.isNotEmpty() && out[0].first != "user") out.removeAt(0)
        return out
    }

    @Synchronized
    fun clearMessages() {
        writableDatabase.delete("msgs", null, null)
    }

    // ---- facts (long-term memory) and notes share the same shape ----

    private fun list(table: String): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        readableDatabase.rawQuery("SELECT id, text FROM $table ORDER BY id DESC", null).use { c ->
            while (c.moveToNext()) out.add(Pair(c.getLong(0), c.getString(1)))
        }
        return out
    }

    @Synchronized fun facts(): List<Pair<Long, String>> = list("facts")
    @Synchronized fun notes(): List<Pair<Long, String>> = list("notes")

    @Synchronized fun addFact(text: String) { writableDatabase.insert("facts", null, textValues(text)) }
    @Synchronized fun addNote(text: String) { writableDatabase.insert("notes", null, textValues(text)) }

    @Synchronized fun deleteFact(id: Long) { writableDatabase.delete("facts", "id=?", arrayOf(id.toString())) }
    @Synchronized fun deleteNote(id: Long) { writableDatabase.delete("notes", "id=?", arrayOf(id.toString())) }
}
