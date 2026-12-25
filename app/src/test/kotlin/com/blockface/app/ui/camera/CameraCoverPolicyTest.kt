package com.blockface.app.ui.camera

import com.blockface.app.ui.camera.CameraCoverPolicy.Finish
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraCoverPolicyTest {

  @Test
  fun liveEffectWithoutFaceCover_savesDirectly() {
    assertEquals(Finish.SAVE_LIVE, CameraCoverPolicy.finish(live = true, coverEnabled = false, liveCoverFailed = false))
  }

  @Test
  fun liveEffectWithCoverThatWorked_savesDirectly() {
    assertEquals(Finish.SAVE_LIVE, CameraCoverPolicy.finish(live = true, coverEnabled = true, liveCoverFailed = false))
  }

  @Test
  fun liveEffectWithCoverThatFailedMidRecording_postProcessesAndScans() {
    assertEquals(
      Finish.POST_PROCESS_WITH_SCAN,
      CameraCoverPolicy.finish(live = true, coverEnabled = true, liveCoverFailed = true),
    )
  }

  @Test
  fun fallbackRecording_withCover_scansAndCovers() {
    assertEquals(
      Finish.POST_PROCESS_WITH_SCAN,
      CameraCoverPolicy.finish(live = false, coverEnabled = true, liveCoverFailed = false),
    )
  }

  @Test
  fun fallbackRecording_withoutCover_onlyDrawsFixedStickers() {
    assertEquals(
      Finish.POST_PROCESS_NO_SCAN,
      CameraCoverPolicy.finish(live = false, coverEnabled = false, liveCoverFailed = false),
    )
  }
}
