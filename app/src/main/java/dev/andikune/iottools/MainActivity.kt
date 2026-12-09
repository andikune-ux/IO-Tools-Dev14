package dev.andikune.iottools

import android.Manifest
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.andikune.iottools.DeviceCommandCenterScreen
import dev.andikune.iottools.builder.WebToApkScreen
import dev.andikune.iottools.tools.data.DataHashTools
import dev.andikune.iottools.tools.image.ImageTools
import dev.andikune.iottools.tools.media.MediaTools
import dev.andikune.iottools.tools.network.NetworkTools
import dev.andikune.iottools.tools.pdf.PdfTools
import dev.andikune.iottools.tools.privacy.PrivacyTools
import dev.andikune.iottools.tools.qr.QrBarcodeTools
import dev.andikune.iottools.tools.instagram.InstagramDownloaderScreen
import dev.andikune.iottools.tools.terabox.TeraBoxDownloaderScreen
import dev.andikune.iottools.tools.tiktok.TikTokDownloaderScreen
import dev.andikune.iottools.tools.ucbrowser.UcBrowserDownloaderScreen
import dev.andikune.iottools.tools.youtube.YouTubeDownloaderScreen
import dev.andikune.iottools.tools.linkbypass.LinkBypassScreen
import dev.andikune.iottools.tools.whatsapp.WhatsAppStatusDownloaderScreen
import dev.andikune.iottools.ui.components.CyberTerminalHeader
import dev.andikune.iottools.ui.theme.*

