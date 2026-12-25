package com.blockface.app.ui.editor

import android.net.Uri
import android.os.Bundle
import android.view.Choreographer
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.ui.PlayerView
import com.blockface.app.R
import com.blockface.app.geometry.FollowResolver
import com.blockface.app.geometry.TransformGesture
import com.blockface.app.model.StickerLayout
import com.blockface.app.model.TrimRange
import com.blockface.app.ui.common.ProcessingOverlay
import com.blockface.app.ui.export.MediaSaver
import com.blockface.app.ui.home.HomeFragment
import kotlin.coroutines.resume
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 导入编辑页：上面是画面（PlayerView + 贴纸层），下面是播放控制条、裁剪时间轴、「添加贴纸」「遮挡人脸」和「导出」。
 * 「遮挡人脸」先弹出选贴纸的面板，选好了才检测人脸。检测和导出共用一个覆盖层（进度 + 取消），结果也显示在它里面；
 * 导出成功后自动返回首页（提示在首页底部显示），失败或取消留在本页。
 *
 * 贴纸层拿到的始终是解析好的绝对位置：布局里跟随贴纸存的是「相对脸的偏移」（Follow），
 * 这里每帧按当前播放位置把它换成这一刻贴纸该在哪儿再交给贴纸层。位置和布局都没变时不重算。
 */
class EditorFragment : Fragment(R.layout.fragment_editor) {

  private val viewModel: EditorViewModel by viewModels()

