package com.guudam.chat.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.ByteString
import okio.ByteString.Companion.toByteString

/**
 * Runs the chats. A message goes straight from this phone to the other one: the relay passes on
 * what it gets, but keeps nothing. So until the other phone has confirmed it, a message waits
 * here, and is sent again whenever the other phone may be back.
 *
 * Every try is encrypted anew, and the other phone knows by its number what it already has.
 * Keys and messages are always stored together, in one transaction, before anything is confirmed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Engine(private val db: Db, private val arrived: (chat: Long) -> Unit = {}, private val clock: () -> Long = System::currentTimeMillis) : Relay.Events {
    private val worker = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + worker)
    private val relay = Relay(this)
    val link get() = relay.link
    private val changes = MutableStateFlow(0L)
    private fun changed() = changes.update { it + 1 }
    /** Chats whose phone was not there when something was last sent to it. */
    val away = MutableStateFlow(emptySet<Long>())

    private var wanted = false
    private var retryAt = 0L
    private var failures = 0
    private var coverAt = 0L
    private var cleaned = 0L
    private val peers = HashMap<Long, Peer>()
    private val listening = HashMap<ByteString, Listening>()
    private val tags = HashMap<Int, Passing>()
    private val asked = HashMap<Long, Long>()
    private var nextTag = 0

    private class Listening(val chat: Long, val meeting: Boolean)
    private class Passing(val chat: Long, val seq: Long?)
    private class Peer {
        val sent = HashMap<Long, Long>()  // when each waiting part was last sent
        var away = false; var tries = 0; var probeAt = 0L
        val got = ArrayList<kotlin.Pair<String, Int>>()
    }
    private fun peer(chat: Long) = peers.getOrPut(chat) { Peer() }

    init {
        scope.launch {
            while (true) {
                runCatching { tick() }.onFailure(::report)
                delay(if (wanted) 1000 else 5000)
            }
        }
    }

    // What the screens show.

    private fun <T> watch(read: () -> T): Flow<T> = changes.map { read() }.distinctUntilChanged().flowOn(worker)
    fun chats() = watch { db.chats() }
    fun chat(id: Long) = watch { db.chats(id).firstOrNull() }
    fun messages(chat: Long, limit: Int) = watch { db.messages(chat, limit) }
    fun setting(name: String) = watch { db.setting(name) }
    suspend fun photo(message: String): ByteArray? = withContext(worker) { db.one("SELECT jpeg FROM photo WHERE message = ?", message) { it.getBlob(0) } }
    suspend fun set(name: String, value: String) = act { db.set(name, value) }
    suspend fun server(): Server? = withContext(worker) { currentServer() }
    private fun currentServer() = Server.of(db.setting("server") ?: "", db.setting("server key") ?: "")
    suspend fun setServer(server: Server) = act {
        db.set("server", server.url); db.set("server key", server.key)
        reconnect()
    }

    private suspend fun <T> act(work: () -> T): T = withContext(worker) { db.transaction(work).also { changed() } }

    // Connecting.

    /** Whether to be reachable: while the app is open, or always if the person wants that. */
    fun run(on: Boolean) { scope.launch { if (wanted != on) { wanted = on; if (on) reconnect() else relay.disconnect().also { forgetLink() } } } }
    /** The network changed, or a setting did. */
    fun refresh() { scope.launch { if (wanted) reconnect() } }

    private fun reconnect() {
        forgetLink()
        failures = 0
        retryAt = 0
        connect()
    }
    private fun connect() {
        retryAt = Long.MAX_VALUE
        if (wanted) currentServer()?.let { relay.connect(it, db.setting("tor") == "on") }
    }
    private fun forgetLink() {
        listening.clear(); tags.clear()
        peers.values.forEach { it.sent.clear(); it.got.clear() }
    }

    override fun connected() { work {
        failures = 0
        listen()
        // Lets the others know that what waits for this phone can come now.
        for (chat in db.chats()) if (chat.stage >= Stage.GREETED) send(chat.id, Packet.Kind.AWAKE)
        for (chat in db.chats()) { peer(chat.id).probeAt = 0; flush(chat.id) }
    } }
    override fun disconnected() { work {
        forgetLink()
        retryAt = clock() + minOf(60_000L, 1000L shl minOf(failures++, 6)) + random.nextInt(1000)
    } }
    override fun packet(address: ByteString, packet: ByteArray) { work { receive(address, packet) } }
    override fun answer(tag: Int, passed: Boolean) { work {
        val sent = tags.remove(tag) ?: return@work
        val peer = peer(sent.chat)
        if (passed) {
            val back = peer.away
            here(sent.chat)
            if (back) flush(sent.chat)
        } else if (sent.seq != null) {
            peer.sent.remove(sent.seq)
            if (!peer.away || sent.seq == PROBE) peer.probeAt = clock() + minOf(60_000L, 4000L shl minOf(peer.tries++, 4))
            peer.away = true
            away.update { it + sent.chat }
        }
    } }

    private fun here(chat: Long) {
        peer(chat).run { away = false; tries = 0; probeAt = 0 }
        away.update { it - chat }
    }

    private fun work(run: () -> Unit) { scope.launch { runCatching(run).onFailure(::report) } }
    // Never says what was being sent or to whom. The phone's log can be read with a cable.
    private fun report(problem: Throwable) { android.util.Log.w("Guudam", "Problem: ${problem.javaClass.simpleName}") }

    private fun tick() {
        val now = clock()
        if (wanted && relay.link.value != Link.ON && now >= retryAt) connect()
        expire(now)
        if (relay.link.value != Link.ON) return
        listen()
        for ((id, created) in db.list("SELECT id, created FROM chat WHERE stage = ${Stage.JOINING.ordinal}") { it.getLong(0) to it.getLong(1) }) {
            if (now < (asked[id] ?: 0)) continue
            asked[id] = now + if (now - created < 300_000) 2_000 else 20_000
            send(id, Packet.Kind.ASK)
        }
        db.list("SELECT DISTINCT chat FROM outgoing") { it.getLong(0) }.forEach(::flush)
        if (db.setting("cover") == "on" && now >= coverAt) {
            // Packets with nothing in them, at random moments, so that the relay cannot tell when someone writes.
            if (coverAt != 0L) db.chats().filter { it.stage >= Stage.GREETED }.forEach { send(it.id, Packet.Kind.NOTHING) }
            coverAt = now + 5_000 + random.nextInt(40_000)
        }
    }

    private fun listen() {
        val now = clock()
        val want = HashMap<ByteString, Listening>()
        for (row in routes()) {
            row.meeting?.let { secret -> Route(secret, true).listening(row.role, now).forEach { want[it.toByteString()] = Listening(row.chat, true) } }
            row.root?.let { secret -> Route(secret).listening(row.role, now).forEach { want[it.toByteString()] = Listening(row.chat, false) } }
        }
        (listening.keys - want.keys).forEach { relay.ignore(it.toByteArray()); listening.remove(it) }
        want.forEach { (address, for_) -> if (address !in listening && relay.listen(address.toByteArray())) listening[address] = for_ }
    }

    private class Row(val chat: Long, val role: Role, val stage: Stage, val meeting: ByteArray?, val root: ByteArray?)
    private fun routes(only: Long? = null) = db.list("SELECT id, role, stage, meeting, root FROM chat" + if (only == null) "" else " WHERE id = $only") {
        Row(it.getLong(0), Role.entries[it.getInt(1)], Stage.entries[it.getInt(2)], it.getBlob(3), it.getBlob(4))
    }

    private fun send(chat: Long, kind: Packet.Kind, body: ByteArray = ByteArray(0), seq: Long? = null) {
        val row = routes(chat).firstOrNull() ?: return
        val meeting = kind == Packet.Kind.ASK || kind == Packet.Kind.KEYS || kind == Packet.Kind.SIGNAL_FIRST
        val route = Route((if (meeting) row.meeting else row.root) ?: return, meeting)
        val to = row.role.other
        val address = route.address(to, if (meeting) 0 else clock() / Route.HOUR)
        val tag = nextTag++
        if (relay.pass(tag, address, Packet.seal(route.key(to), address, kind, body))) tags[tag] = Passing(chat, seq)
    }

    /** Sends what waits for this chat, a few packets at a time. */
    private fun flush(chat: Long) {
        if (relay.link.value != Link.ON) return
        val peer = peer(chat)
        val now = clock()
        if (peer.away) {
            // An empty packet is enough to find out whether the other phone is back.
            if (now >= peer.probeAt) { peer.probeAt = now + RESEND; send(chat, Packet.Kind.NOTHING, seq = PROBE) }
            return
        }
        val due = db.list("SELECT seq, item, part, parts, bytes FROM outgoing WHERE chat = ? ORDER BY seq LIMIT $WINDOW", chat) {
            it.getLong(0) to Letter.Part(it.getString(1), it.getInt(2), it.getInt(3), it.getBlob(4))
        }.filter { (seq) -> now - (peer.sent[seq] ?: 0) >= RESEND }
        if (due.isEmpty()) return
        val row = routes(chat).first()
        val sealed = db.transaction { withKeys(row) { pair -> due.map { (seq, part) -> seq to pair.encrypt(part.encode()) } } }
        for ((seq, message) in sealed) {
            check(!message.first) { "not ready" }
            peer.sent[seq] = now
            send(chat, Packet.Kind.SIGNAL, message.bytes, seq)
        }
    }

    // Receiving.

    private fun receive(address: ByteString, packet: ByteArray) {
        val from = listening[address] ?: return
        val row = routes(from.chat).firstOrNull() ?: return
        val secret = (if (from.meeting) row.meeting else row.root) ?: return
        val opened = Packet.open(Route(secret, from.meeting).key(row.role), address.toByteArray(), packet) ?: return
        val peer = peer(row.chat)
        here(row.chat)
        when (opened.kind) {
            Packet.Kind.NOTHING -> return
            Packet.Kind.AWAKE -> peer.sent.clear()
            Packet.Kind.ASK -> if (row.stage == Stage.INVITED) {
                val keys = db.transaction { withKeys(row) { it.publicKeys(clock()) } }
                send(row.chat, Packet.Kind.KEYS, keys)
            }
            Packet.Kind.KEYS -> if (row.stage == Stage.JOINING) greet(row, opened.body)
            Packet.Kind.SIGNAL, Packet.Kind.SIGNAL_FIRST -> letter(row, from.meeting, opened)
        }
        flush(row.chat)
    }

    /** Loads the chat's keys, uses them and stores them again. Only inside a transaction. */
    private fun <T> withKeys(row: Row, use: (Pair) -> T): T {
        val pair = Pair.load(row.role, db.one("SELECT keys FROM chat WHERE id = ?", row.chat) { it.getBlob(0) }!!)
        return use(pair).also { db.run("UPDATE chat SET keys = ? WHERE id = ?", pair.save(), row.chat) }
    }

    /** The host is there and has answered. Goes on until it is clear that the host has what it needs. */
    private fun greet(row: Row, publicKeys: ByteArray) {
        val hello = db.transaction {
            withKeys(row) { pair ->
                val root = row.root ?: randomBytes(32).also {
                    pair.begin(publicKeys)
                    db.run("UPDATE chat SET root = ?, safety = ? WHERE id = ?", it, pair.safetyNumber(), row.chat)
                }
                pair.encrypt(Letter.Hello(root, db.setting("name") ?: "").encode(Letter.FIRST_SIZE))
            }
        }
        listen()
        send(row.chat, Packet.Kind.SIGNAL_FIRST, hello.bytes)
        changed()
    }

    private fun letter(row: Row, meeting: Boolean, packet: Packet.Opened) {
        // Outside the meeting place only ordinary messages are expected, and inside it only the first one.
        if (meeting != (packet.kind == Packet.Kind.SIGNAL_FIRST)) return
        var notify = false
        var got: kotlin.Pair<String, Int>? = null
        db.transaction {
            val letter = Letter.decode(withKeys(row) { it.decrypt(meeting, packet.body) })
            // The other side has the secret for the addresses, so the invite has done its work.
            if (!meeting && (row.stage == Stage.JOINING || row.stage == Stage.GREETED)) {
                db.run("UPDATE chat SET stage = ${Stage.OPEN.ordinal}, meeting = NULL, invite = '' WHERE id = ?", row.chat)
                // The host has the name from the first message, and it may have changed since.
                if (row.role == Role.GUEST) queueName(row.chat)
            }
            when (letter) {
                is Letter.Hello -> if (meeting && row.stage == Stage.INVITED) welcome(row, letter)
                is Letter.Got -> if (!meeting) confirmed(row.chat, letter)
                is Letter.Part -> if (!meeting) {
                    notify = part(row.chat, letter)
                    got = letter.item to letter.index
                }
                null -> Unit
            }
        }
        if (row.stage != Stage.OPEN) listen()
        got?.let { confirm(row.chat, it) }
        changed()
        if (notify) arrived(row.chat)
    }

    private fun welcome(row: Row, hello: Letter.Hello) {
        val safety = withKeys(row) { it.safetyNumber() }
        db.run("UPDATE chat SET stage = ${Stage.GREETED.ordinal}, root = ?, safety = ?, invite = '', name = CASE named WHEN 1 THEN name ELSE ? END WHERE id = ?", hello.root, safety, hello.name, row.chat)
        queueName(row.chat)
    }

    private fun confirmed(chat: Long, got: Letter.Got) {
        for ((item, part) in got.parts) {
            val seq = db.one("SELECT seq FROM outgoing WHERE item = ? AND part = ? AND chat = ?", item, part, chat) { it.getLong(0) } ?: continue
            db.run("DELETE FROM outgoing WHERE seq = ?", seq)
            peer(chat).sent.remove(seq)
            if (db.one("SELECT 1 FROM outgoing WHERE item = ? LIMIT 1", item) { true } == null)
                db.run("UPDATE message SET state = MAX(state, 1), expires = CASE WHEN ttl > 0 THEN ? + ttl * 1000 ELSE 0 END WHERE id = ? AND mine = 1 AND state = 0", clock(), item)
        }
    }

    /** Collects the confirmations of parts that arrive together into one. */
    private fun confirm(chat: Long, part: kotlin.Pair<String, Int>) {
        val got = peer(chat).got
        got += part
        if (got.size > 1) return
        scope.launch {
            delay(40)
            runCatching {
                val all = got.distinct().also { got.clear() }
                val row = routes(chat).firstOrNull() ?: return@runCatching
                for (some in all.chunked(Letter.MAX_GOT)) {
                    val sealed = db.transaction { withKeys(row) { it.encrypt(Letter.Got(some).encode()) } }
                    send(chat, Packet.Kind.SIGNAL, sealed.bytes)
                }
            }.onFailure(::report)
        }
    }

    /** True if this completed something that the person should hear about. */
    private fun part(chat: Long, part: Letter.Part): Boolean {
        if (db.one("SELECT 1 FROM done WHERE chat = ? AND item = ?", chat, part.item) { true } == true) return false
        val data = if (part.count == 1) part.data else {
            // Someone who never finishes what they start should not fill the phone.
            val held = db.one("SELECT COALESCE(SUM(LENGTH(bytes)), 0) FROM incoming WHERE chat = ?", chat) { it.getLong(0) }!!
            if (held > MAX_HELD) db.run("DELETE FROM incoming WHERE chat = ?", chat)
            db.run("INSERT OR IGNORE INTO incoming (chat, item, part, parts, bytes) VALUES (?, ?, ?, ?, ?)", chat, part.item, part.index, part.count, part.data)
            val here = db.one("SELECT COUNT(*) FROM incoming WHERE chat = ? AND item = ? AND parts = ?", chat, part.item, part.count) { it.getInt(0) }
            if (here != part.count) return false
            val all = db.list("SELECT bytes FROM incoming WHERE chat = ? AND item = ? ORDER BY part", chat, part.item) { it.getBlob(0) }
            db.run("DELETE FROM incoming WHERE chat = ? AND item = ?", chat, part.item)
            java.io.ByteArrayOutputStream().apply { all.forEach(::write) }.toByteArray()
        }
        val now = clock()
        db.run("INSERT INTO done (chat, item, time) VALUES (?, ?, ?)", chat, part.item, now)
        fun add(kind: Kind, sent: Long, ttl: Int, text: String, width: Int = 0, height: Int = 0, replyTo: String = "") =
            db.change("INSERT OR IGNORE INTO message (id, chat, mine, kind, text, width, height, time, ttl, reply_to) VALUES (?, ?, 0, ?, ?, ?, ?, ?, ?, ?)",
                part.item, chat, kind.ordinal, text, width, height, minOf(sent, now), ttl, replyTo) == 1
        when (val item = Item.decode(data)) {
            is Item.Text -> return add(Kind.TEXT, item.sent, item.ttl, item.text, replyTo = item.replyTo)
            is Item.Photo -> return add(Kind.PHOTO, item.sent, item.ttl, item.caption, item.width, item.height).also {
                if (it) db.run("INSERT INTO photo (message, jpeg) VALUES (?, ?)", part.item, item.jpeg)
            }
            is Item.React -> db.run("UPDATE message SET their_reaction = ? WHERE id = ? AND chat = ?", item.emoji, item.to, chat)
            is Item.Delete -> db.run("DELETE FROM message WHERE id = ? AND chat = ? AND mine = 0", item.message, chat)
            is Item.Timer -> {
                db.run("UPDATE chat SET ttl = ? WHERE id = ?", item.ttl, chat)
                note(chat, "timer theirs ${item.ttl}")
            }
            is Item.Read -> item.messages.forEach { db.run("UPDATE message SET state = 2 WHERE id = ? AND chat = ? AND mine = 1", it, chat) }
            is Item.Name -> db.run("UPDATE chat SET name = ? WHERE id = ? AND named = 0", item.name, chat)
            null -> Unit
        }
        return false
    }

    private fun note(chat: Long, text: String) =
        db.run("INSERT INTO message (id, chat, mine, kind, text, time, state) VALUES (?, ?, 0, ?, ?, ?, 2)", randomBytes(16).hex(), chat, Kind.NOTE.ordinal, text, clock())

    // What the person does.

    suspend fun invite(): Chat {
        val server = server() ?: error("no server")
        val invite = Invite(server, randomBytes(32), clock() + Invite.LASTS)
        return start(Role.HOST, Stage.INVITED, invite, invite.text())
    }

    /** Null if this invite was accepted on this phone before, or made on it. */
    suspend fun accept(invite: Invite): Chat? {
        val secret = invite.secret.hex()
        val known = withContext(worker) { db.list("SELECT meeting FROM chat WHERE meeting IS NOT NULL") { it.getBlob(0).hex() } }
        if (secret in known) return null
        if (server() == null) setServer(invite.server)
        return start(Role.GUEST, Stage.JOINING, invite, "")
    }

    private suspend fun start(role: Role, stage: Stage, invite: Invite, text: String): Chat = act {
        db.run("INSERT INTO chat (role, stage, invite, expires, meeting, keys, created) VALUES (?, ?, ?, ?, ?, ?, ?)",
            role.ordinal, stage.ordinal, text, invite.expires, invite.secret, Pair.create(role).save(), clock())
        db.chats(db.one("SELECT MAX(id) FROM chat") { it.getLong(0) }).first()
    }.also { work { if (link.value == Link.ON) tick() } }

    private fun queue(chat: Long, item: Item, id: String = randomBytes(16).hex()) {
        val data = item.encode()
        val parts = (data.size + Letter.PART - 1) / Letter.PART
        require(parts <= Letter.MAX_PARTS) { "too large" }
        repeat(parts) {
            db.run("INSERT INTO outgoing (chat, item, part, parts, bytes) VALUES (?, ?, ?, ?, ?)", chat, id, it, parts,
                data.copyOfRange(it * Letter.PART, minOf(data.size, (it + 1) * Letter.PART)))
        }
    }

    private suspend fun tell(chat: Long, item: Item, id: String = randomBytes(16).hex(), also: () -> Unit = {}) {
        act { also(); queue(chat, item, id) }
        work { flush(chat) }
    }

    private fun ready(chat: Long) = db.chats(chat).firstOrNull()?.takeIf { it.stage >= Stage.GREETED } ?: error("The chat has not started yet.")

    suspend fun sendText(chat: Long, text: String, replyTo: String = "") {
        for (piece in text.trim().chunked(Item.MAX_TEXT)) {
            val id = randomBytes(16).hex()
            val (now, ttl) = withContext(worker) { clock() to ready(chat).ttl }
            tell(chat, Item.Text(now, ttl, replyTo, piece), id) {
                db.run("INSERT INTO message (id, chat, mine, kind, text, time, ttl, reply_to) VALUES (?, ?, 1, 0, ?, ?, ?, ?)", id, chat, piece, now, ttl, replyTo)
            }
        }
    }

    suspend fun sendPhoto(chat: Long, jpeg: ByteArray, width: Int, height: Int, caption: String = "") {
        val id = randomBytes(16).hex()
        val (now, ttl) = withContext(worker) { clock() to ready(chat).ttl }
        tell(chat, Item.Photo(now, ttl, width, height, caption, jpeg), id) {
            db.run("INSERT INTO message (id, chat, mine, kind, text, width, height, time, ttl) VALUES (?, ?, 1, 1, ?, ?, ?, ?, ?)", id, chat, caption, width, height, now, ttl)
            db.run("INSERT INTO photo (message, jpeg) VALUES (?, ?)", id, jpeg)
        }
    }

    suspend fun react(message: Message, emoji: String) =
        tell(message.chat, Item.React(message.id, emoji)) { db.run("UPDATE message SET my_reaction = ? WHERE id = ?", emoji, message.id) }

    suspend fun setTimer(chat: Long, ttl: Int) = tell(chat, Item.Timer(ttl)) {
        db.run("UPDATE chat SET ttl = ? WHERE id = ?", ttl, chat)
        note(chat, "timer mine $ttl")
    }

    /** Takes back what has not been sent, and asks the other phone to delete what has. */
    suspend fun delete(message: Message, forBoth: Boolean) {
        val erase = { db.run("DELETE FROM message WHERE id = ?", message.id) }
        if (!forBoth || !message.mine) { act(erase); return }
        tell(message.chat, Item.Delete(message.id)) { erase(); db.run("DELETE FROM outgoing WHERE item = ?", message.id) }
    }

    /** Starts the clock of messages that disappear, and tells the sender if the person allows that. */
    suspend fun markRead(chat: Long) {
        val (seen, tell) = act {
            val seen = db.list("SELECT id FROM message WHERE chat = ? AND mine = 0 AND state < 2 AND kind < 2", chat) { it.getString(0) }
            db.run("UPDATE message SET state = 2, expires = CASE WHEN ttl > 0 THEN ? + ttl * 1000 ELSE 0 END WHERE chat = ? AND mine = 0 AND state < 2", clock(), chat)
            seen to (db.setting("receipts") == "on")
        }
        if (tell) for (some in seen.chunked(500)) tell(chat, Item.Read(some))
    }

    /** The person's own name, which everyone they chat with gets to see. */
    suspend fun setName(name: String) {
        val told = act {
            val new = name.trim().take(Item.MAX_NAME)
            if (new == (db.setting("name") ?: "")) return@act emptyList()
            db.set("name", new)
            db.chats().filter { it.stage >= Stage.GREETED }.map { it.id }.onEach(::queueName)
        }
        work { told.forEach(::flush) }
    }
    /** Replaces a name that still waits, which could otherwise arrive after this one. */
    private fun queueName(chat: Long) {
        db.run("DELETE FROM outgoing WHERE chat = ? AND part = 0 AND parts = 1 AND substr(bytes, 1, 1) = ?", chat, byteArrayOf(Item.NAME.toByte()))
        queue(chat, Item.Name(db.setting("name") ?: ""))
    }

    suspend fun rename(chat: Long, name: String) = act { db.run("UPDATE chat SET name = ?, named = 1 WHERE id = ?", name.trim().take(Item.MAX_NAME), chat) }
    suspend fun colour(chat: Long, hue: Int?) = act { db.run("UPDATE chat SET hue = ? WHERE id = ?", hue, chat) }
    suspend fun verified(chat: Long, yes: Boolean) = act { db.run("UPDATE chat SET verified = ? WHERE id = ?", if (yes) 1 else 0, chat) }
    suspend fun clear(chat: Long) = act { db.run("DELETE FROM message WHERE chat = ?", chat) }
    suspend fun remove(chat: Long) {
        act { db.run("DELETE FROM chat WHERE id = ?", chat); peers.remove(chat) }
        away.update { it - chat }
        work { if (link.value == Link.ON) listen() }
    }

    private fun expire(now: Long) {
        val gone = db.change("DELETE FROM message WHERE expires > 0 AND expires <= ?", now) +
            db.change("DELETE FROM chat WHERE stage = ${Stage.INVITED.ordinal} AND expires <= ?", now)
        if (now - cleaned > 3_600_000) { cleaned = now; db.run("DELETE FROM done WHERE time < ?", now - 90L * 86_400_000) }
        if (gone > 0) changed()
    }

    suspend fun close() {
        withContext(worker) { wanted = false; relay.disconnect(); scope.cancel(); db.close() }
    }

    private companion object {
        const val PROBE = -1L
        const val WINDOW = 16
        const val RESEND = 10_000L
        const val MAX_HELD = 12_000_000L
    }
}