class MainActivity : ComponentActivity() {
    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            Toast.makeText(
                this,
                "Izin penyimpanan ditolak. Simpan file mungkin tidak berfungsi pada Android 9 ke bawah.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT <= 28 &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        val pendingCrashLog = CrashLogManager.readPending(applicationContext)
        enableEdgeToEdge()
        applyImmersiveStatusBar()
        setContent {
            IDToolsTheme {
                MainAppScreen(initialCrashLog = pendingCrashLog)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveStatusBar()
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveStatusBar() {
        window.decorView.systemUiVisibility = (
            android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
    }
}

enum class MainNavigationTab(val label: String, val icon: ImageVector) {
    DASHBOARD("Home", Icons.Default.Home),
    WEB_TO_APK("Web-to-APK", Icons.Default.Build),
    ALL_TOOLS("Toolkit Pro", Icons.Default.GridView),
    TERMINAL("Terminal", Icons.Default.Terminal)
}

enum class ToolCategory(val label: String, val description: String, val icon: ImageVector, val color: Color) {
    TIKTOK("TikTok Downloader", "Unduh Video HD Tanpa Watermark & MP3", Icons.Default.CloudDownload, AccentRose),
    WHATSAPP_STATUS("Status WhatsApp", "Unduh foto & video Status WhatsApp", Icons.Default.Chat, AccentEmerald),
    YOUTUBE("YouTube Downloader", "Video MP4 720p/360p & Audio MP3", Icons.Default.VideoLibrary, AccentRose),
    INSTAGRAM("Instagram Reels", "Unduh Reels & Foto Resolusi Asli", Icons.Default.CameraAlt, AccentPurple),
    TERABOX("TeraBox Downloader", "Unduh file dari link berbagi tanpa login/API Key", Icons.Default.CloudDownload, AccentCyan),
    UC_BROWSER("UC Browser Downloader", "Unduh video UC Drive publik dan tautan HTTPS langsung", Icons.Default.CloudDownload, AccentCyan),
    QR_BARCODE("QR & Barcode", "Generator, Code128, Scanner", Icons.Default.QrCode, AccentCyan),
    IMAGE("Studio Gambar", "Compress, Resize, Convert, EXIF", Icons.Default.Image, AccentCyan),
    PDF("Dokumen PDF", "Merge, Split, Protect, Rotate", Icons.Default.PictureAsPdf, AccentAmber),
    DATA_HASH("File & Hash", "SHA-256, MD5, Base64, Rename", Icons.Default.DataObject, AccentEmerald),
    NETWORK("Network Recon", "IP Lookup, DNS, Live Ping, SSL", Icons.Default.Wifi, PrimaryIndigoLight),
    PRIVACY("Privacy Vault", "Password, Notes, 2FA Authenticator", Icons.Default.Security, AccentPurple),
    MEDIA("Audio & Video", "Trim, Extract MP3, Video ke GIF", Icons.Default.VideoLibrary, AccentAmber),
    LINK_BYPASS("Short Link Bypass", "Temukan URL tujuan tautan pendek", Icons.Default.Link, AccentEmerald)
}

@Composable
fun MainAppScreen(initialCrashLog: String? = null) {
    val context = LocalContext.current
    var crashLog by remember { mutableStateOf(initialCrashLog) }
    var currentTab by rememberSaveable { mutableStateOf(MainNavigationTab.DASHBOARD) }
    var selectedCategory by rememberSaveable { mutableStateOf<ToolCategory?>(null) }
    val navigationStateHolder = rememberSaveableStateHolder()

    var showDownloadManager by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showDownloadManager || selectedCategory != null || currentTab != MainNavigationTab.DASHBOARD) {
        when {
            showDownloadManager -> showDownloadManager = false
            selectedCategory != null -> selectedCategory = null
            else -> currentTab = MainNavigationTab.DASHBOARD
        }
    }

    val developerPreferences = remember { context.getSharedPreferences("idtools_developer_preferences", Context.MODE_PRIVATE) }
    var developerModeEnabled by remember { mutableStateOf(developerPreferences.getBoolean("dev_mode_enabled", false)) }
    var updateDialogVisible by remember { mutableStateOf(false) }
    var showDeveloperSettings by rememberSaveable { mutableStateOf(false) }\n    var showDownloadManager by rememberSaveable { mutableStateOf(false) }

    val appContent: @Composable () -> Unit = {
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas),
        containerColor = SlateCanvas,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ModernAppTopBar(
                currentTab = currentTab,
                selectedCategory = selectedCategory,
                showDownloadManager = showDownloadManager,
                onBackClicked = { if (showDownloadManager) showDownloadManager = false else selectedCategory = null },
                onDownloadManagerClicked = { showDownloadManager = true },
                onDeveloperSettingsClicked = { showDeveloperSettings = true }
            )
        },
        bottomBar = {
            if (!showDownloadManager) {
                ModernBottomNavigation(
                    currentTab = currentTab,
                    onTabSelected = { tab ->
                        triggerHaptic(context)
                        currentTab = tab
                    }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(SlateCanvas)
        ) {
            if (showDownloadManager) {
                GlobalDownloadManagerScreen()
            } else navigationStateHolder.SaveableStateProvider(key = "navigation-tab-${currentTab.name}") {
                when (currentTab) {
                    MainNavigationTab.DASHBOARD -> {
                        DeviceCommandCenterScreen(
                            onUpdateDialogVisibility = { updateDialogVisible = it }
                        )
                    }

                    MainNavigationTab.WEB_TO_APK -> {
                        WebToApkScreen()
                    }

                    MainNavigationTab.ALL_TOOLS -> {
                        val category = selectedCategory
                        if (category == null) {
                            navigationStateHolder.SaveableStateProvider(key = "toolkit-grid") {
                                ModernToolsGridScreen(onSelectCategory = { cat ->
                                    triggerHaptic(context)
                                    selectedCategory = cat
                                })
                            }
                        } else {
                            navigationStateHolder.SaveableStateProvider(key = "toolkit-${category.name}") {
                                when (category) {
                                    ToolCategory.TIKTOK -> TikTokDownloaderScreen()
                                    ToolCategory.WHATSAPP_STATUS -> WhatsAppStatusDownloaderScreen()
                                    ToolCategory.YOUTUBE -> YouTubeDownloaderScreen()
                                    ToolCategory.INSTAGRAM -> InstagramDownloaderScreen()
                                    ToolCategory.TERABOX -> TeraBoxDownloaderScreen()
                                    ToolCategory.UC_BROWSER -> UcBrowserDownloaderScreen()
                                    ToolCategory.QR_BARCODE -> QrBarcodeTools()
                                    ToolCategory.IMAGE -> ImageTools()
                                    ToolCategory.PDF -> PdfTools()
                                    ToolCategory.DATA_HASH -> DataHashTools()
                                    ToolCategory.NETWORK -> NetworkTools()
                                    ToolCategory.PRIVACY -> PrivacyTools()
                                    ToolCategory.MEDIA -> MediaTools()
                                    ToolCategory.LINK_BYPASS -> LinkBypassScreen()
                                }
                            }
                        }
                    }

                    MainNavigationTab.TERMINAL -> {
                        TerminalScreen()
                    }
                }
            }
        }
    }
    }

    if (developerModeEnabled && !updateDialogVisible && currentTab != MainNavigationTab.DASHBOARD) {
        SelectionContainer { appContent() }
    } else {
        // Global text selection is paused while the update dialog is visible.
        // The dialog provides an explicit copy action to avoid Compose dialog selection crashes.
        appContent()
    }

    if (crashLog != null) {
        AlertDialog(
            onDismissRequest = { crashLog = null },
            title = { Text("Log Crash Terdeteksi") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Aplikasi sebelumnya berhenti secara tidak normal. Log crash:")
                    Text(
                        text = crashLog.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 12,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Log crash iD-Tools", crashLog.orEmpty()))
                    Toast.makeText(context, "Log crash disalin", Toast.LENGTH_SHORT).show()
                }) { Text("Salin") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        CrashLogManager.delete(context)
                        crashLog = null
                        Toast.makeText(context, "Log crash dihapus", Toast.LENGTH_SHORT).show()
                    }) { Text("Hapus") }
                    TextButton(onClick = { crashLog = null }) { Text("Kembali") }
                }
            }
        )
    }

    if (showDeveloperSettings) {
        AlertDialog(
            onDismissRequest = { showDeveloperSettings = false },
            title = { Text("Mode Developer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Aktifkan seleksi teks di layar agar tulisan dapat disalin dengan tekan-tahan.")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Izinkan salin teks layar", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (developerModeEnabled) "Aktif • teks dapat diseleksi dan disalin"
                                else "Nonaktif • seleksi teks standar dimatikan",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = developerModeEnabled,
                            onCheckedChange = { enabled ->
                                developerModeEnabled = enabled
                                developerPreferences.edit().putBoolean("dev_mode_enabled", enabled).apply()
                                android.widget.Toast.makeText(
                                    context,
                                    if (enabled) "Mode Dev aktif. Teks layar dapat diseleksi dan disalin."
                                    else "Mode Dev nonaktif.",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDeveloperSettings = false }) { Text("Tutup") }
            }
        )
    }
}

