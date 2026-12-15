package worlwindow.app.ui.common

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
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

/** SAF 新建文件（Compose 封装）：备份导出用 ACTION_CREATE_DOCUMENT，选中后持久化 URI 权限。 */
@Composable
fun rememberCreateDocumentPicker(
    mimeType: String,
    onCreated: (Uri?) -> Unit,
): (fileName: String) -> Unit {
    val context = LocalContext.current
    val storageAccess = remember(context) { StorageAccess(context.applicationContext) }
    val currentOnCreated by rememberUpdatedState(onCreated)

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(mimeType),
    ) { uri ->
        if (uri != null) {
            runCatching { storageAccess.persistPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            currentOnCreated(uri)
        } else {
            currentOnCreated(null)
        }
    }

    return { fileName -> launcher.launch(fileName) }
}

/**
 * 通知权限请求（第 10 层，需求 九.8、十五.2）：仅背屏学习模式需要，
 * 用于前台服务运行通知；Android 13 及以上才需要运行时授权。
 */
@Composable
fun rememberNotificationPermissionRequest(onResult: (Boolean) -> Unit = {}): () -> Unit {
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> currentOnResult(granted) }

    return {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            currentOnResult(true)
        }
    }
}

/** SAF 文件夹选择（Compose 封装）：选择词典文件夹，持久化整棵树的访问权限。 */
@Composable
fun rememberFolderPicker(onPicked: (Uri?) -> Unit): () -> Unit {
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
        launcher.launch(storageAccess.createOpenTreeIntent())
    }
}

/** 多选 SAF 文件，用于一次选择同一 MDX 的多个 MDD 分卷。 */
@Composable
fun rememberMultipleDocumentsPicker(
    mimeTypes: Array<String> = StorageAccess.DEFAULT_MIME_TYPES,
    onPicked: (List<Uri>) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val storageAccess = remember(context) { StorageAccess(context.applicationContext) }
    val currentOnPicked by rememberUpdatedState(onPicked)

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            currentOnPicked(emptyList())
            return@rememberLauncherForActivityResult
        }
        val data = result.data
        val uris = buildList {
            data?.clipData?.let { clipData ->
                repeat(clipData.itemCount) { index -> add(clipData.getItemAt(index).uri) }
            }
            data?.data?.let(::add)
        }.distinct()
        uris.forEach { uri -> storageAccess.persistPermission(uri, data?.flags ?: 0) }
        currentOnPicked(uris)
    }

    return {
        launcher.launch(
            storageAccess.createOpenDocumentIntent(mimeTypes).apply {
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            },
        )
    }
}
