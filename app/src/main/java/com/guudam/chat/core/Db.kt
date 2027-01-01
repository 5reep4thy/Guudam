package com.guudam.chat.core

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper

enum class Stage { INVITED, JOINING, GREETED, OPEN }  // the last two: keys agreed, and both sides sure of it

data class Chat(
    val id: Long, val role: Role, val stage: Stage, val name: String, val invite: String, val expires: Long,
    val safety: String, val verified: Boolean, val ttl: Int, val hue: Int?, val unread: Int,
    val last: String, val lastKind: Kind?, val lastMine: Boolean, val lastTime: Long,
)

enum class Kind { TEXT, PHOTO, NOTE }
enum class Sent { WAITING, ARRIVED, READ }

data class Message(
    val id: String, val chat: Long, val mine: Boolean, val kind: Kind, val text: String, val width: Int, val height: Int,
    val time: Long, val state: Sent, val ttl: Int, val expires: Long, val replyTo: String, val myReaction: String, val theirReaction: String,
)

/** Everything the app knows, in one database file. The app opens it with SQLCipher, which encrypts all of it. */
class Db(helper: SupportSQLiteOpenHelper) : AutoCloseable {
    private val helper = helper.also { it.setWriteAheadLoggingEnabled(false) }
    val sql: SupportSQLiteDatabase = helper.writableDatabase.also { db ->
        db.query("PRAGMA secure_delete = ON").use { it.moveToFirst() }  // overwrites what is deleted
    }

    fun <T> transaction(work: () -> T): T {
        sql.beginTransaction()
        try {
            return work().also { sql.setTransactionSuccessful() }
        } finally {
            sql.endTransaction()
        }
    }

    fun run(statement: String, vararg values: Any?) = sql.execSQL(statement, values)
    fun change(statement: String, vararg values: Any?): Int = sql.compileStatement(statement).use { s ->
        values.forEachIndexed { i, v ->
            when (v) {
                null -> s.bindNull(i + 1)
                is ByteArray -> s.bindBlob(i + 1, v)
                is Number -> s.bindLong(i + 1, v.toLong())
                else -> s.bindString(i + 1, v.toString())
            }
        }
        s.executeUpdateDelete()
    }
    // Blobs cannot be compared in a query's arguments, so those go by their hex text.
    fun <T> list(query: String, vararg values: Any?, read: (Cursor) -> T): List<T> =
        sql.query(query, values).use { c -> buildList { while (c.moveToNext()) add(read(c)) } }
    fun <T> one(query: String, vararg values: Any?, read: (Cursor) -> T): T? = list(query, *values, read = read).firstOrNull()

    fun setting(name: String): String? = one("SELECT value FROM setting WHERE name = ?", name) { it.getString(0) }
    fun set(name: String, value: String) = run("INSERT OR REPLACE INTO setting (name, value) VALUES (?, ?)", name, value)

    fun chats(only: Long? = null): List<Chat> = list(
        """SELECT c.id, c.role, c.stage, c.name, c.invite, c.expires, c.safety, c.verified, c.ttl, c.hue,
             (SELECT COUNT(*) FROM message WHERE chat = c.id AND mine = 0 AND state < 2 AND kind < 2),
             m.text, m.kind, m.mine, COALESCE(m.time, c.created)
           FROM chat c LEFT JOIN message m ON m.seq = (SELECT MAX(seq) FROM message WHERE chat = c.id)
           ${if (only == null) "" else "WHERE c.id = ${only.toLong()}"} ORDER BY COALESCE(m.time, c.created) DESC""",
    ) {
        Chat(it.getLong(0), Role.entries[it.getInt(1)], Stage.entries[it.getInt(2)], it.getString(3), it.getString(4), it.getLong(5),
            it.getString(6), it.getInt(7) == 1, it.getInt(8), if (it.isNull(9)) null else it.getInt(9), it.getInt(10),
            it.getString(11) ?: "", if (it.isNull(12)) null else Kind.entries[it.getInt(12)], it.getInt(13) == 1, it.getLong(14))
    }

