package com.blockface.app.ui.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraCoverDefaultTest {

  @Test
  fun defaultCoverSticker_isHeartEyesSmile() {
    // 1.4.3 起相机实时遮挡默认用爱心眼笑脸，不再是马赛克（换贴纸里仍能选马赛克）
    assertEquals("res:sticker_love", CameraViewModel.DEFAULT_COVER_PATH)
  }

  @Test
  fun startWaitCoversTheFirstCameraAnalysisFrame() {
    // 真机绑定到首帧分析约 0.7–0.9 秒，再加首帧检测初始化；700ms 不够，1.4.4 起留到 1.5 秒
    assertEquals(1_500L, CameraViewModel.START_WAIT_FOR_FACE_MS)
  }
}
