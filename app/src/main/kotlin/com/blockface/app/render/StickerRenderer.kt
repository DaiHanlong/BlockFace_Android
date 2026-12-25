package com.blockface.app.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.blockface.app.geometry.StickerGeometry
import com.blockface.app.model.Sticker

/**
 * 把贴纸按布局画到任意 Canvas 上。编辑页预览、相机、导出三个宿主都只调这一个绘制器，
 * 「所见即所得」靠同一段代码保证，而不是靠几套实现对齐。
 * 只依赖 android.graphics，不依赖任何 UI 框架。
 */
object StickerRenderer {

  /**
   * canvas 的坐标系就是画面：宽 frameW、高 frameH 像素，原点在左上角，竖直显示方向。
   * 画面外的部分要不要露出来由调用方决定（贴纸层会裁掉，导出时超出位图的本来就看不见）。
   * 没有位图的贴纸（还没解码好）跳过不画。
   * 遮挡人脸的贴纸（[Sticker.faceShaped]）贴纸本身的位置和大小是脸框，露出来的是脸的轮廓那一块（[Sticker.outline]），跟着脸转。
   */
  fun draw(canvas: Canvas, stickers: List<Sticker>, frameW: Float, frameH: Float, bitmaps: Map<String, Bitmap>) {
    // Paint 每次新建：相机和导出可能在别的线程同时画，共用一个会串
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    val dst = RectF()
    for (sticker in stickers) {
      val bitmap = bitmaps[sticker.imagePath] ?: continue
      val rect = StickerGeometry.rectIn(sticker, frameW, frameH)
      canvas.save()
      canvas.rotate(sticker.rotation, rect.centerX, rect.centerY)
      if (sticker.faceShaped) {
        // 遮挡贴纸：只露出脸的轮廓那一块。位图画得比它大一圈，圆底贴纸才盖得住轮廓的边角（见 StickerGeometry）。
        // 画布已经按贴纸的倾角转过了，形状跟着它一起转，所以顶点用不转的
        canvas.clipPath(facePath(sticker, frameW, frameH))
        StickerGeometry.faceBitmapRect(rect).let { dst.set(it.left, it.top, it.right, it.bottom) }
      } else {
        dst.set(rect.left, rect.top, rect.right, rect.bottom)
      }
      canvas.drawBitmap(bitmap, null, dst, paint)
      canvas.restore()
    }
  }

  /**
   * 遮挡贴纸可见形状的路径（闭合的多边形），顶点是贴纸正着时的位置（见 [StickerGeometry.facePoints]）：
   * 调用方要先按贴纸的倾角转画布再用。贴纸层的选中框也沿着它画，和裁剪用的是同一个形状
   */
  internal fun facePath(sticker: Sticker, frameW: Float, frameH: Float): Path {
    val points = StickerGeometry.facePoints(sticker, frameW, frameH)
    val path = Path()
    path.moveTo(points[0], points[1])
    for (i in 2 until points.size step 2) path.lineTo(points[i], points[i + 1])
    path.close()
    return path
  }
}
