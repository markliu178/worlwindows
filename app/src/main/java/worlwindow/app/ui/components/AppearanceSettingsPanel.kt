package worlwindow.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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

/** 预设底色（ARGB）；null 表示默认配色。 */
private val BASE_COLOR_PRESETS: List<Int?> = listOf(
    null,
    0xFF1A73E8.toInt(), // 蓝
    0xFF3949AB.toInt(), // 靛
    0xFF2E7D32.toInt(), // 绿
    0xFF00838F.toInt(), // 青
    0xFFEF6C00.toInt(), // 橙
    0xFFAD1457.toInt(), // 玫红
    0xFF6A1B9A.toInt(), // 紫
    0xFF6D4C41.toInt(), // 棕
    0xFF546E7A.toInt(), // 蓝灰
)

/**
 * 外观设置面板（第 12 层，需求 十四.3、三 词典 Tab 7）。
 *
 * 词典 Tab 的“外观设置”入口与学习 Tab 的“外观”分组共用本面板，
 * 两者指向同一份设置：底色、图片背景（SAF 选择，持久化 URI）、可读性遮罩强度。
 * 亮/暗模式跟随系统，不提供手动切换。
 */
@Composable
fun AppearanceSettingsPanel(
    appearance: AppearanceSettings,
    onBaseColor: (Int?) -> Unit,
    onPickImage: () -> Unit,
    onClearImage: () -> Unit,
    onMaskOpacity: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.appearance_base_color),
            style = MaterialTheme.typography.titleSmall,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BASE_COLOR_PRESETS.forEach { argb ->
                val selected = appearance.baseColorArgb == argb
                val color = argb?.let { Color(it) } ?: MaterialTheme.colorScheme.primary
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (argb == null) MaterialTheme.colorScheme.surfaceVariant else color)
                        .border(
                            width = if (selected) 3.dp else 1.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            shape = CircleShape,
                        )
                        .clickable { onBaseColor(argb) },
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