    fun messages(chat: Long, limit: Int): List<Message> = list(
        "SELECT id, chat, mine, kind, text, width, height, time, state, ttl, expires, reply_to, my_reaction, their_reaction FROM message WHERE chat = ? ORDER BY seq DESC LIMIT ?",
        chat, limit, read = ::message)
    fun message(id: String): Message? = one(
        "SELECT id, chat, mine, kind, text, width, height, time, state, ttl, expires, reply_to, my_reaction, their_reaction FROM message WHERE id = ?",
        id, read = ::message)
    private fun message(c: Cursor) = Message(c.getString(0), c.getLong(1), c.getInt(2) == 1, Kind.entries[c.getInt(3)], c.getString(4), c.getInt(5), c.getInt(6),
        c.getLong(7), Sent.entries[c.getInt(8)], c.getInt(9), c.getLong(10), c.getString(11), c.getString(12), c.getString(13))

    override fun close() = helper.close()

    object Schema : SupportSQLiteOpenHelper.Callback(1) {
        override fun onConfigure(db: SupportSQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)
        override fun onCreate(db: SupportSQLiteDatabase) = listOf(
            "CREATE TABLE setting (name TEXT PRIMARY KEY, value TEXT NOT NULL)",
            // meeting: the invite's secret, until both sides have the keys. root: where all later addresses come from.
            """CREATE TABLE chat (id INTEGER PRIMARY KEY AUTOINCREMENT, role INTEGER NOT NULL, stage INTEGER NOT NULL, name TEXT NOT NULL DEFAULT '',
                named INTEGER NOT NULL DEFAULT 0, invite TEXT NOT NULL DEFAULT '', expires INTEGER NOT NULL DEFAULT 0, meeting BLOB, root BLOB, keys BLOB NOT NULL,
                safety TEXT NOT NULL DEFAULT '', verified INTEGER NOT NULL DEFAULT 0, ttl INTEGER NOT NULL DEFAULT 0, hue INTEGER, created INTEGER NOT NULL)""",
            """CREATE TABLE message (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE, chat INTEGER NOT NULL REFERENCES chat ON DELETE CASCADE,
                mine INTEGER NOT NULL, kind INTEGER NOT NULL, text TEXT NOT NULL, width INTEGER NOT NULL DEFAULT 0, height INTEGER NOT NULL DEFAULT 0,
                time INTEGER NOT NULL, state INTEGER NOT NULL DEFAULT 0, ttl INTEGER NOT NULL DEFAULT 0, expires INTEGER NOT NULL DEFAULT 0,
                reply_to TEXT NOT NULL DEFAULT '', my_reaction TEXT NOT NULL DEFAULT '', their_reaction TEXT NOT NULL DEFAULT '')""",
            "CREATE INDEX message_chat ON message (chat, seq)",
            "CREATE INDEX message_expires ON message (expires) WHERE expires > 0",
            "CREATE TABLE photo (message TEXT PRIMARY KEY REFERENCES message (id) ON DELETE CASCADE, jpeg BLOB NOT NULL)",
            // Parts that the other phone has not confirmed yet. They are encrypted anew each time they are
            // sent: Signal's ratchet moves on, and could not read an old packet again after a few turns.
            """CREATE TABLE outgoing (seq INTEGER PRIMARY KEY AUTOINCREMENT, chat INTEGER NOT NULL REFERENCES chat ON DELETE CASCADE,
                item TEXT NOT NULL, part INTEGER NOT NULL, parts INTEGER NOT NULL, bytes BLOB NOT NULL, UNIQUE (item, part))""",
            "CREATE INDEX outgoing_chat ON outgoing (chat, seq)",
            // What has arrived whole, so that it does not count again if its confirmation got lost.
            "CREATE TABLE done (chat INTEGER NOT NULL REFERENCES chat ON DELETE CASCADE, item TEXT NOT NULL, time INTEGER NOT NULL, PRIMARY KEY (chat, item))",
            // Parts of something that has not arrived whole.
            """CREATE TABLE incoming (chat INTEGER NOT NULL REFERENCES chat ON DELETE CASCADE, item TEXT NOT NULL, part INTEGER NOT NULL,
                parts INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY (chat, item, part))""",
        ).forEach(db::execSQL)
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        // The usual answer is to delete the file, which would silently lose every chat.
        override fun onCorruption(db: SupportSQLiteDatabase) = throw IllegalStateException("The database cannot be read.")
    }
}
