package com.blockface.app

import android.app.Application
import android.util.Log
import com.blockface.app.data.LayoutStore
import com.blockface.app.render.StickerBitmaps
import java.io.File
import java.util.Date

private const val CRASH_LOG_MAX_BYTES = 64 * 1024L

/** 应用入口：手动创建全局共享的对象（本工程不用 DI 框架，用到时从 application as BlockFaceApp 取） */
class BlockFaceApp : Application() {

  lateinit var stickerBitmaps: StickerBitmaps
    private set

  /** 相机页的贴纸布局：跨次记住，存在 filesDir/camera_layout.json */
  lateinit var cameraLayoutStore: LayoutStore
    private set

  override fun onCreate() {
    super.onCreate()
    stickerBitmaps = StickerBitmaps(this)
    cameraLayoutStore = LayoutStore(this, "camera_layout.json")
    logCrashesToFile()
  }

  /**
   * 把未捕获异常的堆栈写进私有目录的 crash.log，然后交给系统照常处理（进程还是会退出）。
   * 真机上出问题时，就算当时没连着 adb，下次也能把这个文件拉回来看。
   * debug 包用 adb shell run-as com.blockface.app cat files/crash.log 读取。
   */
  private fun logCrashesToFile() {
    val systemHandler = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
      runCatching {
        val file = File(filesDir, "crash.log")
        // 只留最近的内容，文件太大了就从头写
        if (file.length() > CRASH_LOG_MAX_BYTES) file.writeText("")
        file.appendText("${Date()} thread=${thread.name}\n${Log.getStackTraceString(error)}\n")
      }
      systemHandler?.uncaughtException(thread, error)
    }
  }
}
