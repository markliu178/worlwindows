package worlwindow.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import worlwindow.app.R
import worlwindow.app.data.settings.AppearanceSettings

/** 预设底色已改为颜色编辑器（见 [AppearanceSettingsPanel]）。 */

/**
 * 外观设置面板（第 12 层，需求 十四.3、三 词典 Tab 7）。
 *
 * 词典 Tab 的“外观设置”入口与学习 Tab 的“外观”分组共用本面板，
 * 两者指向同一份设置：底色、图片背景（SAF 选择，持久化 URI）、可读性遮罩强度。
 * 亮/暗模式跟随系统，不提供手动切换。
 *
 * [showBaseColor] = false 时隐藏“软件底色”（学习 Tab 不再展示，只在词典 Tab 提供）。
 */
@Composable
fun AppearanceSettingsPanel(
    appearance: AppearanceSettings,
    onBaseColor: (dark: Boolean, argb: Int?) -> Unit,
    onPickImage: () -> Unit,
    onClearImage: () -> Unit,
    onMaskOpacity: (Int) -> Unit,
    modifier: Modifier = Modifier,
    showBaseColor: Boolean = true,
) {
    var pickingDarkColor by remember { mutableStateOf<Boolean?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showBaseColor) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.appearance_base_color),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { showResetConfirm = true }) {
                    Icon(
                        imageVector = AppIcons.Droplet,
                        contentDescription = "恢复默认底色",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            BaseColorRow(
                label = "浅色模式",
                argb = appearance.baseColorLightArgb,
                onPick = { pickingDarkColor = false },
            )
            BaseColorRow(
                label = "深色模式",
                argb = appearance.baseColorDarkArgb,
                onPick = { pickingDarkColor = true },
            )
            pickingDarkColor?.let { dark ->
                ColorPickerDialog(
                    title = if (dark) "深色模式软件底色" else "浅色模式软件底色",
                    initialArgb = appearance.baseColorFor(dark),
                    onDismiss = { pickingDarkColor = null },
                    onConfirm = { argb ->
                        onBaseColor(dark, argb)
                        pickingDarkColor = null
                    },
                )
            }
            if (showResetConfirm) {
                AlertDialog(
                    onDismissRequest = { showResetConfirm = false },
                    text = { Text("是否恢复软件底色为默认？") },
                    confirmButton = {
                        TextButton(onClick = {
                            onBaseColor(false, null)
                            onBaseColor(true, null)
                            showResetConfirm = false
                        }) { Text("恢复") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showResetConfirm = false }) { Text("取消") }
                    },
                )
            }
        }

        Spacer(Modifier.height(2.dp))
        Text(
            text = stringResource(R.string.appearance_background_image),
            style = MaterialTheme.typography.titleSmall,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = AppIcons.Appearance,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(4.dp))
            TextButton(onClick = onPickImage) {
                Icon(
                    imageVector = AppIcons.ImportBackup,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.appearance_pick_image))
            }
            if (appearance.backgroundImageUri != null) {
                TextButton(onClick = onClearImage) {
                    Icon(
                        imageVector = AppIcons.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.appearance_clear_image))
                }
            }
        }

        Text(
            text = stringResource(R.string.appearance_mask_opacity),
            style = MaterialTheme.typography.titleSmall,
        )
        var mask by remember(appearance.maskOpacityPercent) {
            mutableFloatStateOf(appearance.maskOpacityPercent.toFloat())
        }
        Slider(
            value = mask,
            onValueChange = { mask = it },
            valueRange = AppearanceSettings.MIN_MASK_OPACITY_PERCENT.toFloat()..
                AppearanceSettings.MAX_MASK_OPACITY_PERCENT.toFloat(),
            onValueChangeFinished = { onMaskOpacity(mask.toInt()) },
        )
        Text(
            text = stringResource(R.string.appearance_mask_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 单套底色的设置行：模式名 + 色块 + 选择按钮。 */
@Composable
private fun BaseColorRow(label: String, argb: Int?, onPick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.width(64.dp),
        )
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(argb?.let { Color(it) } ?: MaterialTheme.colorScheme.surfaceVariant)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (argb == null) {
                Text(
                    text = "默",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        TextButton(onClick = onPick) { Text("选择颜色") }
    }
}
