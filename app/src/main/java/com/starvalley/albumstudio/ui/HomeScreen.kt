package com.starvalley.albumstudio.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.starvalley.albumstudio.ImagePipeline
import com.starvalley.albumstudio.ImagePipeline.FitMode
import com.starvalley.albumstudio.PatchManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val QQ_GROUP = "311413653"
private const val AUTHOR = "艾"

@Composable
fun HomeScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var source by remember { mutableStateOf<Bitmap?>(null) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var mode by remember { mutableStateOf(FitMode.BLUR_EDGE) }
    var busy by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf("") }
    var rootOk by remember { mutableStateOf<Boolean?>(null) }
    var gameOk by remember { mutableStateOf<Boolean?>(null) }
    var injectOn by remember { mutableStateOf(false) }
    var sessionInjected by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }
    var compatMode by remember { mutableStateOf(false) }
    var pickedName by remember { mutableStateOf("") }
    var watching by remember { mutableStateOf(false) }

    fun refreshStatus() {
        scope.launch(Dispatchers.IO) {
            val root = PatchManager.hasRoot()
            val game = PatchManager.isGameInstalled()
            val wrap = PatchManager.currentWrap()
            withContext(Dispatchers.Main) {
                rootOk = root
                gameOk = game
                injectOn = wrap.isNotBlank() || sessionInjected
                watching = game && PatchManager.isGameRunning()
            }
        }
    }

    fun rebuildPreview(bitmap: Bitmap?, m: FitMode) {
        if (bitmap == null) {
            preview = null
            return
        }
        scope.launch(Dispatchers.Default) {
            val p = ImagePipeline.previewBitmap(bitmap, m)
            withContext(Dispatchers.Main) { preview = p }
        }
    }

    LaunchedEffect(Unit) { refreshStatus() }

    // 游戏进程监控：退出后自动停止注入并刷新状态
    LaunchedEffect(watching) {
        if (!watching) return@LaunchedEffect
        while (true) {
            delay(2000)
            val alive = withContext(Dispatchers.IO) { PatchManager.isGameRunning() }
            if (!alive) {
                withContext(Dispatchers.IO) {
                    PatchManager.clearWrap()
                }
                sessionInjected = false
                watching = false
                injectOn = false
                refreshStatus()
                snackbar.showSnackbar("游戏已关闭，注入已停止")
                break
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        busyText = "读取图片…"
        pickedName = uri.lastPathSegment?.substringAfterLast('/') ?: ""
        scope.launch(Dispatchers.IO) {
            val bmp = ImagePipeline.decode(context.contentResolver, uri)
            withContext(Dispatchers.Main) {
                busy = false
                if (bmp == null) {
                    scope.launch { snackbar.showSnackbar("图片读取失败") }
                } else {
                    source?.recycle()
                    source = bmp
                    rebuildPreview(bmp, mode)
                }
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.surface,
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            Spacer(Modifier.height(28.dp))
            Text(
                "相册自定义",
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(20.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1639f / 703f)
                        .clip(RoundedCornerShape(32.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    val p = preview
                    if (p != null) {
                        Image(
                            bitmap = p.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(56.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (pickedName.isNotBlank()) {
                Text(
                    pickedName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            Spacer(Modifier.height(16.dp))

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = mode == FitMode.BLUR_EDGE,
                    onClick = {
                        mode = FitMode.BLUR_EDGE
                        rebuildPreview(source, mode)
                    },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("模糊边", maxLines = 1, softWrap = false) }
                SegmentedButton(
                    selected = mode == FitMode.COVER_FILL,
                    onClick = {
                        mode = FitMode.COVER_FILL
                        rebuildPreview(source, mode)
                    },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text("裁满画幅", maxLines = 1, softWrap = false) }
            }

            Spacer(Modifier.height(20.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(
                    onClick = { picker.launch(arrayOf("image/*")) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("选择图片", maxLines = 1, softWrap = false)
                }
                Button(
                    onClick = {
                        val bmp = source ?: run {
                            scope.launch { snackbar.showSnackbar("请先选择图片") }
                            return@Button
                        }
                        busy = true
                        busyText = "生成载荷…"
                        scope.launch(Dispatchers.IO) {
                            val payloadDir = java.io.File(context.cacheDir, "payload")
                            val payloads = ImagePipeline.buildPayloads(bmp, mode, payloadDir)
                            val meta = ImagePipeline.buildMaster(bmp, mode, payloadDir)
                            val res = PatchManager.apply(context, payloads, meta, compatMode)
                            withContext(Dispatchers.Main) {
                                busy = false
                                snackbar.showSnackbar(res.message)
                                if (res.detail.isNotBlank()) logText = res.detail
                                if (res.ok) {
                                    sessionInjected = true
                                    injectOn = true
                                    watching = true
                                }
                                refreshStatus()
                            }
                        }
                    },
                    enabled = !busy && source != null,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("应用并启动", maxLines = 1, softWrap = false)
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { PatchManager.disable() }
                            sessionInjected = false
                            injectOn = false
                            snackbar.showSnackbar(r.message)
                            refreshStatus()
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Filled.Refresh, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "关闭注入",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val t = withContext(Dispatchers.IO) { PatchManager.readLog() }
                            logText = t.ifBlank { "（暂无日志）" }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                ) {
                    Text(
                        "注入日志",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val t = withContext(Dispatchers.IO) { PatchManager.diagnose() }
                            logText = t
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                ) {
                    Text(
                        "诊断",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                Switch(checked = compatMode, onCheckedChange = { compatMode = it })
                Spacer(Modifier.width(10.dp))
                Text("兼容模式", style = MaterialTheme.typography.bodyMedium)
            }

            if (busy) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(busyText, style = MaterialTheme.typography.bodyMedium)
                }
            }

            Spacer(Modifier.height(16.dp))

            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    StatusRow("Root 权限", rootOk == true, rootOk == null, if (rootOk == true) "已授权" else null)
                    StatusRow("游戏已安装", gameOk == true, gameOk == null, if (gameOk == true) "已安装" else null)
                    StatusRow(
                        label = "注入属性",
                        ok = injectOn,
                        unknown = !injectOn,
                        value = if (injectOn) "已注入（本次启动）" else "未开启",
                    )
                }
            }

            if (logText.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        logText.take(4000),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            Spacer(Modifier.height(28.dp))

            // 作者 & QQ 群
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "作者 $AUTHOR",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "QQ群: $QQ_GROUP",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { openQqGroup(context) }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

private fun openQqGroup(context: android.content.Context) {
    val schemes = listOf(
        "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=$QQ_GROUP&card_type=group&source=qrcode",
        "mqq://card/show_pslcard?src_type=internal&version=1&uin=$QQ_GROUP&card_type=group",
    )
    for (s in schemes) {
        try {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse(s)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(i)
            return
        } catch (_: Exception) {
        }
    }
    try {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse("mqq://")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(i)
    } catch (_: Exception) {
    }
}

@Composable
private fun StatusRow(label: String, ok: Boolean, unknown: Boolean, value: String? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 6.dp),
    ) {
        Icon(
            imageVector = when {
                unknown -> Icons.Filled.Refresh
                ok -> Icons.Filled.CheckCircle
                else -> Icons.Filled.Warning
            },
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = when {
                unknown -> MaterialTheme.colorScheme.onSurfaceVariant
                ok -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.error
            },
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (value != null) {
                Text(
                    value,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
