package worlwindow.app.data.saf

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * 存储访问统一封装（需求 一.10、十五.5）。
 *
 * Android 9/10：申请 READ/WRITE_EXTERNAL_STORAGE 运行时权限，并同样使用 SAF 选择文件。
 * Android 11+：只用 ACTION_OPEN_DOCUMENT + 持久化 URI，不申请“所有文件访问”。
 * 任何版本都不申请 MANAGE_EXTERNAL_STORAGE。
 */
class StorageAccess(private val context: Context) {

    /** 当前系统版本需要动态申请的存储权限；Android 11+ 返回空数组（走 SAF）。 */
    fun requiredStoragePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            )
        } else {
            emptyArray()
        }

    /** Android 9/10 是否已授予存储权限；Android 11+ 恒为 true（无需该权限）。 */
    fun hasStoragePermission(): Boolean =
        requiredStoragePermissions().all { permission ->
            ContextCompat.checkSelfPermission(context, permission) ==
                PackageManager.PERMISSION_GRANTED
        }

    /** 系统文件选择器；调用方需通过 StartActivityForResult 读取返回 Intent 的 flags。 */
    fun createOpenDocumentIntent(
        mimeTypes: Array<String> = DEFAULT_MIME_TYPES,
    ): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
        addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
    }

    /** 系统文件夹选择器（SAF 树）；用于选择词典文件夹后批量识别其中全部词典。 */
    fun createOpenTreeIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
        addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        )
    }

    /**
     * 持久化选择结果中的 URI 权限，重启后仍可访问。
     *
     * @param grantFlags 选择结果 Intent 的 flags，只取其中实际授予的读写位。
     */
    fun persistPermission(uri: Uri, grantFlags: Int) {
        val takeFlags = grantFlags and (
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        if (takeFlags == 0) return
        context.contentResolver.takePersistableUriPermission(uri, takeFlags)
    }

    /** 是否仍持有该 URI 的持久化读权限。 */
    fun hasPersistedPermission(uri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission
        }

    /** 释放不再需要的持久化权限（删除词典/更换发音库时调用）。 */
    fun releasePersistedPermission(uri: Uri) {
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
    }

    companion object {
        /**
         * MDX/MDD 没有标准 MIME 类型，选择任意文件（通配 MIME）；
         * 文件格式由导入层校验。
         */
        val DEFAULT_MIME_TYPES: Array<String> = arrayOf("*/*")
    }
}
