package com.blockface.app.ui.common

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import com.blockface.app.BlockFaceApp
import com.blockface.app.R
import com.blockface.app.data.StickerImporter
import com.blockface.app.geometry.FollowResolver
import com.blockface.app.geometry.StickerGeometry
import com.blockface.app.geometry.TransformGesture
import com.blockface.app.model.FaceTrack
import com.blockface.app.model.Follow
import com.blockface.app.model.Sticker
import com.blockface.app.model.StickerLayout
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 一份贴纸布局的状态和操作：布局、选中项、位图。编辑页和相机页共用，免得两处各写一遍。
 * 所有改动都从这里发出（StateFlow），绘制和命中只读。
 */
class StickerEditor(private val scope: CoroutineScope, private val app: BlockFaceApp) {

  private val importer = StickerImporter(app)

  private val _layout = MutableStateFlow(StickerLayout())

  /** 贴纸布局，列表顺序即层叠顺序 */
  val layout: StateFlow<StickerLayout> = _layout.asStateFlow()

  private val _selectedId = MutableStateFlow<String?>(null)

  /** 当前选中的贴纸 */
  val selectedId: StateFlow<String?> = _selectedId.asStateFlow()

  // 当前布局用到的位图由这里持有（最多 20 张），StickerBitmaps 里的 LruCache 只负责复用。
  // 如果只从缓存取，贴纸一多，缓存会把还在画面上的位图淘汰掉，贴纸就凭空消失了
  private val _bitmaps = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
  val bitmaps: StateFlow<Map<String, Bitmap>> = _bitmaps.asStateFlow()

  fun select(id: String?) {
    _selectedId.value = id
  }

  fun remove(id: String) {
    _layout.update { it.copy(stickers = it.stickers.filterNot { sticker -> sticker.id == id }) }
    if (_selectedId.value == id) _selectedId.value = null
  }

  /**
   * 手势（拖动、缩放、旋转）：只改这一张贴纸。
   * 固定贴纸直接改它的位置。跟随贴纸改的是它相对脸的偏移和缩放（[FollowResolver.dragged]），
   * 所以要知道贴纸层此刻显示的是哪一刻的画面，也就是原视频时间 [sourceTimeMs]；不给时间的话按固定贴纸处理。
   */
  fun transform(id: String, gesture: TransformGesture, frameW: Float, frameH: Float, sourceTimeMs: Long? = null) {
    _layout.update { layout ->
      val index = layout.stickers.indexOfFirst { it.id == id }
      if (index < 0) return@update layout
      val sticker = layout.stickers[index]
      val moved =
        if (sticker.follow == null || sourceTimeMs == null) {
          StickerGeometry.applyGesture(sticker, gesture, frameW, frameH)
        } else {
          // 这一刻脸不在的话没有位置可以改，这次手势不响应
          FollowResolver.dragged(sticker, layout.tracks, gesture, frameW, frameH, sourceTimeMs) ?: return@update layout
        }
      layout.copy(stickers = layout.stickers.toMutableList().also { it[index] = moved })
    }
  }

  /**
   * 一键遮挡：把轨迹存进布局，每条轨迹配一张跟随贴纸（怎么配见 [StickerLayout.withFollowingStickers]）。
   * 贴纸的位图解码好之后才换布局，贴纸一出现就是完整的。
   * 返回没配上贴纸的轨迹数：贴纸满了放不下的，或者贴纸图解不出来（这时布局不变，一张都不加）。
   */
  suspend fun followTracks(tracks: List<FaceTrack>, imagePath: String): Int {
    val bitmap = app.stickerBitmaps.load(imagePath) ?: return tracks.size
    val (layout, skipped) =
      _layout.value.withFollowingStickers(tracks) { track ->
        // 跟随贴纸身上的位置字段是占位的，真正的位置由轨迹和时刻决定
        Sticker.centered(UUID.randomUUID().toString(), imagePath, bitmap.width, bitmap.height)
          .copy(follow = Follow(track.id))
      }
    _bitmaps.update { it + (imagePath to bitmap) }
    _layout.value = layout
    return skipped
  }

  /** 加一张内置贴纸，imagePath 形如 res:sticker_smile */
  fun addBuiltin(imagePath: String) {
    if (hasRoom()) scope.launch { addDecoded(imagePath) }
  }

  /** 从相册选中的图：先复制进私有目录，再当贴纸加上 */
  fun importImage(uri: Uri) {
    if (!hasRoom()) return
    scope.launch { copyIn(uri)?.let { addDecoded(it) } }
  }

  /**
   * 把相册里的图复制进贴纸目录，返回它在布局里的路径；解不开或者写不进去时提示用户，返回 null。
   * 布局里只记文件名，不再依赖相册那边的授权。
   */
  suspend fun copyIn(uri: Uri): String? {
    val imagePath = withContext(Dispatchers.IO) { importer.import(uri) }
    if (imagePath == null) toast(R.string.sticker_import_failed)
    return imagePath
  }

  /** 换成一份现成的布局（相机页进入页面时从文件恢复），并把它用到的位图逐张解码好 */
  fun restore(layout: StickerLayout) {
    _layout.value = layout.copy(stickers = layout.stickers.take(Sticker.MAX_COUNT))
    _selectedId.value = null
    scope.launch {
      for (imagePath in layout.stickers.map { it.imagePath }.distinct()) {
        if (_bitmaps.value.containsKey(imagePath)) continue
        val bitmap = app.stickerBitmaps.load(imagePath) ?: continue
        _bitmaps.update { it + (imagePath to bitmap) }
      }
    }
  }

  /** 位图解码好之后再加进布局（默认居中、宽 30%）并选中，这样贴纸一出现就是完整的 */
  private suspend fun addDecoded(imagePath: String) {
    val bitmap = app.stickerBitmaps.load(imagePath)
    if (bitmap == null) {
      toast(R.string.sticker_import_failed)
      return
    }
    val sticker = Sticker.centered(UUID.randomUUID().toString(), imagePath, bitmap.width, bitmap.height)
    _bitmaps.update { it + (imagePath to bitmap) }
    _layout.update { it.copy(stickers = it.stickers + sticker) }
    _selectedId.value = sticker.id
  }

  /** 贴纸有上限；满了就提示并返回 false */
  private fun hasRoom(): Boolean {
    if (_layout.value.stickers.size < Sticker.MAX_COUNT) return true
    toast(R.string.sticker_limit_reached, Sticker.MAX_COUNT)
    return false
  }

  private fun toast(resId: Int, vararg args: Any) {
    Toast.makeText(app, app.getString(resId, *args), Toast.LENGTH_SHORT).show()
  }
}
