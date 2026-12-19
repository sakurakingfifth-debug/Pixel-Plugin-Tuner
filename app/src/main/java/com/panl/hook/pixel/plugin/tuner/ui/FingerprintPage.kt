package com.panl.hook.pixel.plugin.tuner.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panl.hook.pixel.plugin.tuner.R
import com.panl.hook.pixel.plugin.tuner.data.FingerprintCustomStyle
import com.panl.hook.pixel.plugin.tuner.data.FingerprintSettings
import com.panl.hook.pixel.plugin.tuner.data.FingerprintStyleImporter
import com.panl.hook.pixel.plugin.tuner.data.FingerprintStyleRenderer
import com.panl.hook.pixel.plugin.tuner.data.FingerprintStyleSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Fingerprint-related appearance options. More fingerprint entries can be
 * added to this page's option list later.
 */
@Composable
internal fun FingerprintPage(
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val language = LocalAppLanguage.current
    val scope = rememberCoroutineScope()
    var whiteBackgroundEnabled by remember { mutableStateOf(true) }
    var customStyle by remember { mutableStateOf<FingerprintCustomStyle?>(null) }
    var customSize by remember {
        mutableFloatStateOf(FingerprintStyleRenderer.ICON_SIZE_PX.toFloat())
    }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var styleBusy by remember { mutableStateOf(false) }
    var textDialogOpen by remember { mutableStateOf(false) }
    var draftText by remember { mutableStateOf("") }
    var sizeDialogOpen by remember { mutableStateOf(false) }
    var draftSize by remember { mutableStateOf("") }
    var sizeInputError by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        whiteBackgroundEnabled = withContext(Dispatchers.IO) {
            FingerprintSettings.read(context)
        }
        customStyle = withContext(Dispatchers.IO) {
            FingerprintStyleSettings.read(context)
        }
        customSize = withContext(Dispatchers.IO) {
            FingerprintStyleSettings.readSize(context)
        }.toFloat()
        loaded = true
    }
    fun showMessage(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }
    fun showError(error: Throwable) {
        val reason = error.message ?: translate(language, "未知错误")
        val message = translate(
            language,
            "操作失败：%s",
            localizeDataMessage(language, reason),
        )
        showMessage(message)
    }
    fun changeWhiteBackground(enable: Boolean) {
        if (busy || !loaded) return
        val previous = whiteBackgroundEnabled
        whiteBackgroundEnabled = enable
        busy = true
        scope.launch {
            val result = FingerprintSettings.setEnabled(context, enable)
            busy = false
            if (result.isFailure) {
                whiteBackgroundEnabled = previous
                result.exceptionOrNull()?.let(::showError)
            }
        }
    }
    fun saveStyle(style: FingerprintCustomStyle) {
        if (styleBusy || !loaded) return
        styleBusy = true
        scope.launch {
            val result = FingerprintStyleSettings.save(context, style)
            styleBusy = false
            if (result.isSuccess) {
                customStyle = style
                textDialogOpen = false
            } else {
                result.exceptionOrNull()?.let(::showError)
            }
        }
    }
    fun applyTextStyle() {
        if (styleBusy || !loaded) return
        val text = draftText
        if (!isSingleGrapheme(text)) {
            showMessage(translate(language, "请输入单个汉字、英文字母或 emoji"))
            return
        }
        saveStyle(FingerprintCustomStyle.Text(text))
    }
    fun restoreDefaultStyle() {
        if (styleBusy || !loaded) return
        styleBusy = true
        scope.launch {
            val result = FingerprintStyleSettings.clear(context)
            if (result.isSuccess) {
                customStyle = null
                // Restoring the custom style is independent from the fingerprint
                // white-background preference. Re-publish the current background
                // value explicitly so SystemUI keeps the user's choice instead
                // of falling back to its stock default.
                if (!busy) {
                    FingerprintSettings.setEnabled(context, whiteBackgroundEnabled)
                }
            } else {
                result.exceptionOrNull()?.let(::showError)
            }
            styleBusy = false
        }
    }
    fun commitCustomSize(sizePx: Int, onSaved: () -> Unit = {}) {
        if (styleBusy || !loaded) return
        val boundedSize = sizePx.coerceIn(
            FingerprintStyleRenderer.MIN_ICON_SIZE_PX,
            FingerprintStyleRenderer.MAX_ICON_SIZE_PX,
        )
        styleBusy = true
        scope.launch {
            val result = FingerprintStyleSettings.saveSize(context, boundedSize)
            styleBusy = false
            if (result.isSuccess) {
                customSize = boundedSize.toFloat()
                onSaved()
            } else {
                result.exceptionOrNull()?.let(::showError)
            }
        }
    }
    fun saveCustomSize(value: Float) {
        commitCustomSize(value.roundToInt())
    }
    fun applyCustomSizeDraft() {
        if (styleBusy || !loaded) return
        val sizePx = draftSize.toIntOrNull()
        if (sizePx == null ||
            sizePx < FingerprintStyleRenderer.MIN_ICON_SIZE_PX ||
            sizePx > FingerprintStyleRenderer.MAX_ICON_SIZE_PX
        ) {
            sizeInputError = true
            return
        }
        sizeInputError = false
        commitCustomSize(sizePx) { sizeDialogOpen = false }
    }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null || styleBusy || !loaded) return@rememberLauncherForActivityResult
        styleBusy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val style = FingerprintStyleImporter.importImage(context, uri).getOrThrow()
                    FingerprintStyleSettings.save(context, style).getOrThrow()
                    style
                }
            }
            styleBusy = false
            if (result.isSuccess) {
                customStyle = result.getOrThrow()
            } else {
                result.exceptionOrNull()?.let(::showError)
            }
        }
    }
    val interactive = loaded && !busy

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            PageHeader(
                title = "指纹",
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        val scheme = MaterialTheme.colorScheme
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = innerPadding.calculateStartPadding(layoutDirection),
                    top = innerPadding.calculateTopPadding(),
                    end = innerPadding.calculateEndPadding(layoutDirection),
                ),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 32.dp + innerPadding.calculateBottomPadding(),
            ),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            item(key = "fingerprint_style_title") {
                Text(
                    text = tr("自定义指纹样式"),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
                    fontWeight = FontWeight.Bold,
                    color = scheme.primary,
                    modifier = Modifier.padding(start = 10.dp, top = 8.dp),
                )
            }
            item(key = "fingerprint_style_card") {
                FingerprintStyleCard(
                    style = customStyle,
                    summary = when (val style = customStyle) {
                        null -> tr("当前：系统默认")
                        is FingerprintCustomStyle.Text -> tr("当前：文字 %s", style.text)
                        is FingerprintCustomStyle.Image -> tr("当前：自定义图片")
                    },
                    previewTint = scheme.onSurfaceVariant.toArgb(),
                    sizePx = customSize.roundToInt(),
                    enabled = loaded,
                    busy = styleBusy,
                    onSizeChange = {
                        if (!styleBusy) customSize = it
                    },
                    onSizeChangeFinished = { saveCustomSize(customSize) },
                    onCustomSize = {
                        if (!styleBusy && loaded) {
                            draftSize = customSize.roundToInt().toString()
                            sizeInputError = false
                            sizeDialogOpen = true
                        }
                    },
                    onEditText = {
                        if (!styleBusy && loaded) {
                            draftText = (customStyle as? FingerprintCustomStyle.Text)?.text.orEmpty()
                            textDialogOpen = true
                        }
                    },
                    onPickImage = {
                        if (!styleBusy && loaded) {
                            imagePicker.launch(arrayOf("image/*", "image/svg+xml"))
                        }
                    },
                    onRestore = ::restoreDefaultStyle,
                )
            }
            item(key = "fingerprint_intro") {
                Text(
                    text = tr("指纹识别界面选项"),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            item(key = "fingerprint_background_switch") {
                val cardShape = RoundedCornerShape(40.dp)
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .toggleable(
                            value = whiteBackgroundEnabled,
                            enabled = interactive,
                            role = Role.Switch,
                            onValueChange = ::changeWhiteBackground,
                        ),
                    shape = cardShape,
                    colors = CardDefaults.cardColors(
                        containerColor = scheme.surfaceContainerLow,
                        contentColor = scheme.onSurface,
                        disabledContainerColor = scheme.surfaceContainerLow,
                        disabledContentColor = scheme.onSurface.copy(alpha = 0.5f),
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tr("指纹白色背景"),
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontSize = 19.sp,
                                    lineHeight = 25.sp,
                                ),
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(1.dp))
                            Text(
                                text = tr("关闭后，指纹识别时不再显示白色背景"),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                ),
                                color = scheme.onSurfaceVariant.copy(
                                    alpha = if (interactive) 0.78f else 0.5f,
                                ),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        SettingSwitch(
                            checked = whiteBackgroundEnabled,
                            enabled = loaded,
                            busy = busy,
                        )
                    }
                }
            }
        }
    }

    if (textDialogOpen) {
        TunerDialog(
            iconRes = R.drawable.ic_fingerprint,
            title = tr("自定义指纹文字"),
            message = tr("请输入单个汉字、英文字母或 emoji"),
            onDismissRequest = {
                if (!styleBusy) textDialogOpen = false
            },
            content = {
                OutlinedTextField(
                    value = draftText,
                    onValueChange = {
                        if (it.length <= 32) draftText = it
                    },
                    singleLine = true,
                    enabled = !styleBusy,
                    label = { Text(tr("指纹文字")) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            actions = {
                TunerDialogActionButton(
                    label = tr("应用"),
                    enabled = !styleBusy,
                    onClick = ::applyTextStyle,
                )
                TunerDialogActionButton(
                    label = tr("取消"),
                    enabled = !styleBusy,
                    onClick = { textDialogOpen = false },
                )
            },
        )
    }
    if (sizeDialogOpen) {
        TunerDialog(
            iconRes = R.drawable.ic_fingerprint,
            title = tr("自定义指纹大小"),
            message = tr("请输入 10 到 400 之间的整数（px）"),
            onDismissRequest = {
                if (!styleBusy) sizeDialogOpen = false
            },
            content = {
                OutlinedTextField(
                    value = draftSize,
                    onValueChange = { value ->
                        draftSize = value.filter { it in '0'..'9' }.take(3)
                        sizeInputError = false
                    },
                    singleLine = true,
                    enabled = !styleBusy,
                    isError = sizeInputError,
                    label = { Text(tr("大小（px）")) },
                    supportingText = if (sizeInputError) {
                        {
                            Text(tr("请输入 10 到 400 之间的整数（px）"))
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            actions = {
                TunerDialogActionButton(
                    label = tr("应用"),
                    enabled = !styleBusy,
                    onClick = ::applyCustomSizeDraft,
                )
                TunerDialogActionButton(
                    label = tr("取消"),
                    enabled = !styleBusy,
                    onClick = { sizeDialogOpen = false },
                )
            },
        )
    }
}

@Composable
private fun FingerprintStyleCard(
    style: FingerprintCustomStyle?,
    summary: String,
    previewTint: Int,
    sizePx: Int,
    enabled: Boolean,
    busy: Boolean,
    onSizeChange: (Float) -> Unit,
    onSizeChangeFinished: () -> Unit,
    onCustomSize: () -> Unit,
    onEditText: () -> Unit,
    onPickImage: () -> Unit,
    onRestore: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(40.dp),
        colors = CardDefaults.cardColors(
            containerColor = scheme.surfaceContainerLow,
            contentColor = scheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 15.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(scheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    FingerprintStylePreview(
                        style = style,
                        tintColor = previewTint,
                        modifier = Modifier.fillMaxSize().padding(8.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontSize = 18.sp,
                            lineHeight = 24.sp,
                        ),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = tr("支持单个汉字、英文字母、emoji，以及任意尺寸的 SVG / PNG / WebP 图片"),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        ),
                        color = scheme.onSurfaceVariant.copy(alpha = 0.78f),
                    )
                }
                if (busy) {
                    Spacer(Modifier.width(8.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = tr("样式大小"),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "$sizePx px",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                    ),
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) scheme.primary else scheme.onSurfaceVariant,
                )
            }
            Slider(
                value = sizePx.toFloat(),
                onValueChange = onSizeChange,
                onValueChangeFinished = onSizeChangeFinished,
                enabled = enabled,
                valueRange = FingerprintStyleRenderer.MIN_ICON_SIZE_PX.toFloat()..
                    FingerprintStyleRenderer.MAX_ICON_SIZE_PX.toFloat(),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "${FingerprintStyleRenderer.MIN_ICON_SIZE_PX} px",
                    fontSize = 11.sp,
                    color = scheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${FingerprintStyleRenderer.MAX_ICON_SIZE_PX} px",
                    fontSize = 11.sp,
                    color = scheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = onEditText,
                    enabled = enabled,
                    modifier = Modifier.weight(1f).height(48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        text = tr("文字 / Emoji"),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
                FilledTonalButton(
                    onClick = onPickImage,
                    enabled = enabled,
                    modifier = Modifier.weight(1f).height(48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        text = tr("载入图片"),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            FilledTonalButton(
                onClick = onCustomSize,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text(
                    text = tr("自定义大小"),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
            }
            if (style != null) {
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = onRestore,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text(
                        text = tr("恢复默认"),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun FingerprintStylePreview(
    style: FingerprintCustomStyle?,
    tintColor: Int,
    modifier: Modifier = Modifier,
) {
    if (style == null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(R.drawable.ic_fingerprint),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp),
            )
        }
        return
    }
    val bitmap by produceState<Bitmap?>(initialValue = null, style, tintColor) {
        value = withContext(Dispatchers.IO) {
            FingerprintStyleRenderer.render(style, tintColor)
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val preview = bitmap
        if (preview != null) {
            Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
            )
        }
    }
}

private fun isSingleGrapheme(value: String): Boolean {
    if (value.isEmpty() || value.isBlank()) return false
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
    iterator.setText(value)
    var count = 0
    var boundary = iterator.first()
    while (true) {
        boundary = iterator.next()
        if (boundary == BreakIterator.DONE) break
        count++
        if (count > 1) return false
    }
    return count == 1
}
