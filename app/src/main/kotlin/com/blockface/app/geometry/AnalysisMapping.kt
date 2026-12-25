package com.blockface.app.geometry

/**
 * 相机分析帧（ImageAnalysis）的坐标换算：把检测器给的「整张转正画面」归一化框，换到同一 ViewPort
 * 裁切并转正之后的画面归一化坐标。预览贴纸层和录制流叠加层用的都是后者，所以检测框要先过这里。
 *
 * 分析帧的分辨率、裁切区域和旋转量都可能和录制帧不同（比如分析 640×480、crop 640×288、rotation=90，
 * 录制 864×1920、rotation=0），但两者按同一个 ViewPort 裁切，转正后的画面比例相同，归一化之后就能对上。
 * 全部是纯函数，四个旋转角度都能单测。
 */
object AnalysisMapping {

  /** 归一化外接框：中心点和宽高占转正、裁切后画面的比例。[roll] 是脸的倾角（顺时针度数），见 FaceSample */
  data class NormBox(val cx: Float, val cy: Float, val w: Float, val h: Float, val roll: Float = 0f)

  /**
   * 整张转正画面的归一化框 → ViewPort 裁切、转正后画面的归一化框。
   *
   * @param roll 脸的倾角。这里只是平移加等比缩放、不转画面，倾角原样带过去
   * @param bufferWidth 分析帧缓冲区的宽（旋转前，ImageProxy.width）
   * @param bufferHeight 分析帧缓冲区的高
   * @param cropLeft cropRect 在缓冲区里的左上角
   * @param cropWidth cropRect 的宽高（缓冲区坐标，旋转前）
   * @param rotationDegrees 让这一帧转正需要顺时针转的角度（ImageInfo.rotationDegrees）
   */
  fun toViewport(
    cx: Float,
    cy: Float,
    w: Float,
    h: Float,
    roll: Float,
    bufferWidth: Int,
    bufferHeight: Int,
    cropLeft: Int,
    cropTop: Int,
    cropWidth: Int,
    cropHeight: Int,
    rotationDegrees: Int,
  ): NormBox {
    val rotation = FrameTransform.normalize(rotationDegrees)
    val swapped = rotation == 90 || rotation == 270
    val fullWidth = if (swapped) bufferHeight.toFloat() else bufferWidth.toFloat()
    val fullHeight = if (swapped) bufferWidth.toFloat() else bufferHeight.toFloat()

    // cropRect 无效时退回整张画面，不让一个空矩形把坐标算成 NaN
    val valid = cropWidth > 0 && cropHeight > 0
    val left = if (valid) cropLeft else 0
    val top = if (valid) cropTop else 0
    val width = if (valid) cropWidth else bufferWidth
    val height = if (valid) cropHeight else bufferHeight

    // cropRect 转正之后在整张转正画面里的左上角和宽高
    var cropX = left
    var cropY = top
    var cropW = width
    var cropH = height
    when (rotation) {
      90 -> {
        cropX = bufferHeight - top - height
        cropY = left
        cropW = height
        cropH = width
      }
      180 -> {
        cropX = bufferWidth - left - width
        cropY = bufferHeight - top - height
      }
      270 -> {
        cropX = top
        cropY = bufferWidth - left - width
        cropW = height
        cropH = width
      }
    }
    val cw = cropW.coerceAtLeast(1).toFloat()
    val ch = cropH.coerceAtLeast(1).toFloat()
    return NormBox(
      cx = (cx * fullWidth - cropX) / cw,
      cy = (cy * fullHeight - cropY) / ch,
      w = w * fullWidth / cw,
      h = h * fullHeight / ch,
      roll = roll,
    )
  }
}
