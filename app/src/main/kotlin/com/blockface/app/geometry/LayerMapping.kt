package com.blockface.app.geometry

/**
 * 布局坐标（画面像素）和画布坐标（贴纸层像素）互转的唯一入口，贴纸层 StickerLayerView 的触摸和绘制都走这里。
 * 编辑页和导出是 1:1。相机页的前置预览是镜像的时候，整个贴纸层左右翻转：
 * 画的时候以画布中线为轴水平翻转，触摸的 x 取反，这样「看到哪里就能点到哪里」。
 * 成片由录制流负责，不受这里影响。
 */
class LayerMapping(var mirrorX: Boolean = false) {

  /** 画布 → 布局：触摸和手势的 x 先经过这里 */
  fun toFrameX(canvasX: Float, canvasWidth: Int): Float =
    if (mirrorX) canvasWidth - canvasX else canvasX

  /**
   * 布局 → 画布：onDraw 里先 canvas.scale(canvasScaleX, 1f, 画布宽度 / 2f, 0f)，
   * 之后就可以直接按布局坐标作画。不镜像时是 1，等于什么都不做。
   */
  val canvasScaleX: Float
    get() = if (mirrorX) -1f else 1f
}
