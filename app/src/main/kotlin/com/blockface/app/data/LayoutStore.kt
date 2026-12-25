package com.blockface.app.data

import android.content.Context
import android.util.AtomicFile
import com.blockface.app.model.StickerLayout
import java.io.File
import java.io.IOException

/**
 * 把贴纸布局存成 filesDir 下的一个 JSON 文件，用 AtomicFile 写：写到一半被杀也不会留下半截文件。
 * 文件名由调用方给，所以相机页、编辑页各存各的，LayoutStore 不绑定具体页面。
 */
class LayoutStore(context: Context, fileName: String) {

  private val file = AtomicFile(File(context.filesDir, fileName))

  /**
   * 读出布局。文件不存在、读不出来、内容损坏，都回到空布局。
   *
   * 文件不存在时 AtomicFile.readFully() 会抛 FileNotFoundException（Android 14 真机实测，
   * 并不是返回空内容）。第一次进相机页时一定没有这个文件，这里不接住的话应用会直接退出。
   */
  fun load(): StickerLayout =
    try {
      StickerLayout.fromJson(String(file.readFully()))
    } catch (e: IOException) {
      StickerLayout()
    }

  fun save(layout: StickerLayout) {
    val out = file.startWrite()
    try {
      out.write(StickerLayout.toJson(layout).toByteArray())
      file.finishWrite(out)
    } catch (e: IOException) {
      file.failWrite(out)
    }
  }
}