  // 从相册选图做贴纸，交给 StickerImporter 复制进私有目录
  private val pickImage =
    registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) viewModel.stickers.importImage(uri)
    }

  // 给「遮挡人脸」从相册选图：同样先复制进私有目录，再拿它给每条脸贴一张
  private val pickCoverImage =
    registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) viewModel.coverFaces(uri)
    }

  private var playerView: PlayerView? = null

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    val uri = Uri.parse(requireArguments().getString(ARG_URI))
    val frameBox = view.findViewById<FrameBox>(R.id.frame_box)
    val layer = view.findViewById<StickerLayerView>(R.id.sticker_layer)
    val playButton = view.findViewById<ImageButton>(R.id.btn_play)
    val trimRange = view.findViewById<TrimRangeView>(R.id.trim_range)
    val timeText = view.findViewById<TextView>(R.id.time_text)
    val errorText = view.findViewById<TextView>(R.id.play_error)
    val stickers = viewModel.stickers

    // 播放器放在 ViewModel 里：旋转后 View 重建，播放器还是同一个
    playerView = view.findViewById<PlayerView>(R.id.player_view).apply { player = viewModel.player(uri) }
    // 贴纸层此刻显示的是原视频的哪一刻：跟随贴纸的手势要按同一刻的脸换算回偏移
    var shownTimeMs = 0L
    layer.callbacks =
      object : StickerLayerView.Callbacks {
        override fun onSelect(id: String?) = stickers.select(id)

        override fun onDelete(id: String) = stickers.remove(id)

        override fun onTransform(id: String, gesture: TransformGesture, frameW: Float, frameH: Float) =
          stickers.transform(id, gesture, frameW, frameH, shownTimeMs)
      }
    // 拖播放头期间不让每帧的刷新把播放头拉回去
    var scrubbing = false
    trimRange.callbacks =
      object : TrimRangeView.Callbacks {
        override fun onTrimChange(range: TrimRange) = viewModel.setTrim(range)

        override fun onTrimReleased() = viewModel.applyTrim()

        override fun onScrub(sourceTimeMs: Long) {
          scrubbing = true
          viewModel.scrubTo(sourceTimeMs)
        }

        override fun onScrubReleased() {
          scrubbing = false
          viewModel.finishScrub()
        }
      }
    playButton.setOnClickListener { viewModel.togglePlayback() }
    view.findViewById<Button>(R.id.btn_add_sticker).setOnClickListener {
      StickerPicker(requireContext(), stickers::addBuiltin) { pickImage.launch(arrayOf("image/*")) }.show()
    }
    // 先选贴纸，选好了才开始扫描（已经扫过就直接换成这张）
    view.findViewById<Button>(R.id.btn_cover_faces).setOnClickListener {
      StickerPicker(requireContext(), viewModel::coverFaces) { pickCoverImage.launch(arrayOf("image/*")) }
        .apply { titleRes = R.string.cover_pick_sticker }
        .show()
    }
    view.findViewById<Button>(R.id.btn_export).setOnClickListener { viewModel.export() }

    // 覆盖层：导出和检测人脸共用。处理期间页面被盖住，点不到另一个按钮，所以两个状态不会同时不是 Idle
    val overlay =
      ProcessingOverlay(
        view.findViewById(R.id.overlay_export),
        onCancel = {
          if (viewModel.export.value is EditorViewModel.ExportUi.Running) viewModel.cancelExport() else viewModel.cancelScan()
        },
        onDismiss = {
          viewModel.dismissExport()
          viewModel.dismissCover()
        },
      )

    // 导出状态优先，其次是遮挡状态，决定覆盖层显示什么
    fun showOverlay() {
      val export = viewModel.export.value
      val cover = viewModel.cover.value
      when {
        export is EditorViewModel.ExportUi.Running -> overlay.showProgress(R.string.export_processing, export.percent)
        export is EditorViewModel.ExportUi.Done ->
          overlay.showResult(getString(R.string.export_saved, export.location)) {
            MediaSaver.open(requireContext(), export.uri)
          }
        export is EditorViewModel.ExportUi.Failed -> overlay.showResult(export.message, null)
        cover is EditorViewModel.CoverUi.Running -> overlay.showProgress(R.string.face_scan_processing, cover.percent)
        cover is EditorViewModel.CoverUi.Message -> overlay.showResult(cover.text, null)
        else -> overlay.hide()
      }
      // 处理期间屏幕常亮，结束就恢复
      view.keepScreenOn =
        export is EditorViewModel.ExportUi.Running || cover is EditorViewModel.CoverUi.Running
    }

    // 导出成功只回一次主页（状态可能在页面回到前台时再发一次）
    var exportReturned = false
    viewLifecycleOwner.lifecycleScope.launch {
      // 页面 STOPPED 时这些收集和每帧刷新都自动停，回到前台再继续
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        launch {
          viewModel.export.collect { export ->
            if (export is EditorViewModel.ExportUi.Done) {
              // 保存完成后自动回主页：把保存位置交给首页显示提示，再把编辑页从返回栈弹掉（按返回不会回到编辑页）
              if (!exportReturned) {
                exportReturned = true
                parentFragmentManager.setFragmentResult(
                  HomeFragment.REQUEST_EXPORT_SAVED,
                  bundleOf(
                    HomeFragment.KEY_EXPORT_LOCATION to export.location,
                    HomeFragment.KEY_EXPORT_URI to export.uri.toString(),
                  ),
                )
                if (parentFragmentManager.backStackEntryCount > 0) parentFragmentManager.popBackStack() else showOverlay()
              }
            } else {
              showOverlay()
            }
          }
        }
        launch { viewModel.cover.collect { showOverlay() } }
        launch { stickers.selectedId.collect { layer.selectedId = it } }
        launch { stickers.bitmaps.collect { layer.bitmaps = it } }
        launch { viewModel.trim.collect { trimRange.trim = it } }
        launch { viewModel.thumbnails.collect { trimRange.thumbnails = it } }
        launch {
          viewModel.videoAspectRatio.collect {
            frameBox.aspectRatio = it
            trimRange.aspectRatio = it
          }
        }
        launch {
          viewModel.isPlaying.collect {
            playButton.setImageResource(if (it) R.drawable.ic_pause else R.drawable.ic_play)
          }
        }
        launch {
          viewModel.playbackFailed.collect { errorText.visibility = if (it) View.VISIBLE else View.GONE }
        }
        // 每帧一次：时间轴上的播放头、贴纸的位置、时间文本。
        // 播放器报的是保留区间内的时间，先换成原视频时间：跟随贴纸和播放头用的都是原视频时间
        var shownLayout: StickerLayout? = null
        var shownText: String? = null
        while (true) {
          awaitFrame()
          val sourceTimeMs = viewModel.currentSourceTimeMs
          if (!scrubbing) trimRange.playbackTimeMs = sourceTimeMs
          // 位置变了，或者布局变了（贴纸被拖了、删了、加了跟随贴纸），才重新解析贴纸的位置
          val layout = stickers.layout.value
          if (sourceTimeMs != shownTimeMs || layout !== shownLayout) {
            shownTimeMs = sourceTimeMs
            shownLayout = layout
            if (layout.tracks.isEmpty()) {
              layer.layout = layout
            } else {
              // 跟随贴纸的宽高分别按脸框宽高算，不再需要知道画面的高宽比
              val resolved = FollowResolver.stickersAt(layout, sourceTimeMs)
              // 选中的正好是一张这一刻没有脸的跟随贴纸：它不画了、也点不到，取消选中
              val selectedId = stickers.selectedId.value
              if (selectedId != null && resolved.none { it.id == selectedId }) stickers.select(null)
              layer.layout = layout.copy(stickers = resolved)
            }
          }
          // 时间文本每秒才变一次。每帧都赋值会让它不停地重新排版，没变就别碰它
          val text = formatTime(viewModel.currentPositionMs, viewModel.durationMs)
          if (text != shownText) {
            shownText = text
            timeText.text = text
          }
        }
      }
    }
  }

  override fun onStop() {
    super.onStop()
    // 退到后台不再出声
    viewModel.pause()
  }

  override fun onDestroyView() {
    // 断开 View 和播放器的引用，免得旋转后旧 View 被播放器的监听器攥着放不掉
    playerView?.player = null
    playerView = null
    super.onDestroyView()
  }

  /**
   * 等到屏幕的下一帧再继续，之后改的贴纸层会在同一帧里画出来。
   * 直接用 Choreographer：工程依赖的 kotlinx-coroutines 1.10.2 里没有 withFrameNanos 这样的逐帧等待。
   * 只能在主线程的协程里调用。
   */
  private suspend fun awaitFrame() = suspendCancellableCoroutine { cont ->
    val choreographer = Choreographer.getInstance()
    val callback = Choreographer.FrameCallback { cont.resume(Unit) }
    choreographer.postFrameCallback(callback)
    // 协程取消时把还没轮到的回调撤掉
    cont.invokeOnCancellation { choreographer.removeFrameCallback(callback) }
  }

  /** 「当前播放位置 / 保留时长」 */
  private fun formatTime(positionMs: Long, durationMs: Long): String =
    getString(R.string.editor_time, clock(positionMs), clock(durationMs))

  /** 毫秒 → m:ss */
  private fun clock(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
  }

  companion object {
    private const val ARG_URI = "uri"

    fun newInstance(uri: Uri): EditorFragment =
      EditorFragment().apply { arguments = Bundle().apply { putString(ARG_URI, uri.toString()) } }
  }
}
