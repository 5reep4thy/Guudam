package com.guudam.chat

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.guudam.chat.core.Db
import com.guudam.chat.core.Engine
import com.guudam.chat.core.Server
import com.guudam.chat.core.hex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed class Gate {
    data object Opening : Gate()
    data object Locked : Gate()
    data class Broken(val why: String) : Gate()
    class Open(val engine: Engine) : Gate()
}

class GuudamApp : Application() {
    val gate = MutableStateFlow<Gate>(Gate.Opening)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val vault by lazy { Vault(File(noBackupFilesDir, "vault"), KeystoreKey(this)) }
    private val file get() = getDatabasePath("guudam.db")
    private var key: ByteArray? = null
    private var visible = false
    private var leaving: Job? = null
    /** The chat on screen, which needs no notification. */
    var onScreen: Long? = null
    val notices by lazy { Notices(this) }

    override fun onCreate() {
        super.onCreate()
        Server.allowPlain = BuildConfig.DEBUG
        notices.prepare()
        scope.launch { open(null) }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { (gate.value as? Gate.Open)?.engine?.refresh() }
        })
    }

    /** False if the passphrase is wrong. */
    suspend fun open(passphrase: CharArray?): Boolean {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                if (!vault.exists) {
                    check(!file.exists()) { "The key to your chats is missing." }
                    vault.create()
                } else if (vault.locked && passphrase == null) return@runCatching null
                else vault.open(passphrase)
            }.mapCatching { found -> found?.let { it to Engine(database(it), { chat -> heard(chat) }) } }
        }
        result.onFailure { gate.value = Gate.Broken(it.message ?: it.javaClass.simpleName); return false }
        val (found, engine) = result.getOrNull() ?: run { gate.value = Gate.Locked; return false }
        key = found
        gate.value = Gate.Open(engine)
        reach()
        return true
    }

    private fun database(key: ByteArray): Db {
        System.loadLibrary("sqlcipher")
        val factory = net.zetetic.database.sqlcipher.SupportOpenHelperFactory("x'${key.hex()}'".toByteArray())  // the key itself, not a password
        return Db(factory.create(SupportSQLiteOpenHelper.Configuration.builder(this).name(file.path).callback(Db.Schema).build()))
    }

    private fun heard(chat: Long) { scope.launch { if (!visible || onScreen != chat) notices.message() } }

    suspend fun setPassphrase(passphrase: CharArray?) = withContext(Dispatchers.IO) { vault.store(key!!, passphrase) }
    suspend fun hasPassphrase() = withContext(Dispatchers.IO) { vault.exists && vault.locked }

    /** Forgets the key until the passphrase is entered again. Nothing arrives meanwhile. */
    suspend fun lock() {
        if (!hasPassphrase()) return
        val engine = (gate.value as? Gate.Open)?.engine ?: return
        gate.value = Gate.Locked
        engine.close()
        key?.fill(0); key = null
        reach()
    }

    suspend fun eraseEverything() {
        val engine = (gate.value as? Gate.Open)?.engine
        gate.value = Gate.Opening
        engine?.close()
        // Without its key the database is noise, whatever is left of it on the storage chip.
        withContext(Dispatchers.IO) { vault.destroy(); deleteDatabase(file.name) }
        key?.fill(0); key = null
        notices.clear()
        open(null)
    }

    fun shown(now: Boolean) {
        visible = now
        leaving?.cancel()
        if (now) { notices.clear(); scope.launch { reach() } }
        else leaving = scope.launch { delay(20_000); reach() }
    }

    /** Connects while the app is open, or all the time if the person wants to be reachable. */
    suspend fun reach() {
        val engine = (gate.value as? Gate.Open)?.engine ?: return ReachService.stop(this)
        val always = engine.setting("always").first() == "on" && engine.server() != null
        engine.run(visible || always)
        if (!always) ReachService.stop(this) else if (visible) ReachService.start(this)
    }

    companion object { fun of(context: Context) = context.applicationContext as GuudamApp }
}
