package com.blockface.app.ui.camera

/**
 * 相机页录制收尾该走哪条路，以及回退时的扫描判定。纯逻辑，单测覆盖；真正干活在 CameraViewModel。
 */
object CameraCoverPolicy {

  /** 一次录制正常收尾后的去向 */
  enum class Finish {
    /** 实时效果已经烧进文件：直接解除待定，就是成品 */
    SAVE_LIVE,

    /** 录到了缓存目录：走录后补画，只补固定贴纸，不扫人脸 */
    POST_PROCESS_NO_SCAN,

    /** 录后补画，并且先扫一遍视频找人脸轨迹、配跟随贴纸 */
    POST_PROCESS_WITH_SCAN,
  }

  /**
   * @param live 这次录制带没带实时效果（带效果直接写成品位置，不带先写缓存）
   * @param coverEnabled 这次录制开着遮挡人脸
   * @param liveCoverFailed 带实时效果录制途中实时人脸检测失败
   */
  fun finish(live: Boolean, coverEnabled: Boolean, liveCoverFailed: Boolean): Finish =
    when {
      // 带实时效果、开着遮挡人脸、途中检测坏了：文件里可能没挡住，不能直接当成品，重扫一遍重新补
      live && coverEnabled && liveCoverFailed -> Finish.POST_PROCESS_WITH_SCAN
      live -> Finish.SAVE_LIVE
      coverEnabled -> Finish.POST_PROCESS_WITH_SCAN
      else -> Finish.POST_PROCESS_NO_SCAN
    }
}