@Composable
fun ModernAppTopBar(
    currentTab: MainNavigationTab,
    selectedCategory: ToolCategory?,
    showDownloadManager: Boolean,
    onBackClicked: () -> Unit,
    onDownloadManagerClicked: () -> Unit,
    onDeveloperSettingsClicked: () -> Unit
) {
    Surface(
        color = SlateCanvas,
        tonalElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectedCategory != null) {
                    IconButton(onClick = onBackClicked, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                } else {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(SlateSurface)
                            .border(1.dp, SlateBorder, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_app_logo),
                            contentDescription = "App Icon",
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                }

                Column {
                    Text(
                        text = if (showDownloadManager) "Download Manager" else selectedCategory?.label ?: "iD-Tools Dev14",
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "dev.andikune.iottools",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!showDownloadManager && selectedCategory == null) {
                    IconButton(onClick = onDownloadManagerClicked, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Download, contentDescription = "Download Manager", tint = TextSecondary)
                    }
                }
                IconButton(
                    onClick = onDeveloperSettingsClicked,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Pengaturan Mode Developer",
                        tint = TextSecondary
                    )
                }
                // Status Pill
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(AccentEmeraldSoft)
                    .border(1.dp, AccentEmerald.copy(alpha = 0.4f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(AccentEmerald)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "v1.4 Pro",
                    style = MaterialTheme.typography.labelSmall,
                    color = AccentEmerald,
                    fontWeight = FontWeight.SemiBold
                )
                }
            }
        }
    }
}

