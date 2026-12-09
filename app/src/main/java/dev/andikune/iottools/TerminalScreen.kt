package dev.andikune.iottools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.andikune.iottools.ui.components.CyberTerminalHeader
import dev.andikune.iottools.ui.theme.AccentCyan
import dev.andikune.iottools.ui.theme.AccentEmerald
import dev.andikune.iottools.ui.theme.SlateBorder
import dev.andikune.iottools.ui.theme.SlateCanvas
import dev.andikune.iottools.ui.theme.TextMuted
import java.io.File

@Composable
fun TerminalScreen() {
    val context = LocalContext.current
    val home = remember(context) {
        File(context.filesDir, "terminal").apply { mkdirs() }
    }
    val temp = remember(context) {
        File(context.cacheDir, "terminal-tmp").apply { mkdirs() }
    }
    val viewRef = remember { mutableStateOf<TerminalView?>(null) }
    val shellReady = remember { mutableStateOf(false) }
    val shellStatus = remember { mutableStateOf("STARTING") }
    val shellTitle = remember { mutableStateOf("Android shell") }
    val controlHeld = remember { mutableStateOf(false) }
    val altHeld = remember { mutableStateOf(false) }
    val shiftHeld = remember { mutableStateOf(false) }
    val fnHeld = remember { mutableStateOf(false) }

    val sessionClient = remember(context) {
        object : TerminalSessionClient {
            override fun onTextChanged(changedSession: TerminalSession) {
                viewRef.value?.postInvalidate()
            }

            override fun onTitleChanged(changedSession: TerminalSession) {
                shellTitle.value = changedSession.title?.takeIf { it.isNotBlank() } ?: "Android shell"
            }

            override fun onSessionFinished(finishedSession: TerminalSession) {
                shellReady.value = false
                shellStatus.value = "EXITED · ${finishedSession.exitStatus}"
                viewRef.value?.postInvalidate()
            }

            override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Terminal", text))
                Toast.makeText(context, "Teks disalin", Toast.LENGTH_SHORT).show()
            }

            override fun onPasteTextFromClipboard(session: TerminalSession?) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (text.isNotEmpty()) session?.write(text)
            }

            override fun setTerminalShellPid(session: TerminalSession, pid: Int) {
                shellStatus.value = "PTY · PID $pid"
            }

            override fun onBell(session: TerminalSession) = Unit

            override fun onColorsChanged(session: TerminalSession) {
                viewRef.value?.postInvalidate()
            }

            override fun onTerminalCursorStateChange(state: Boolean) {
                viewRef.value?.post {
                    viewRef.value?.setTerminalCursorBlinkerState(true, true)
                }
            }

            override fun getTerminalCursorStyle(): Int? = null
            override fun logError(tag: String, message: String): Unit { android.util.Log.e("IOTerminal/$tag", message) }
            override fun logWarn(tag: String, message: String): Unit { android.util.Log.w("IOTerminal/$tag", message) }
            override fun logInfo(tag: String, message: String): Unit { android.util.Log.i("IOTerminal/$tag", message) }
            override fun logDebug(tag: String, message: String): Unit { android.util.Log.d("IOTerminal/$tag", message) }
            override fun logVerbose(tag: String, message: String): Unit { android.util.Log.v("IOTerminal/$tag", message) }
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
                android.util.Log.e("IOTerminal/$tag", message, e)
            }
            override fun logStackTrace(tag: String, e: Exception) {
                android.util.Log.e("IOTerminal/$tag", e.message, e)
            }
        }
    }

    val session = remember(context, home, temp, sessionClient) {
        TerminalSession(
            "/system/bin/sh",
            home.absolutePath,
            arrayOf("-i"),
            arrayOf(
                "HOME=${home.absolutePath}",
                "TMPDIR=${temp.absolutePath}",
                "PATH=/system/bin:/system/xbin",
                "TERM=xterm-256color",
                "COLORTERM=truecolor",
                "LANG=C.UTF-8",
                "PS1=IO-Tools:" + "$" + "PWD" + "$ ",
            ),
            3000,
            sessionClient
        )
    }

    val viewClient = remember(context) {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                val size = (14f * scale).toInt().coerceIn(10, 24)
                viewRef.value?.setTextSize(size)
                return scale.coerceIn(0.7f, 1.8f)
            }

            override fun onSingleTapUp(e: MotionEvent) {
                viewRef.value?.let { terminal ->
                    terminal.requestFocus()
                    val input = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    input.showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
            override fun onLongPress(event: MotionEvent) = false
            override fun readControlKey() = controlHeld.value
            override fun readAltKey() = altHeld.value
            override fun readShiftKey() = shiftHeld.value
            override fun readFnKey() = fnHeld.value
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false

            override fun onEmulatorSet() {
                shellReady.value = true
                shellStatus.value = "PTY ACTIVE"
                viewRef.value?.setTerminalCursorBlinkerState(true, true)
            }

            override fun logError(tag: String, message: String): Unit { android.util.Log.e("IOTerminalView/$tag", message) }
            override fun logWarn(tag: String, message: String): Unit { android.util.Log.w("IOTerminalView/$tag", message) }
            override fun logInfo(tag: String, message: String): Unit { android.util.Log.i("IOTerminalView/$tag", message) }
            override fun logDebug(tag: String, message: String): Unit { android.util.Log.d("IOTerminalView/$tag", message) }
            override fun logVerbose(tag: String, message: String): Unit { android.util.Log.v("IOTerminalView/$tag", message) }
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", message, e)
            }
            override fun logStackTrace(tag: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", e.message, e)
            }
        }
    }

    DisposableEffect(session) {
        onDispose {
            session.finishIfRunning()
            viewRef.value = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CyberTerminalHeader(
            title = "IO Tools Terminal",
            subtitle = "${shellTitle.value} · ${home.absolutePath}",
            statusText = if (shellReady.value) "PTY ACTIVE" else shellStatus.value,
            statusColor = if (shellReady.value) AccentEmerald else AccentCyan
        )

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = Color(0xFF05090D),
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext, null).apply {
                        setBackgroundColor(Color(0xFF05090D).toArgb())
                        setTextSize(14)
                        setTypeface(Typeface.MONOSPACE)
                        setTerminalViewClient(viewClient)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTerminalCursorBlinkerRate(500)
                        attachSession(session)
                        viewRef.value = this
                    }
                },
                update = { terminal ->
                    if (terminal.currentSession !== session) terminal.attachSession(session)
                    viewRef.value = terminal
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (shellReady.value) "Shell berjalan dalam sesi persisten" else "Menyiapkan sesi shell…",
                color = TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
            TextButton(
                onClick = { session.write("clear\r") },
                enabled = shellReady.value
            ) {
                Text("CLEAR", color = AccentCyan, fontSize = 11.sp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TerminalKey("ESC") { session.write("\u001b") }
            TerminalKey("TAB") { session.write("\t") }
            TerminalKey("CTRL", selected = controlHeld.value) { controlHeld.value = !controlHeld.value }
            TerminalKey("ALT", selected = altHeld.value) { altHeld.value = !altHeld.value }
            TerminalKey("SHIFT", selected = shiftHeld.value) { shiftHeld.value = !shiftHeld.value }
            TerminalKey("↑") { session.write("\u001b[A") }
            TerminalKey("↓") { session.write("\u001b[B") }
            TerminalKey("←") { session.write("\u001b[D") }
            TerminalKey("→") { session.write("\u001b[C") }
            TerminalKey("HOME") { session.write("\u001b[H") }
            TerminalKey("END") { session.write("\u001b[F") }
            TerminalKey("PGUP") { session.write("\u001b[5~") }
            TerminalKey("PGDN") { session.write("\u001b[6~") }
            TerminalKey("CTRL+C") { session.write("\u0003") }
            TerminalKey("CTRL+D") { session.write("\u0004") }
        }

        Text(
            text = "Shell Android bawaan · PTY interaktif · tidak memerlukan Termux",
            color = TextMuted,
            fontSize = 9.sp,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TerminalKey(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) Color(0xFF164E63) else Color(0xFF17212B),
            contentColor = if (selected) Color(0xFF67E8F9) else Color(0xFFD4DEE8)
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)
    ) {
        Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}
}PWD${'
            ),
            3000,
            sessionClient
        )
    }

    val viewClient = remember(context) {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                val size = (14f * scale).toInt().coerceIn(10, 24)
                viewRef.value?.setTextSize(size)
                return scale.coerceIn(0.7f, 1.8f)
            }

            override fun onSingleTapUp(e: MotionEvent) {
                viewRef.value?.let { terminal ->
                    terminal.requestFocus()
                    val input = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    input.showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
            override fun onLongPress(event: MotionEvent) = false
            override fun readControlKey() = controlHeld.value
            override fun readAltKey() = altHeld.value
            override fun readShiftKey() = shiftHeld.value
            override fun readFnKey() = fnHeld.value
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false

            override fun onEmulatorSet() {
                shellReady.value = true
                shellStatus.value = "PTY ACTIVE"
                viewRef.value?.setTerminalCursorBlinkerState(true, true)
            }

            override fun logError(tag: String, message: String) = android.util.Log.e("IOTerminalView/$tag", message)
            override fun logWarn(tag: String, message: String) = android.util.Log.w("IOTerminalView/$tag", message)
            override fun logInfo(tag: String, message: String) = android.util.Log.i("IOTerminalView/$tag", message)
            override fun logDebug(tag: String, message: String) = android.util.Log.d("IOTerminalView/$tag", message)
            override fun logVerbose(tag: String, message: String) = android.util.Log.v("IOTerminalView/$tag", message)
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", message, e)
            }
            override fun logStackTrace(tag: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", e.message, e)
            }
        }
    }

    DisposableEffect(session) {
        onDispose {
            session.finishIfRunning()
            viewRef.value = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CyberTerminalHeader(
            title = "IO Tools Terminal",
            subtitle = "${shellTitle.value} · ${home.absolutePath}",
            statusText = if (shellReady.value) "PTY ACTIVE" else shellStatus.value,
            statusColor = if (shellReady.value) AccentEmerald else AccentCyan
        )

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = Color(0xFF05090D),
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext).apply {
                        setBackgroundColor(Color(0xFF05090D).toArgb())
                        setTextSize(14)
                        setTypeface(Typeface.MONOSPACE)
                        setTerminalViewClient(viewClient)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTerminalCursorBlinkerRate(500)
                        attachSession(session)
                        viewRef.value = this
                    }
                },
                update = { terminal ->
                    if (terminal.currentSession !== session) terminal.attachSession(session)
                    viewRef.value = terminal
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (shellReady.value) "Shell berjalan dalam sesi persisten" else "Menyiapkan sesi shell…",
                color = TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
            TextButton(
                onClick = { session.write("clear\r") },
                enabled = shellReady.value
            ) {
                Text("CLEAR", color = AccentCyan, fontSize = 11.sp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TerminalKey("ESC") { session.write("\u001b") }
            TerminalKey("TAB") { session.write("\t") }
            TerminalKey("CTRL", selected = controlHeld.value) { controlHeld.value = !controlHeld.value }
            TerminalKey("ALT", selected = altHeld.value) { altHeld.value = !altHeld.value }
            TerminalKey("SHIFT", selected = shiftHeld.value) { shiftHeld.value = !shiftHeld.value }
            TerminalKey("↑") { session.write("\u001b[A") }
            TerminalKey("↓") { session.write("\u001b[B") }
            TerminalKey("←") { session.write("\u001b[D") }
            TerminalKey("→") { session.write("\u001b[C") }
            TerminalKey("HOME") { session.write("\u001b[H") }
            TerminalKey("END") { session.write("\u001b[F") }
            TerminalKey("PGUP") { session.write("\u001b[5~") }
            TerminalKey("PGDN") { session.write("\u001b[6~") }
            TerminalKey("CTRL+C") { session.write("\u0003") }
            TerminalKey("CTRL+D") { session.write("\u0004") }
        }

        Text(
            text = "Shell Android bawaan · PTY interaktif · tidak memerlukan Termux",
            color = TextMuted,
            fontSize = 9.sp,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TerminalKey(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) Color(0xFF164E63) else Color(0xFF17212B),
            contentColor = if (selected) Color(0xFF67E8F9) else Color(0xFFD4DEE8)
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)
    ) {
        Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}
} "
            ),
            3000,
            sessionClient
        )
    }

    val viewClient = remember(context) {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                val size = (14f * scale).toInt().coerceIn(10, 24)
                viewRef.value?.setTextSize(size)
                return scale.coerceIn(0.7f, 1.8f)
            }

            override fun onSingleTapUp(e: MotionEvent) {
                viewRef.value?.let { terminal ->
                    terminal.requestFocus()
                    val input = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    input.showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
            override fun onLongPress(event: MotionEvent) = false
            override fun readControlKey() = controlHeld.value
            override fun readAltKey() = altHeld.value
            override fun readShiftKey() = shiftHeld.value
            override fun readFnKey() = fnHeld.value
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false

            override fun onEmulatorSet() {
                shellReady.value = true
                shellStatus.value = "PTY ACTIVE"
                viewRef.value?.setTerminalCursorBlinkerState(true, true)
            }

            override fun logError(tag: String, message: String) = android.util.Log.e("IOTerminalView/$tag", message)
            override fun logWarn(tag: String, message: String) = android.util.Log.w("IOTerminalView/$tag", message)
            override fun logInfo(tag: String, message: String) = android.util.Log.i("IOTerminalView/$tag", message)
            override fun logDebug(tag: String, message: String) = android.util.Log.d("IOTerminalView/$tag", message)
            override fun logVerbose(tag: String, message: String) = android.util.Log.v("IOTerminalView/$tag", message)
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", message, e)
            }
            override fun logStackTrace(tag: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", e.message, e)
            }
        }
    }

    DisposableEffect(session) {
        onDispose {
            session.finishIfRunning()
            viewRef.value = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CyberTerminalHeader(
            title = "IO Tools Terminal",
            subtitle = "${shellTitle.value} · ${home.absolutePath}",
            statusText = if (shellReady.value) "PTY ACTIVE" else shellStatus.value,
            statusColor = if (shellReady.value) AccentEmerald else AccentCyan
        )

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = Color(0xFF05090D),
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext).apply {
                        setBackgroundColor(Color(0xFF05090D).toArgb())
                        setTextSize(14)
                        setTypeface(Typeface.MONOSPACE)
                        setTerminalViewClient(viewClient)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTerminalCursorBlinkerRate(500)
                        attachSession(session)
                        viewRef.value = this
                    }
                },
                update = { terminal ->
                    if (terminal.currentSession !== session) terminal.attachSession(session)
                    viewRef.value = terminal
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (shellReady.value) "Shell berjalan dalam sesi persisten" else "Menyiapkan sesi shell…",
                color = TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
            TextButton(
                onClick = { session.write("clear\r") },
                enabled = shellReady.value
            ) {
                Text("CLEAR", color = AccentCyan, fontSize = 11.sp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TerminalKey("ESC") { session.write("\u001b") }
            TerminalKey("TAB") { session.write("\t") }
            TerminalKey("CTRL", selected = controlHeld.value) { controlHeld.value = !controlHeld.value }
            TerminalKey("ALT", selected = altHeld.value) { altHeld.value = !altHeld.value }
            TerminalKey("SHIFT", selected = shiftHeld.value) { shiftHeld.value = !shiftHeld.value }
            TerminalKey("↑") { session.write("\u001b[A") }
            TerminalKey("↓") { session.write("\u001b[B") }
            TerminalKey("←") { session.write("\u001b[D") }
            TerminalKey("→") { session.write("\u001b[C") }
            TerminalKey("HOME") { session.write("\u001b[H") }
            TerminalKey("END") { session.write("\u001b[F") }
            TerminalKey("PGUP") { session.write("\u001b[5~") }
            TerminalKey("PGDN") { session.write("\u001b[6~") }
            TerminalKey("CTRL+C") { session.write("\u0003") }
            TerminalKey("CTRL+D") { session.write("\u0004") }
        }

        Text(
            text = "Shell Android bawaan · PTY interaktif · tidak memerlukan Termux",
            color = TextMuted,
            fontSize = 9.sp,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TerminalKey(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) Color(0xFF164E63) else Color(0xFF17212B),
            contentColor = if (selected) Color(0xFF67E8F9) else Color(0xFFD4DEE8)
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)
    ) {
        Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}
}PWD${'
            ),
            3000,
            sessionClient
        )
    }

    val viewClient = remember(context) {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                val size = (14f * scale).toInt().coerceIn(10, 24)
                viewRef.value?.setTextSize(size)
                return scale.coerceIn(0.7f, 1.8f)
            }

            override fun onSingleTapUp(e: MotionEvent) {
                viewRef.value?.let { terminal ->
                    terminal.requestFocus()
                    val input = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    input.showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
            override fun onLongPress(event: MotionEvent) = false
            override fun readControlKey() = controlHeld.value
            override fun readAltKey() = altHeld.value
            override fun readShiftKey() = shiftHeld.value
            override fun readFnKey() = fnHeld.value
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false

            override fun onEmulatorSet() {
                shellReady.value = true
                shellStatus.value = "PTY ACTIVE"
                viewRef.value?.setTerminalCursorBlinkerState(true, true)
            }

            override fun logError(tag: String, message: String) = android.util.Log.e("IOTerminalView/$tag", message)
            override fun logWarn(tag: String, message: String) = android.util.Log.w("IOTerminalView/$tag", message)
            override fun logInfo(tag: String, message: String) = android.util.Log.i("IOTerminalView/$tag", message)
            override fun logDebug(tag: String, message: String) = android.util.Log.d("IOTerminalView/$tag", message)
            override fun logVerbose(tag: String, message: String) = android.util.Log.v("IOTerminalView/$tag", message)
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", message, e)
            }
            override fun logStackTrace(tag: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", e.message, e)
            }
        }
    }

    DisposableEffect(session) {
        onDispose {
            session.finishIfRunning()
            viewRef.value = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CyberTerminalHeader(
            title = "IO Tools Terminal",
            subtitle = "${shellTitle.value} · ${home.absolutePath}",
            statusText = if (shellReady.value) "PTY ACTIVE" else shellStatus.value,
            statusColor = if (shellReady.value) AccentEmerald else AccentCyan
        )

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = Color(0xFF05090D),
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext).apply {
                        setBackgroundColor(Color(0xFF05090D).toArgb())
                        setTextSize(14)
                        setTypeface(Typeface.MONOSPACE)
                        setTerminalViewClient(viewClient)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTerminalCursorBlinkerRate(500)
                        attachSession(session)
                        viewRef.value = this
                    }
                },
                update = { terminal ->
                    if (terminal.currentSession !== session) terminal.attachSession(session)
                    viewRef.value = terminal
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (shellReady.value) "Shell berjalan dalam sesi persisten" else "Menyiapkan sesi shell…",
                color = TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
            TextButton(
                onClick = { session.write("clear\r") },
                enabled = shellReady.value
            ) {
                Text("CLEAR", color = AccentCyan, fontSize = 11.sp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TerminalKey("ESC") { session.write("\u001b") }
            TerminalKey("TAB") { session.write("\t") }
            TerminalKey("CTRL", selected = controlHeld.value) { controlHeld.value = !controlHeld.value }
            TerminalKey("ALT", selected = altHeld.value) { altHeld.value = !altHeld.value }
            TerminalKey("SHIFT", selected = shiftHeld.value) { shiftHeld.value = !shiftHeld.value }
            TerminalKey("↑") { session.write("\u001b[A") }
            TerminalKey("↓") { session.write("\u001b[B") }
            TerminalKey("←") { session.write("\u001b[D") }
            TerminalKey("→") { session.write("\u001b[C") }
            TerminalKey("HOME") { session.write("\u001b[H") }
            TerminalKey("END") { session.write("\u001b[F") }
            TerminalKey("PGUP") { session.write("\u001b[5~") }
            TerminalKey("PGDN") { session.write("\u001b[6~") }
            TerminalKey("CTRL+C") { session.write("\u0003") }
            TerminalKey("CTRL+D") { session.write("\u0004") }
        }

        Text(
            text = "Shell Android bawaan · PTY interaktif · tidak memerlukan Termux",
            color = TextMuted,
            fontSize = 9.sp,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TerminalKey(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) Color(0xFF164E63) else Color(0xFF17212B),
            contentColor = if (selected) Color(0xFF67E8F9) else Color(0xFFD4DEE8)
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)
    ) {
        Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}
}PWD${'
            ),
            3000,
            sessionClient
        )
    }

    val viewClient = remember(context) {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                val size = (14f * scale).toInt().coerceIn(10, 24)
                viewRef.value?.setTextSize(size)
                return scale.coerceIn(0.7f, 1.8f)
            }

            override fun onSingleTapUp(e: MotionEvent) {
                viewRef.value?.let { terminal ->
                    terminal.requestFocus()
                    val input = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    input.showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
            override fun onLongPress(event: MotionEvent) = false
            override fun readControlKey() = controlHeld.value
            override fun readAltKey() = altHeld.value
            override fun readShiftKey() = shiftHeld.value
            override fun readFnKey() = fnHeld.value
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false

            override fun onEmulatorSet() {
                shellReady.value = true
                shellStatus.value = "PTY ACTIVE"
                viewRef.value?.setTerminalCursorBlinkerState(true, true)
            }

            override fun logError(tag: String, message: String) = android.util.Log.e("IOTerminalView/$tag", message)
            override fun logWarn(tag: String, message: String) = android.util.Log.w("IOTerminalView/$tag", message)
            override fun logInfo(tag: String, message: String) = android.util.Log.i("IOTerminalView/$tag", message)
            override fun logDebug(tag: String, message: String) = android.util.Log.d("IOTerminalView/$tag", message)
            override fun logVerbose(tag: String, message: String) = android.util.Log.v("IOTerminalView/$tag", message)
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", message, e)
            }
            override fun logStackTrace(tag: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", e.message, e)
            }
        }
    }

    DisposableEffect(session) {
        onDispose {
            session.finishIfRunning()
            viewRef.value = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CyberTerminalHeader(
            title = "IO Tools Terminal",
            subtitle = "${shellTitle.value} · ${home.absolutePath}",
            statusText = if (shellReady.value) "PTY ACTIVE" else shellStatus.value,
            statusColor = if (shellReady.value) AccentEmerald else AccentCyan
        )

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = Color(0xFF05090D),
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext).apply {
                        setBackgroundColor(Color(0xFF05090D).toArgb())
                        setTextSize(14)
                        setTypeface(Typeface.MONOSPACE)
                        setTerminalViewClient(viewClient)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTerminalCursorBlinkerRate(500)
                        attachSession(session)
                        viewRef.value = this
                    }
                },
                update = { terminal ->
                    if (terminal.currentSession !== session) terminal.attachSession(session)
                    viewRef.value = terminal
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (shellReady.value) "Shell berjalan dalam sesi persisten" else "Menyiapkan sesi shell…",
                color = TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
            TextButton(
                onClick = { session.write("clear\r") },
                enabled = shellReady.value
            ) {
                Text("CLEAR", color = AccentCyan, fontSize = 11.sp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TerminalKey("ESC") { session.write("\u001b") }
            TerminalKey("TAB") { session.write("\t") }
            TerminalKey("CTRL", selected = controlHeld.value) { controlHeld.value = !controlHeld.value }
            TerminalKey("ALT", selected = altHeld.value) { altHeld.value = !altHeld.value }
            TerminalKey("SHIFT", selected = shiftHeld.value) { shiftHeld.value = !shiftHeld.value }
            TerminalKey("↑") { session.write("\u001b[A") }
            TerminalKey("↓") { session.write("\u001b[B") }
            TerminalKey("←") { session.write("\u001b[D") }
            TerminalKey("→") { session.write("\u001b[C") }
            TerminalKey("HOME") { session.write("\u001b[H") }
            TerminalKey("END") { session.write("\u001b[F") }
            TerminalKey("PGUP") { session.write("\u001b[5~") }
            TerminalKey("PGDN") { session.write("\u001b[6~") }
            TerminalKey("CTRL+C") { session.write("\u0003") }
            TerminalKey("CTRL+D") { session.write("\u0004") }
        }

        Text(
            text = "Shell Android bawaan · PTY interaktif · tidak memerlukan Termux",
            color = TextMuted,
            fontSize = 9.sp,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TerminalKey(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) Color(0xFF164E63) else Color(0xFF17212B),
            contentColor = if (selected) Color(0xFF67E8F9) else Color(0xFFD4DEE8)
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)
    ) {
        Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}
} "
            ),
            3000,
            sessionClient
        )
    }

    val viewClient = remember(context) {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                val size = (14f * scale).toInt().coerceIn(10, 24)
                viewRef.value?.setTextSize(size)
                return scale.coerceIn(0.7f, 1.8f)
            }

            override fun onSingleTapUp(e: MotionEvent) {
                viewRef.value?.let { terminal ->
                    terminal.requestFocus()
                    val input = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    input.showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
            override fun onLongPress(event: MotionEvent) = false
            override fun readControlKey() = controlHeld.value
            override fun readAltKey() = altHeld.value
            override fun readShiftKey() = shiftHeld.value
            override fun readFnKey() = fnHeld.value
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false

            override fun onEmulatorSet() {
                shellReady.value = true
                shellStatus.value = "PTY ACTIVE"
                viewRef.value?.setTerminalCursorBlinkerState(true, true)
            }

            override fun logError(tag: String, message: String) = android.util.Log.e("IOTerminalView/$tag", message)
            override fun logWarn(tag: String, message: String) = android.util.Log.w("IOTerminalView/$tag", message)
            override fun logInfo(tag: String, message: String) = android.util.Log.i("IOTerminalView/$tag", message)
            override fun logDebug(tag: String, message: String) = android.util.Log.d("IOTerminalView/$tag", message)
            override fun logVerbose(tag: String, message: String) = android.util.Log.v("IOTerminalView/$tag", message)
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", message, e)
            }
            override fun logStackTrace(tag: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", e.message, e)
            }
        }
    }

    DisposableEffect(session) {
        onDispose {
            session.finishIfRunning()
            viewRef.value = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CyberTerminalHeader(
            title = "IO Tools Terminal",
            subtitle = "${shellTitle.value} · ${home.absolutePath}",
            statusText = if (shellReady.value) "PTY ACTIVE" else shellStatus.value,
            statusColor = if (shellReady.value) AccentEmerald else AccentCyan
        )

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = Color(0xFF05090D),
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext).apply {
                        setBackgroundColor(Color(0xFF05090D).toArgb())
                        setTextSize(14)
                        setTypeface(Typeface.MONOSPACE)
                        setTerminalViewClient(viewClient)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTerminalCursorBlinkerRate(500)
                        attachSession(session)
                        viewRef.value = this
                    }
                },
                update = { terminal ->
                    if (terminal.currentSession !== session) terminal.attachSession(session)
                    viewRef.value = terminal
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (shellReady.value) "Shell berjalan dalam sesi persisten" else "Menyiapkan sesi shell…",
                color = TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
            TextButton(
                onClick = { session.write("clear\r") },
                enabled = shellReady.value
            ) {
                Text("CLEAR", color = AccentCyan, fontSize = 11.sp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TerminalKey("ESC") { session.write("\u001b") }
            TerminalKey("TAB") { session.write("\t") }
            TerminalKey("CTRL", selected = controlHeld.value) { controlHeld.value = !controlHeld.value }
            TerminalKey("ALT", selected = altHeld.value) { altHeld.value = !altHeld.value }
            TerminalKey("SHIFT", selected = shiftHeld.value) { shiftHeld.value = !shiftHeld.value }
            TerminalKey("↑") { session.write("\u001b[A") }
            TerminalKey("↓") { session.write("\u001b[B") }
            TerminalKey("←") { session.write("\u001b[D") }
            TerminalKey("→") { session.write("\u001b[C") }
            TerminalKey("HOME") { session.write("\u001b[H") }
            TerminalKey("END") { session.write("\u001b[F") }
            TerminalKey("PGUP") { session.write("\u001b[5~") }
            TerminalKey("PGDN") { session.write("\u001b[6~") }
            TerminalKey("CTRL+C") { session.write("\u0003") }
            TerminalKey("CTRL+D") { session.write("\u0004") }
        }

        Text(
            text = "Shell Android bawaan · PTY interaktif · tidak memerlukan Termux",
            color = TextMuted,
            fontSize = 9.sp,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TerminalKey(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) Color(0xFF164E63) else Color(0xFF17212B),
            contentColor = if (selected) Color(0xFF67E8F9) else Color(0xFFD4DEE8)
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)
    ) {
        Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}
} "
            ),
            3000,
            sessionClient
        )
    }

    val viewClient = remember(context) {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                val size = (14f * scale).toInt().coerceIn(10, 24)
                viewRef.value?.setTextSize(size)
                return scale.coerceIn(0.7f, 1.8f)
            }

            override fun onSingleTapUp(e: MotionEvent) {
                viewRef.value?.let { terminal ->
                    terminal.requestFocus()
                    val input = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    input.showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
            override fun onLongPress(event: MotionEvent) = false
            override fun readControlKey() = controlHeld.value
            override fun readAltKey() = altHeld.value
            override fun readShiftKey() = shiftHeld.value
            override fun readFnKey() = fnHeld.value
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false

            override fun onEmulatorSet() {
                shellReady.value = true
                shellStatus.value = "PTY ACTIVE"
                viewRef.value?.setTerminalCursorBlinkerState(true, true)
            }

            override fun logError(tag: String, message: String) = android.util.Log.e("IOTerminalView/$tag", message)
            override fun logWarn(tag: String, message: String) = android.util.Log.w("IOTerminalView/$tag", message)
            override fun logInfo(tag: String, message: String) = android.util.Log.i("IOTerminalView/$tag", message)
            override fun logDebug(tag: String, message: String) = android.util.Log.d("IOTerminalView/$tag", message)
            override fun logVerbose(tag: String, message: String) = android.util.Log.v("IOTerminalView/$tag", message)
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", message, e)
            }
            override fun logStackTrace(tag: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", e.message, e)
            }
        }
    }

    DisposableEffect(session) {
        onDispose {
            session.finishIfRunning()
            viewRef.value = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CyberTerminalHeader(
            title = "IO Tools Terminal",
            subtitle = "${shellTitle.value} · ${home.absolutePath}",
            statusText = if (shellReady.value) "PTY ACTIVE" else shellStatus.value,
            statusColor = if (shellReady.value) AccentEmerald else AccentCyan
        )

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = Color(0xFF05090D),
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext).apply {
                        setBackgroundColor(Color(0xFF05090D).toArgb())
                        setTextSize(14)
                        setTypeface(Typeface.MONOSPACE)
                        setTerminalViewClient(viewClient)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTerminalCursorBlinkerRate(500)
                        attachSession(session)
                        viewRef.value = this
                    }
                },
                update = { terminal ->
                    if (terminal.currentSession !== session) terminal.attachSession(session)
                    viewRef.value = terminal
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (shellReady.value) "Shell berjalan dalam sesi persisten" else "Menyiapkan sesi shell…",
                color = TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
            TextButton(
                onClick = { session.write("clear\r") },
                enabled = shellReady.value
            ) {
                Text("CLEAR", color = AccentCyan, fontSize = 11.sp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TerminalKey("ESC") { session.write("\u001b") }
            TerminalKey("TAB") { session.write("\t") }
            TerminalKey("CTRL", selected = controlHeld.value) { controlHeld.value = !controlHeld.value }
            TerminalKey("ALT", selected = altHeld.value) { altHeld.value = !altHeld.value }
            TerminalKey("SHIFT", selected = shiftHeld.value) { shiftHeld.value = !shiftHeld.value }
            TerminalKey("↑") { session.write("\u001b[A") }
            TerminalKey("↓") { session.write("\u001b[B") }
            TerminalKey("←") { session.write("\u001b[D") }
            TerminalKey("→") { session.write("\u001b[C") }
            TerminalKey("HOME") { session.write("\u001b[H") }
            TerminalKey("END") { session.write("\u001b[F") }
            TerminalKey("PGUP") { session.write("\u001b[5~") }
            TerminalKey("PGDN") { session.write("\u001b[6~") }
            TerminalKey("CTRL+C") { session.write("\u0003") }
            TerminalKey("CTRL+D") { session.write("\u0004") }
        }

        Text(
            text = "Shell Android bawaan · PTY interaktif · tidak memerlukan Termux",
            color = TextMuted,
            fontSize = 9.sp,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TerminalKey(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) Color(0xFF164E63) else Color(0xFF17212B),
            contentColor = if (selected) Color(0xFF67E8F9) else Color(0xFFD4DEE8)
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)
    ) {
        Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}
}PWD${'
            ),
            3000,
            sessionClient
        )
    }

    val viewClient = remember(context) {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                val size = (14f * scale).toInt().coerceIn(10, 24)
                viewRef.value?.setTextSize(size)
                return scale.coerceIn(0.7f, 1.8f)
            }

            override fun onSingleTapUp(e: MotionEvent) {
                viewRef.value?.let { terminal ->
                    terminal.requestFocus()
                    val input = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    input.showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
            override fun onLongPress(event: MotionEvent) = false
            override fun readControlKey() = controlHeld.value
            override fun readAltKey() = altHeld.value
            override fun readShiftKey() = shiftHeld.value
            override fun readFnKey() = fnHeld.value
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false

            override fun onEmulatorSet() {
                shellReady.value = true
                shellStatus.value = "PTY ACTIVE"
                viewRef.value?.setTerminalCursorBlinkerState(true, true)
            }

            override fun logError(tag: String, message: String) = android.util.Log.e("IOTerminalView/$tag", message)
            override fun logWarn(tag: String, message: String) = android.util.Log.w("IOTerminalView/$tag", message)
            override fun logInfo(tag: String, message: String) = android.util.Log.i("IOTerminalView/$tag", message)
            override fun logDebug(tag: String, message: String) = android.util.Log.d("IOTerminalView/$tag", message)
            override fun logVerbose(tag: String, message: String) = android.util.Log.v("IOTerminalView/$tag", message)
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", message, e)
            }
            override fun logStackTrace(tag: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", e.message, e)
            }
        }
    }

    DisposableEffect(session) {
        onDispose {
            session.finishIfRunning()
            viewRef.value = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CyberTerminalHeader(
            title = "IO Tools Terminal",
            subtitle = "${shellTitle.value} · ${home.absolutePath}",
            statusText = if (shellReady.value) "PTY ACTIVE" else shellStatus.value,
            statusColor = if (shellReady.value) AccentEmerald else AccentCyan
        )

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = Color(0xFF05090D),
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext).apply {
                        setBackgroundColor(Color(0xFF05090D).toArgb())
                        setTextSize(14)
                        setTypeface(Typeface.MONOSPACE)
                        setTerminalViewClient(viewClient)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTerminalCursorBlinkerRate(500)
                        attachSession(session)
                        viewRef.value = this
                    }
                },
                update = { terminal ->
                    if (terminal.currentSession !== session) terminal.attachSession(session)
                    viewRef.value = terminal
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (shellReady.value) "Shell berjalan dalam sesi persisten" else "Menyiapkan sesi shell…",
                color = TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
            TextButton(
                onClick = { session.write("clear\r") },
                enabled = shellReady.value
            ) {
                Text("CLEAR", color = AccentCyan, fontSize = 11.sp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TerminalKey("ESC") { session.write("\u001b") }
            TerminalKey("TAB") { session.write("\t") }
            TerminalKey("CTRL", selected = controlHeld.value) { controlHeld.value = !controlHeld.value }
            TerminalKey("ALT", selected = altHeld.value) { altHeld.value = !altHeld.value }
            TerminalKey("SHIFT", selected = shiftHeld.value) { shiftHeld.value = !shiftHeld.value }
            TerminalKey("↑") { session.write("\u001b[A") }
            TerminalKey("↓") { session.write("\u001b[B") }
            TerminalKey("←") { session.write("\u001b[D") }
            TerminalKey("→") { session.write("\u001b[C") }
            TerminalKey("HOME") { session.write("\u001b[H") }
            TerminalKey("END") { session.write("\u001b[F") }
            TerminalKey("PGUP") { session.write("\u001b[5~") }
            TerminalKey("PGDN") { session.write("\u001b[6~") }
            TerminalKey("CTRL+C") { session.write("\u0003") }
            TerminalKey("CTRL+D") { session.write("\u0004") }
        }

        Text(
            text = "Shell Android bawaan · PTY interaktif · tidak memerlukan Termux",
            color = TextMuted,
            fontSize = 9.sp,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TerminalKey(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) Color(0xFF164E63) else Color(0xFF17212B),
            contentColor = if (selected) Color(0xFF67E8F9) else Color(0xFFD4DEE8)
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)
    ) {
        Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}
} "
            ),
            3000,
            sessionClient
        )
    }

    val viewClient = remember(context) {
        object : TerminalViewClient {
            override fun onScale(scale: Float): Float {
                val size = (14f * scale).toInt().coerceIn(10, 24)
                viewRef.value?.setTextSize(size)
                return scale.coerceIn(0.7f, 1.8f)
            }

            override fun onSingleTapUp(e: MotionEvent) {
                viewRef.value?.let { terminal ->
                    terminal.requestFocus()
                    val input = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    input.showSoftInput(terminal, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            override fun shouldBackButtonBeMappedToEscape() = false
            override fun shouldEnforceCharBasedInput() = true
            override fun shouldUseCtrlSpaceWorkaround() = false
            override fun isTerminalViewSelected() = true
            override fun copyModeChanged(copyMode: Boolean) = Unit
            override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
            override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
            override fun onLongPress(event: MotionEvent) = false
            override fun readControlKey() = controlHeld.value
            override fun readAltKey() = altHeld.value
            override fun readShiftKey() = shiftHeld.value
            override fun readFnKey() = fnHeld.value
            override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false

            override fun onEmulatorSet() {
                shellReady.value = true
                shellStatus.value = "PTY ACTIVE"
                viewRef.value?.setTerminalCursorBlinkerState(true, true)
            }

            override fun logError(tag: String, message: String) = android.util.Log.e("IOTerminalView/$tag", message)
            override fun logWarn(tag: String, message: String) = android.util.Log.w("IOTerminalView/$tag", message)
            override fun logInfo(tag: String, message: String) = android.util.Log.i("IOTerminalView/$tag", message)
            override fun logDebug(tag: String, message: String) = android.util.Log.d("IOTerminalView/$tag", message)
            override fun logVerbose(tag: String, message: String) = android.util.Log.v("IOTerminalView/$tag", message)
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", message, e)
            }
            override fun logStackTrace(tag: String, e: Exception) {
                android.util.Log.e("IOTerminalView/$tag", e.message, e)
            }
        }
    }

    DisposableEffect(session) {
        onDispose {
            session.finishIfRunning()
            viewRef.value = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CyberTerminalHeader(
            title = "IO Tools Terminal",
            subtitle = "${shellTitle.value} · ${home.absolutePath}",
            statusText = if (shellReady.value) "PTY ACTIVE" else shellStatus.value,
            statusColor = if (shellReady.value) AccentEmerald else AccentCyan
        )

        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            color = Color(0xFF05090D),
            shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TerminalView(viewContext).apply {
                        setBackgroundColor(Color(0xFF05090D).toArgb())
                        setTextSize(14)
                        setTypeface(Typeface.MONOSPACE)
                        setTerminalViewClient(viewClient)
                        isFocusable = true
                        isFocusableInTouchMode = true
                        setTerminalCursorBlinkerRate(500)
                        attachSession(session)
                        viewRef.value = this
                    }
                },
                update = { terminal ->
                    if (terminal.currentSession !== session) terminal.attachSession(session)
                    viewRef.value = terminal
                }
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (shellReady.value) "Shell berjalan dalam sesi persisten" else "Menyiapkan sesi shell…",
                color = TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace
            )
            TextButton(
                onClick = { session.write("clear\r") },
                enabled = shellReady.value
            ) {
                Text("CLEAR", color = AccentCyan, fontSize = 11.sp)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TerminalKey("ESC") { session.write("\u001b") }
            TerminalKey("TAB") { session.write("\t") }
            TerminalKey("CTRL", selected = controlHeld.value) { controlHeld.value = !controlHeld.value }
            TerminalKey("ALT", selected = altHeld.value) { altHeld.value = !altHeld.value }
            TerminalKey("SHIFT", selected = shiftHeld.value) { shiftHeld.value = !shiftHeld.value }
            TerminalKey("↑") { session.write("\u001b[A") }
            TerminalKey("↓") { session.write("\u001b[B") }
            TerminalKey("←") { session.write("\u001b[D") }
            TerminalKey("→") { session.write("\u001b[C") }
            TerminalKey("HOME") { session.write("\u001b[H") }
            TerminalKey("END") { session.write("\u001b[F") }
            TerminalKey("PGUP") { session.write("\u001b[5~") }
            TerminalKey("PGDN") { session.write("\u001b[6~") }
            TerminalKey("CTRL+C") { session.write("\u0003") }
            TerminalKey("CTRL+D") { session.write("\u0004") }
        }

        Text(
            text = "Shell Android bawaan · PTY interaktif · tidak memerlukan Termux",
            color = TextMuted,
            fontSize = 9.sp,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TerminalKey(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(8.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) Color(0xFF164E63) else Color(0xFF17212B),
            contentColor = if (selected) Color(0xFF67E8F9) else Color(0xFFD4DEE8)
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)
    ) {
        Text(label, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
    }
}
