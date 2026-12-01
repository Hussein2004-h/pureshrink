package com.pureshrink.compressor.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pureshrink.compressor.engine.OnDevicePdfCompressor
import com.pureshrink.compressor.engine.OnDeviceVideoCompressor
import com.pureshrink.compressor.engine.ServerCompressionClient
import com.pureshrink.compressor.model.CompressionUiState
import com.pureshrink.compressor.model.ExecutionEngine
import com.pureshrink.compressor.model.MediaKind
import com.pureshrink.compressor.model.QualityMode
import com.pureshrink.compressor.model.SelectedFileInfo
import com.pureshrink.compressor.util.FileHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

private val BgDark = Color(0xFF090E1A)
private val CardDark = Color(0xFF131B2E)
private val CardBorder = Color(0xFF23304C)
private val EmeraldAccent = Color(0xFF10B981)
private val CyanAccent = Color(0xFF38BDF8)
private val TextPrimary = Color(0xFFF1F5F9)
private val TextMuted = Color(0xFF94A3B8)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PureShrinkScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("pureshrink_prefs", Context.MODE_PRIVATE) }

    val videoCompressor = remember { OnDeviceVideoCompressor(context) }
    val pdfCompressor = remember { OnDevicePdfCompressor(context) }
    val serverClient = remember { ServerCompressionClient(context) }

    var mediaKind by remember { mutableStateOf(MediaKind.VIDEO) }
    var executionEngine by remember { mutableStateOf(ExecutionEngine.ON_DEVICE) }
    var qualityMode by remember { mutableStateOf(QualityMode.VISUALLY_LOSSLESS) }
    var selectedFile by remember { mutableStateOf<SelectedFileInfo?>(null) }
    var uiState by remember { mutableStateOf<CompressionUiState>(CompressionUiState.Idle) }
    var activeJob by remember { mutableStateOf<Job?>(null) }

    var serverUrl by remember {
        mutableStateOf(prefs.getString("server_url", "http://10.109.171.177:8787") ?: "http://10.109.171.177:8787")
    }
    var useLiveWebMode by remember {
        mutableStateOf(prefs.getBoolean("use_live_web_mode", true))
    }
    var showServerDialog by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            selectedFile = FileHelper.inspectUri(context, uri, mediaKind)
            uiState = CompressionUiState.Idle
        }
    }

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Scaffold(
            containerColor = BgDark,
            topBar = {
                CenterAlignedTopAppBar(
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = BgDark,
                        titleContentColor = TextPrimary
                    ),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Compress,
                                contentDescription = null,
                                tint = EmeraldAccent,
                                modifier = Modifier.size(26.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("PureShrink", fontWeight = FontWeight.Bold, fontSize = 19.sp)
                                Text("ضغط هجين مع حفظ الجودة", fontSize = 11.sp, color = TextMuted)
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { showServerDialog = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = "إعدادات السيرفر",
                                tint = CyanAccent
                            )
                        }
                    }
                )
            }
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        true to "النسخة الحية (تحديث تلقائي)",
                        false to "محلي (بدون إنترنت)"
                    ).forEach { (isWeb, label) ->
                        val selected = useLiveWebMode == isWeb
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = uiState !is CompressionUiState.Running) {
                                    useLiveWebMode = isWeb
                                    prefs.edit().putBoolean("use_live_web_mode", isWeb).apply()
                                },
                            color = if (selected) CyanAccent.copy(alpha = 0.16f) else CardDark,
                            border = BorderStroke(1.dp, if (selected) CyanAccent else CardBorder),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Box(
                                modifier = Modifier.padding(vertical = 9.dp, horizontal = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) TextPrimary else TextMuted,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                if (useLiveWebMode) {
                    WebWrapperScreen(serverUrl = serverUrl)
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                // 1. Media Kind Selector
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MediaKind.entries.forEach { kind ->
                        val isSelected = mediaKind == kind
                        val icon = if (kind == MediaKind.VIDEO) Icons.Rounded.VideoFile else Icons.Rounded.PictureAsPdf
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(enabled = uiState !is CompressionUiState.Running) {
                                    if (mediaKind != kind) {
                                        mediaKind = kind
                                        selectedFile = null
                                        uiState = CompressionUiState.Idle
                                        if (kind == MediaKind.PDF && qualityMode == QualityMode.ULTRA_HEVC) {
                                            qualityMode = QualityMode.VISUALLY_LOSSLESS
                                        }
                                    }
                                },
                            color = if (isSelected) EmeraldAccent.copy(alpha = 0.16f) else CardDark,
                            border = BorderStroke(
                                1.5.dp,
                                if (isSelected) EmeraldAccent else CardBorder
                            ),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 14.dp, horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (isSelected) EmeraldAccent else TextMuted
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = kind.labelAr,
                                    color = if (isSelected) TextPrimary else TextMuted,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                )
                            }
                        }
                    }
                }

                // 2. File Picker Card
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = uiState !is CompressionUiState.Running) {
                            filePicker.launch(arrayOf(mediaKind.mimeFilter))
                        },
                    colors = CardDefaults.cardColors(containerColor = CardDark),
                    border = BorderStroke(1.dp, if (selectedFile != null) CyanAccent.copy(alpha = 0.5f) else CardBorder),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(CyanAccent.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FolderOpen,
                                contentDescription = null,
                                tint = CyanAccent
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = selectedFile?.name ?: "اضغط لاختيار ${mediaKind.labelAr}",
                                color = TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = selectedFile?.let {
                                    "الحجم الأصلي: ${FileHelper.formatBytes(it.sizeBytes)}"
                                } ?: "يدعم جميع ملفات ${mediaKind.labelAr} على جهازك",
                                color = TextMuted,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                // 3. Execution Engine (Hybrid)
                SectionTitle("مكان المعالجة (الوضع الهجين)")
                ExecutionEngine.entries.forEach { engine ->
                    val selected = executionEngine == engine
                    val icon = if (engine == ExecutionEngine.ON_DEVICE) {
                        Icons.Rounded.PhoneAndroid
                    } else {
                        Icons.Rounded.CloudUpload
                    }
                    OptionCard(
                        title = engine.labelAr,
                        subtitle = if (engine == ExecutionEngine.SERVER_HYBRID) {
                            "${engine.subtitleAr}\nالسيرفر: $serverUrl"
                        } else {
                            engine.subtitleAr
                        },
                        selected = selected,
                        accent = CyanAccent,
                        icon = icon,
                        enabled = uiState !is CompressionUiState.Running,
                        onClick = { executionEngine = engine }
                    )
                }

                // 4. Quality Mode
                SectionTitle("مستوى الضغط والجودة")
                val availableModes = QualityMode.entries.filter {
                    mediaKind == MediaKind.VIDEO || it != QualityMode.ULTRA_HEVC
                }
                availableModes.forEach { mode ->
                    val selected = qualityMode == mode
                    OptionCard(
                        title = mode.labelAr,
                        subtitle = mode.descriptionAr,
                        selected = selected,
                        accent = EmeraldAccent,
                        icon = null,
                        enabled = uiState !is CompressionUiState.Running,
                        onClick = { qualityMode = mode }
                    )
                }

                // 5. Action Button
                val isRunning = uiState is CompressionUiState.Running
                Button(
                    onClick = {
                        val fileInfo = selectedFile ?: return@Button
                        val uri = Uri.parse(fileInfo.uriString)
                        activeJob?.cancel()
                        activeJob = scope.launch {
                            uiState = CompressionUiState.Running(0.02f, "بدء العملية...")
                            try {
                                val result = if (executionEngine == ExecutionEngine.SERVER_HYBRID) {
                                    serverClient.compress(
                                        serverBaseUrl = serverUrl,
                                        inputUri = uri,
                                        originalName = fileInfo.name,
                                        originalSizeHint = fileInfo.sizeBytes,
                                        kind = fileInfo.kind,
                                        qualityMode = qualityMode
                                    ) { p, msg ->
                                        uiState = CompressionUiState.Running(p, msg)
                                    }
                                } else {
                                    if (fileInfo.kind == MediaKind.VIDEO) {
                                        videoCompressor.compress(
                                            inputUri = uri,
                                            originalName = fileInfo.name,
                                            originalSizeHint = fileInfo.sizeBytes,
                                            qualityMode = qualityMode
                                        ) { p, msg ->
                                            uiState = CompressionUiState.Running(p, msg)
                                        }
                                    } else {
                                        pdfCompressor.compress(
                                            inputUri = uri,
                                            originalName = fileInfo.name,
                                            originalSizeHint = fileInfo.sizeBytes,
                                            qualityMode = qualityMode
                                        ) { p, msg ->
                                            uiState = CompressionUiState.Running(p, msg)
                                        }
                                    }
                                }
                                uiState = CompressionUiState.Success(result)
                            } catch (t: Throwable) {
                                uiState = CompressionUiState.Error(
                                    t.localizedMessage ?: "حدث خطأ غير متوقع أثناء الضغط"
                                )
                            }
                        }
                    },
                    enabled = selectedFile != null && !isRunning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldAccent,
                        contentColor = Color(0xFF04130D),
                        disabledContainerColor = Color(0xFF1E293B),
                        disabledContentColor = TextMuted
                    )
                ) {
                    Icon(Icons.Rounded.Compress, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isRunning) "جاري الضغط..." else "ابدأ الضغط الآن",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }

                // 6. Progress / Result / Error
                AnimatedVisibility(visible = uiState is CompressionUiState.Running) {
                    val running = uiState as? CompressionUiState.Running
                    if (running != null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = CardDark),
                            border = BorderStroke(1.dp, CardBorder),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(running.statusMessage, color = TextPrimary, fontSize = 13.sp)
                                    Text(
                                        "${(running.progress * 100).toInt()}%",
                                        color = EmeraldAccent,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                }
                                Spacer(modifier = Modifier.height(10.dp))
                                LinearProgressIndicator(
                                    progress = { running.progress.coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(8.dp)),
                                    color = EmeraldAccent,
                                    trackColor = Color(0xFF1E293B)
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        activeJob?.cancel()
                                        uiState = CompressionUiState.Idle
                                    },
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    Text("إلغاء", color = Color(0xFFF87171))
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = uiState is CompressionUiState.Error) {
                    val err = uiState as? CompressionUiState.Error
                    if (err != null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF2B141A)),
                            border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = Color(0xFFF87171)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(err.message, color = Color(0xFFFECACA), fontSize = 13.sp)
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = uiState is CompressionUiState.Success) {
                    val success = uiState as? CompressionUiState.Success
                    if (success != null) {
                        val res = success.result
                        Card(
                            colors = CardDefaults.cardColors(containerColor = CardDark),
                            border = BorderStroke(1.5.dp, EmeraldAccent.copy(alpha = 0.7f)),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(EmeraldAccent.copy(alpha = 0.12f), Color.Transparent)
                                        )
                                    )
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = EmeraldAccent
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (res.alreadyOptimized) {
                                            "الملف مضغوط مسبقاً بأفضل حجم ممكن"
                                        } else {
                                            "تم توفير ${String.format(Locale.US, "%.1f", res.savedPercent)}% من المساحة!"
                                        },
                                        color = TextPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 16.sp
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    StatBox("الحجم الأصلي", FileHelper.formatBytes(res.originalSizeBytes))
                                    StatBox("الحجم الجديد", FileHelper.formatBytes(res.compressedSizeBytes), EmeraldAccent)
                                    StatBox("الوقت", "${String.format(Locale.US, "%.1f", res.durationMs / 1000.0)} ث")
                                }

                                Text(
                                    text = "المحرك: ${res.engineUsed}",
                                    color = TextMuted,
                                    fontSize = 11.sp
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilledTonalButton(
                                        onClick = {
                                            runCatching {
                                                FileHelper.saveToDownloads(
                                                    context,
                                                    res.outputFile,
                                                    res.outputFileName,
                                                    res.mimeType
                                                )
                                            }.onSuccess { savedPath ->
                                                Toast.makeText(context, "تم الحفظ في: $savedPath", Toast.LENGTH_LONG).show()
                                            }.onFailure { e ->
                                                Toast.makeText(context, e.localizedMessage ?: "فشل الحفظ", Toast.LENGTH_LONG).show()
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = EmeraldAccent.copy(alpha = 0.2f),
                                            contentColor = EmeraldAccent
                                        )
                                    ) {
                                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("حفظ", fontSize = 13.sp)
                                    }

                                    OutlinedButton(
                                        onClick = { FileHelper.shareFile(context, res.outputFile, res.mimeType) },
                                        modifier = Modifier.weight(1f),
                                        border = BorderStroke(1.dp, CardBorder)
                                    ) {
                                        Icon(Icons.Rounded.Share, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("مشاركة", color = TextPrimary, fontSize = 13.sp)
                                    }

                                    OutlinedButton(
                                        onClick = { FileHelper.openFile(context, res.outputFile, res.mimeType) },
                                        modifier = Modifier.weight(1f),
                                        border = BorderStroke(1.dp, CardBorder)
                                    ) {
                                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, tint = TextMuted, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("فتح", color = TextPrimary, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }

        if (showServerDialog) {
            ServerSettingsDialog(
                initialUrl = serverUrl,
                onDismiss = { showServerDialog = false },
                onSave = { newUrl ->
                    val cleaned = newUrl.trim().trimEnd('/')
                    serverUrl = cleaned
                    prefs.edit().putString("server_url", cleaned).apply()
                    showServerDialog = false
                },
                onTest = { urlToTest -> serverClient.testHealth(urlToTest) }
            )
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        color = TextMuted,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp
    )
}

@Composable
private fun OptionCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    accent: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) accent.copy(alpha = 0.12f) else CardDark
        ),
        border = BorderStroke(1.2.dp, if (selected) accent else CardBorder),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) accent else TextMuted,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = TextMuted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
        }
    }
}

