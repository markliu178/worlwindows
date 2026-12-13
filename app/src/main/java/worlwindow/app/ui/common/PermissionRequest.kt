package worlwindow.app.ui.common

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import worlwindow.app.data.saf.StorageAccess

/**
 * 存储权限请求（Compose 封装）。
 *
 * Android 9/10 动态申请读写存储权限；Android 11+ 无需运行时权限，直接回调成功。
 * 返回的 lambda 调用时发起请求。
 */
@Composable
fun rememberStoragePermissionRequest(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val storageAccess = remember(context) { StorageAccess(context.applicationContext) }
    val currentOnResult by rememberUpdatedState(onResult)

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        currentOnResult(grants.values.all { it })
    }

    return {
        val permissions = storageAccess.requiredStoragePermissions()
        if (permissions.isEmpty()) {
            currentOnResult(true)
        } else {
            launcher.launch(permissions)
        }
    }
}

/**
 * SAF 文件选择（Compose 封装）。
 *
 * 使用 ACTION_OPEN_DOCUMENT 并在选中后持久化 URI 权限，重启后仍可访问。
 * 取消选择时回调 null。
 */
@Composable
fun rememberDocumentPicker(
    mimeTypes: Array<String> = StorageAccess.DEFAULT_MIME_TYPES,
    onPicked: (Uri?) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val storageAccess = remember(context) { StorageAccess(context.applicationContext) }
    val currentOnPicked by rememberUpdatedState(onPicked)

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        val uri = data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            storageAccess.persistPermission(uri, data.flags)
            currentOnPicked(uri)
        } else {
            currentOnPicked(null)
        }
    }

    return {
        launcher.launch(storageAccess.createOpenDocumentIntent(mimeTypes))
    }
}