private fun toolTitleAccent(category: ToolCategory): Color = when (category) {
    ToolCategory.TIKTOK -> Color(0xFFE99AB8)       // matte pink
    ToolCategory.WHATSAPP_STATUS -> Color(0xFFE5CF83) // matte yellow
    ToolCategory.YOUTUBE -> Color(0xFFE69A91)      // matte coral
    ToolCategory.INSTAGRAM -> Color(0xFFC4A6E8)     // matte lilac
    ToolCategory.TERABOX -> Color(0xFF8FC9E8)      // matte sky
    ToolCategory.UC_BROWSER -> Color(0xFF9DCDBF)   // matte mint
    ToolCategory.QR_BARCODE -> Color(0xFFE8B77F)   // matte amber
    ToolCategory.IMAGE -> Color(0xFFA9C5E8)        // matte blue
    ToolCategory.PDF -> Color(0xFFE5A9A9)           // matte rose
    ToolCategory.DATA_HASH -> Color(0xFFB5D29A)    // matte lime
    ToolCategory.NETWORK -> Color(0xFF9EC7D8)      // matte teal
    ToolCategory.PRIVACY -> Color(0xFFC0A9D9)      // matte violet
    ToolCategory.MEDIA -> Color(0xFFE5C18B)        // matte sand
    ToolCategory.LINK_BYPASS -> Color(0xFF9BCBB0)  // matte green
}

@Composable
fun ModernToolsGridScreen(onSelectCategory: (ToolCategory) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(16.dp)
    ) {
        CyberTerminalHeader(
            title = "All-in-One Toolkit",
            subtitle = "14 Modul Utilitas & Media Downloader Pro",
            statusText = "READY",
            statusColor = AccentEmerald
        )

        Spacer(modifier = Modifier.height(14.dp))

        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(2),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(ToolCategory.values().size) { idx ->
                val cat = ToolCategory.values()[idx]
                Surface(
                    onClick = { onSelectCategory(cat) },
                    shape = RoundedCornerShape(14.dp),
                    color = SlateElevated,
                    border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorder),
                    tonalElevation = 2.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(92.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(cat.color.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = cat.icon,
                                contentDescription = cat.label,
                                tint = cat.color,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.Center
                        ) {
                            val titleWords = cat.label.trim().split(Regex("\\s+"), limit = 3)
                            val titleAccent = toolTitleAccent(cat)
                            Text(
                                text = buildAnnotatedString {
                                    if (titleWords.isNotEmpty()) {
                                        append(titleWords.first())
                                        if (titleWords.size > 1) {
                                            append(" ")
                                            withStyle(SpanStyle(color = titleAccent)) {
                                                append(titleWords[1])
                                            }
                                            if (titleWords.size > 2) {
                                                append(" ")
                                                append(titleWords.drop(2).joinToString(" "))
                                            }
                                        }
                                    }
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                                maxLines = 2
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = cat.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                                fontSize = 6.sp,
                                lineHeight = 7.sp,
                                maxLines = 3,
                                softWrap = true
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ModernBottomNavigation(
    currentTab: MainNavigationTab,
    onTabSelected: (MainNavigationTab) -> Unit
) {
    Surface(
        color = SlateElevated,
        tonalElevation = 4.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, SlateBorderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            MainNavigationTab.values().forEach { tab ->
                val selected = currentTab == tab
                val tint = if (selected) PrimaryIndigoLight else TextMuted
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(9.dp))
                        .clickable { onTabSelected(tab) }
                        .padding(vertical = 3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = tint,
                        modifier = Modifier.size(19.dp)
                    )
                    Spacer(modifier = Modifier.height(1.dp))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = tint,
                        fontSize = 9.sp,
                        lineHeight = 11.sp,
                        maxLines = 1,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

private fun triggerHaptic(context: Context) {
    try {
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator?.vibrate(VibrationEffect.createOneShot(15, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator?.vibrate(15)
        }
    } catch (_: Exception) {}
}
