package com.blockface.app.ui.export

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 成品视频的归宿。
 * Android 10 及以上发布到相册的 Movies/blockFace；Android 9 及以下往相册写需要存储权限，
 * v1 不申请这个权限，改放应用专属目录下的 Movies/blockFace（卸载应用时会一起删掉）。
 * 编辑页导出和相机页录制都从这里走。
 */
object MediaSaver {

  private const val FOLDER = "blockFace"
  private const val FILE_PROVIDER_AUTHORITY_SUFFIX = ".fileprovider"

  /** 成品文件名：blockFace_日期_时间.mp4 */
  fun newDisplayName(): String =
    "blockFace_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"

  /** 给用户看的位置 */
  fun location(displayName: String): String = "Movies/$FOLDER/$displayName"

  /**
   * 把临时文件存成成品，返回能用来「打开」的 Uri。
   * Android 10+ 先往 MediaStore 插一条「待定」记录，写完再解除标记，所以不会留下半截文件。
   */
  fun save(context: Context, temp: File, displayName: String): Uri {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return copyToLegacyDir(context, temp, displayName)
    val resolver = context.contentResolver
    val values = pendingValues(displayName)
    val uri =
      resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("insert video into MediaStore failed")
    try {
      resolver.openOutputStream(uri)?.use { out -> temp.inputStream().use { it.copyTo(out) } }
        ?: throw IOException("open MediaStore output stream failed")
      markReady(context, uri)
    } catch (e: IOException) {
      // 写失败就把这条记录删掉
      resolver.delete(uri, null, null)
      throw e
    }
    return uri
  }

  /** Android 10+ 新建一条相册视频记录用的值。IS_PENDING 先置 1，写完再清 0 */
  @RequiresApi(Build.VERSION_CODES.Q)
  fun pendingValues(displayName: String): ContentValues =
    ContentValues().apply {
      put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
      put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
      put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/$FOLDER")
      put(MediaStore.Video.Media.IS_PENDING, 1)
    }

  /** 写完之后解除「待定」标记，视频才会出现在相册里 */
  @RequiresApi(Build.VERSION_CODES.Q)
  fun markReady(context: Context, uri: Uri) {
    val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
    context.contentResolver.update(uri, values, null, null)
  }

  /** Android 9 及以下放成品的目录：getExternalFilesDir(Movies)/blockFace，不需要存储权限 */
  fun legacyDir(context: Context): File =
    File(
      context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        ?: throw IOException("external storage is unavailable"),
      FOLDER,
    )

  /** 用系统播放器打开成品。context 要传 Activity 的，否则起不了页面 */
  fun open(context: Context, uri: Uri) {
    val intent =
      Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "video/mp4")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, null))
  }

  /** Android 9 及以下：复制到应用专属目录，再用 FileProvider 生成 content Uri */
  private fun copyToLegacyDir(context: Context, temp: File, displayName: String): Uri {
    val target = File(legacyDir(context), displayName)
    target.parentFile?.mkdirs()
    temp.copyTo(target, overwrite = true)
    return FileProvider.getUriForFile(context, context.packageName + FILE_PROVIDER_AUTHORITY_SUFFIX, target)
  }
}