@Composable
private fun StatBox(label: String, value: String, valueColor: Color = TextPrimary) {
    Column {
        Text(label, color = TextMuted, fontSize = 11.sp)
        Text(value, color = valueColor, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

@Composable
private fun ServerSettingsDialog(
    initialUrl: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onTest: suspend (String) -> Result<String>
) {
    val scope = rememberCoroutineScope()
    var urlInput by remember { mutableStateOf(initialUrl) }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardDark,
        titleContentColor = TextPrimary,
        textContentColor = TextMuted,
        title = { Text("إعدادات سيرفر الضغط الهجين", fontWeight = FontWeight.Bold, fontSize = 17.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "شغّل ملف run_server.bat على الكمبيوتر، ثم اكتب عنوان الـ IP الظاهر لك هنا (يجب أن يكون الهاتف والكمبيوتر على نفس شبكة Wi-Fi).",
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    label = { Text("عنوان السيرفر") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        isTesting = true
                        testStatus = "جاري فحص الاتصال..."
                        scope.launch {
                            val res = onTest(urlInput)
                            testStatus = res.fold(
                                onSuccess = { it },
                                onFailure = { "فشل الاتصال: ${it.localizedMessage}" }
                            )
                            isTesting = false
                        }
                    },
                    enabled = !isTesting,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("فحص الاتصال بالسيرفر", color = CyanAccent)
                }
                if (testStatus != null) {
                    Text(
                        text = testStatus!!,
                        fontSize = 12.sp,
                        color = if (testStatus!!.startsWith("متصل")) EmeraldAccent else Color(0xFFF87171)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(urlInput) },
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent, contentColor = Color.Black)
            ) {
                Text("حفظ", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إلغاء", color = TextMuted)
            }
        }
    )
}
