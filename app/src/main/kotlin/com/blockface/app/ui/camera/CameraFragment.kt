package com.blockface.app.ui.camera

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.blockface.app.R
import com.blockface.app.geometry.FollowResolver
import com.blockface.app.geometry.TransformGesture
import com.blockface.app.ui.common.ProcessingOverlay
import com.blockface.app.ui.editor.FrameBox
import com.blockface.app.ui.editor.StickerLayerView
import com.blockface.app.ui.editor.StickerPicker
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

private const val TAG = "BLOCK_FACE"

/**
 * 相机页：上面是画面（PreviewView + 贴纸层），录制时画面上方有红点和已录时长的提示，下面是添加贴纸、录制、切换摄像头。
 * 录后补画时显示「处理中」覆盖层，可以取消。
 * 相机权限被拒时显示去系统设置的引导；麦克风权限被拒时提示将录制无声视频。
 */
class CameraFragment : Fragment(R.layout.fragment_camera) {

  private val viewModel: CameraViewModel by viewModels()

  // 相机和麦克风权限一起申请。系统会逐个弹窗，拒绝的不再打扰
  private val requestPermissions =
    registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
      Log.i(TAG, "permission result: $result")
      viewModel.requestBind()
      // 回调时页面的 View 可能已经不在了，比如中途 Activity 被重建
      view?.let { updatePermissionViews(it) }
    }

  // 从相册选图做贴纸
  private val pickImage =
    registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) viewModel.stickers.importImage(uri)
    }

  // 给相机页「遮挡人脸」从相册选图：先复制进贴纸目录，再拿它做实时遮挡的贴纸
  private val pickCoverImage =
    registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri != null) viewModel.setCoverFromGallery(uri)
    }

  /** onDetach 时 Fragment 已经和 Activity 解绑，取不到 Activity，所以进来时先记下 */
  private var hostActivity: Activity? = null

  override fun onAttach(context: Context) {
    super.onAttach(context)
    Log.i(TAG, "camera fragment attached")
    val activity = context as? Activity ?: return
    hostActivity = activity
    // 相机页 v1 只支持竖屏：锁定竖屏，画面框和成片的方向才对得上
    activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    Log.i(TAG, "camera fragment view created")
    val previewView = view.findViewById<PreviewView>(R.id.preview_view)
    val frameBox = view.findViewById<FrameBox>(R.id.frame_box)
    val layer = view.findViewById<StickerLayerView>(R.id.sticker_layer)
    val recordButton = view.findViewById<Button>(R.id.btn_record)
    val switchButton = view.findViewById<Button>(R.id.btn_switch_camera)
    val recordHint = view.findViewById<View>(R.id.record_hint)
    val recordDot = view.findViewById<View>(R.id.record_dot)
    val recordTime = view.findViewById<TextView>(R.id.record_time)
    val coverButton = view.findViewById<Button>(R.id.btn_cover_face)
    val coverPickButton = view.findViewById<Button>(R.id.btn_cover_pick)
    val coverHint = view.findViewById<TextView>(R.id.cover_hint)
    val stickers = viewModel.stickers

    // 录制按钮平时的底色和字色：录完要还原成它们。录制中换成红底白字，红色就是提示里红点的颜色
    val idleTint = recordButton.backgroundTintList
    val idleTextColor = recordButton.textColors
    val redTint = ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.camera_record_red))
    val whiteText = ColorStateList.valueOf(Color.WHITE)
    val blink = AnimationUtils.loadAnimation(requireContext(), R.anim.record_blink)

    layer.callbacks =
      object : StickerLayerView.Callbacks {
        override fun onSelect(id: String?) = stickers.select(id)

        override fun onDelete(id: String) = stickers.remove(id)

        override fun onTransform(id: String, gesture: TransformGesture, frameW: Float, frameH: Float) =
          stickers.transform(id, gesture, frameW, frameH)
      }
    recordButton.setOnClickListener { viewModel.toggleRecording() }
    switchButton.setOnClickListener { viewModel.toggleCamera() }
    view.findViewById<Button>(R.id.btn_add_sticker).setOnClickListener {
      StickerPicker(requireContext(), stickers::addBuiltin) { pickImage.launch(arrayOf("image/*")) }.show()
    }
    coverButton.setOnClickListener { viewModel.toggleCover() }
    coverPickButton.setOnClickListener {
      StickerPicker(requireContext(), viewModel::setCoverSticker) { pickCoverImage.launch(arrayOf("image/*")) }
        .apply { titleRes = R.string.cover_pick_sticker }
        .show()
    }
    view.findViewById<Button>(R.id.btn_open_settings).setOnClickListener {
      // 权限被永久拒绝后系统不再弹窗，只能引导去系统设置
      startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + requireContext().packageName))
      )
    }
    val overlay =
      ProcessingOverlay(
        view.findViewById(R.id.overlay_camera),
        onCancel = { viewModel.cancelProcessing() },
        // 相机页只用它显示进度，不会出现结果界面
        onDismiss = {},
      )

    viewLifecycleOwner.lifecycleScope.launch {
      // 页面 STOPPED 时这些收集自动停；回到前台重新请求绑定相机（已经绑好的话 bind() 会跳过）
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        // 先请求、再开始收集：这样每次回到前台只会绑定一次
        viewModel.requestBind()
        updatePermissionViews(view)
        launch { viewModel.bindRequests.collect { viewModel.bind(viewLifecycleOwner, previewView) } }
        launch { stickers.layout.collect { layer.layout = it } }
        launch { stickers.selectedId.collect { layer.selectedId = it } }
        launch {
          // 固定贴纸位图 + 遮挡贴纸位图，以及叠在最上面的实时遮挡贴纸（只画、不参与点选）
          combine(viewModel.cover, viewModel.liveFaces, stickers.bitmaps) { cover, faces, bitmaps ->
            val template = cover.template
            val overlay =
              if (template != null && faces.isNotEmpty()) {
                FollowResolver.coverStickers(template, faces)
              } else {
                emptyList()
              }
            val withCover =
              if (template != null && cover.bitmap != null) {
                bitmaps + (cover.imagePath!! to cover.bitmap)
              } else {
                bitmaps
              }
            withCover to overlay
          }.collect { (bitmaps, overlay) ->
            layer.bitmaps = bitmaps
            layer.overlayStickers = overlay
          }
        }
        launch {
          viewModel.cover.collect { cover ->
            coverButton.setText(if (cover.enabled) R.string.camera_cover_disable else R.string.editor_cover_faces)
            coverPickButton.visibility = if (cover.enabled) View.VISIBLE else View.GONE
          }
        }
        launch {
          viewModel.coverFallback.collect { coverHint.visibility = if (it) View.VISIBLE else View.GONE }
        }
        launch { viewModel.mirrorX.collect { layer.mirrorX = it } }
        launch { viewModel.aspectRatio.collect { frameBox.aspectRatio = it } }
        launch {
          viewModel.recording.collect { recording ->
            recordButton.setText(if (recording) R.string.camera_stop else R.string.camera_record)
            switchButton.isEnabled = !recording
            // 录制中不能开/关或更换遮挡贴纸，免得中途换绑定
            coverButton.isEnabled = !recording
            coverPickButton.isEnabled = !recording
            recordButton.backgroundTintList = if (recording) redTint else idleTint
            recordButton.setTextColor(if (recording) whiteText else idleTextColor)
            recordHint.visibility = if (recording) View.VISIBLE else View.GONE
            // 红点在提示亮着的时候一直闪；每次回到前台重新收集，等于再让它闪一次
            if (recording) recordDot.startAnimation(blink) else recordDot.clearAnimation()
          }
        }
        launch { viewModel.recordedSeconds.collect { recordTime.text = clock(it) } }
        launch {
          viewModel.processing.collect { processing ->
            if (processing == null) overlay.hide() else overlay.showProgress(R.string.camera_processing, processing.percent)
          }
        }
      }
    }

    // 进入页面先申请权限；已经给过的系统会直接回调
    requestPermissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
  }

  override fun onDetach() {
    // 离开时恢复成「未指定」，也就是应用的默认状态（全应用只有相机页设置方向）。
    // 不恢复进来时记下的值：锁定竖屏本身就可能引起 Activity 重建，重建后的 Fragment 记下的很可能已经是竖屏了
    hostActivity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    hostActivity = null
    super.onDetach()
  }

  /** 相机权限没给：显示去设置的引导、禁用录制；给了但麦克风没给：提示将录制无声视频 */
  private fun updatePermissionViews(view: View) {
    val context = requireContext()
    val cameraGranted = isGranted(context, Manifest.permission.CAMERA)
    val micGranted = isGranted(context, Manifest.permission.RECORD_AUDIO)
    view.findViewById<View>(R.id.permission_guide).visibility = if (cameraGranted) View.GONE else View.VISIBLE
    view.findViewById<Button>(R.id.btn_record).isEnabled = cameraGranted
    view.findViewById<View>(R.id.mic_hint).visibility =
      if (cameraGranted && !micGranted) View.VISIBLE else View.GONE
  }

  private fun isGranted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

  /** 秒 → m:ss，录制提示用 */
  private fun clock(seconds: Long): String = "%d:%02d".format(seconds / 60, seconds % 60)
}
