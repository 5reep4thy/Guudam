package com.guudam.chat

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.guudam.chat.core.Invite
import com.guudam.chat.ui.GuudamTheme
import com.guudam.chat.ui.Locked
import com.guudam.chat.ui.Look
import com.guudam.chat.ui.Main
import com.guudam.chat.ui.Phone
import com.guudam.chat.ui.Screen
import com.guudam.chat.ui.Way
import com.guudam.chat.ui.isDark
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = GuudamApp.of(this)
    private var offered by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // On until the settings say otherwise, so that nothing can be captured while the app starts.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        // Other apps cannot draw over this one to mislead the person.
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        if (savedInstanceState == null) take(intent)
        setContent {
            val gate by app.gate.collectAsState()
            when (val now = gate) {
                is Gate.Open -> {
                    val look by now.engine.setting("look").collectAsState(null)
                    val shield by now.engine.setting("shield").collectAsState("on")
                    LaunchedEffect(shield) { window.setFlags(if (shield == "off") 0 else WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE) }
                    val way = remember(now) { Way(Screen.Chats) }
                    Frame(remember(look) { Look.decode(look) }) { Main(now.engine, way, phone, offered) { offered = null } }
                }
                Gate.Locked -> Frame(Look()) { Locked { app.open(it.toCharArray()) } }
                Gate.Opening -> Frame(Look()) {}
                is Gate.Broken -> Frame(Look()) { Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) { Text("Guudam cannot open its chats. ${now.why}") } }
            }
        }
    }

    private val phone = object : Phone {
        override suspend fun setPassphrase(passphrase: String?) = app.setPassphrase(passphrase?.toCharArray())
        override suspend fun hasPassphrase() = app.hasPassphrase()
        override suspend fun lock() = app.lock()
        override suspend fun erase() = app.eraseEverything()
        override fun settingsChanged() { lifecycleScope.launch { app.reach() } }
    }

    @Composable
    private fun Frame(look: Look, content: @Composable () -> Unit) {
        val dark = isDark(look.tone)
        LaunchedEffect(dark) {
            val clear = android.graphics.Color.TRANSPARENT
            val style = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
            enableEdgeToEdge(style, style)
        }
        GuudamTheme(look) { PrivateKeyboard { Surface(Modifier.fillMaxSize(), content = content) } }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); take(intent) }
    private fun take(intent: Intent?) { intent?.dataString?.takeIf { it.startsWith(Invite.PREFIX) }?.let { offered = it } }

    override fun onStart() { super.onStart(); app.shown(true) }
    override fun onStop() { super.onStop(); app.shown(false) }
}

/** Asks the keyboard not to learn from what is typed. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PrivateKeyboard(content: @Composable () -> Unit) = InterceptPlatformTextInput({ request, next ->
    next.startInputMethod(object : PlatformTextInputMethodRequest {
        override fun createInputConnection(outAttributes: EditorInfo): InputConnection =
            request.createInputConnection(outAttributes).also { outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
    })
}, content)
