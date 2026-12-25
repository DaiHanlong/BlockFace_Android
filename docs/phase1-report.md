# blockFace v1 — 阶段 1（M0 + M1）交付报告

- 日期：2026-12-22
- 结论：三条验证命令全部通过，APK 可以安装。
- **重要前提：本机没有真机和模拟器，这些代码没有在任何设备上运行过。** 下面第 4 节的真机清单是第一次真正运行，请按顺序测。

## 1. 做了什么

**M0（与 UI 框架无关的部分）**

- 脚手架：`settings.gradle.kts`、`gradle.properties`、wrapper、`local.properties` 从 MyTodoList 原样复制（只改了工程名）；`.gitignore` 从 LongGeMusic 复制；version catalog。
- `model/`：`Sticker`、`StickerLayout`（含 JSON 编解码，损坏时回到空布局）。
- `geometry/StickerGeometry.kt`：`rectIn`、`hitTest`、`applyGesture` 三个纯函数，外加 `TransformGesture`、`Bounds`。
- `render/`：`StickerRenderer.draw()`（只依赖 `android.graphics.Canvas`）、`StickerBitmaps`（LruCache，IO 线程解码）。
- `data/`：`LayoutStore`（AtomicFile）、`StickerImporter`（长边 ≤1024、按 EXIF 转正、存 PNG）。
- 单测 23 个：`StickerGeometryTest` 14 个，`LayoutCodecTest` 9 个。

**M1（传统 View：Activity + Fragment + XML）**

- `MainActivity`：单 Activity，一个 `FragmentContainerView`，根布局加系统栏 padding。
- `ui/home/HomeFragment`：只有「导入视频」入口（SAF，`video/*`，持久化 URI 授权）。
- `ui/editor/`：
  - `EditorFragment`：画面 + 播放控制条（播放/暂停、SeekBar、时间）+「添加贴纸」。
  - `EditorViewModel`：`AndroidViewModel`，播放器在 `onCleared()` 释放。
  - `FrameBox`：按视频宽高比约束尺寸的 `FrameLayout`，里面叠 `PlayerView` 和贴纸层。
  - `StickerLayerView`：画贴纸、选中框、删除钮；点选、单指拖动、双指缩放旋转。
  - `StickerPicker`：`BottomSheetDialog`，3 个内置贴纸 + 「从相册选图」。
- 资源：4 个布局、3 个内置贴纸（笑脸、爱心、遮挡条）、图标、深色主题（品牌色琥珀黄）、中文 `strings.xml`。
- 计划文件已加「2026-12-22 讨论后的变更」一节（五条已批准的修改，其中第 5 条是 UI 改用 View）。

**文件清单**（`build/`、`.gradle/`、`.kotlin/` 是构建产物，未列）

```
.gitignore  build.gradle.kts  settings.gradle.kts  gradle.properties  local.properties
gradlew  gradlew.bat  gradle/libs.versions.toml  gradle/wrapper/{gradle-wrapper.jar,gradle-wrapper.properties}
app/build.gradle.kts  app/proguard-rules.pro  app/src/main/AndroidManifest.xml
app/src/main/kotlin/com/blockface/app/
  BlockFaceApp.kt  MainActivity.kt
  data/LayoutStore.kt  data/StickerImporter.kt
  geometry/StickerGeometry.kt
  model/Sticker.kt  model/StickerLayout.kt
  render/StickerBitmaps.kt  render/StickerRenderer.kt
  ui/home/HomeFragment.kt
  ui/editor/EditorFragment.kt  EditorViewModel.kt  FrameBox.kt  StickerLayerView.kt  StickerPicker.kt
app/src/main/res/
  layout/activity_main.xml  fragment_home.xml  fragment_editor.xml  dialog_sticker_picker.xml
  values/strings.xml  themes.xml  colors.xml
  drawable/sticker_smile.xml  sticker_heart.xml  sticker_block.xml  ic_play.xml  ic_pause.xml  ic_add.xml  ic_video.xml  ic_launcher_foreground.xml  bg_error_tip.xml
  mipmap-anydpi-v26/ic_launcher.xml
app/src/test/kotlin/com/blockface/app/geometry/StickerGeometryTest.kt  model/LayoutCodecTest.kt
docs/phase1-report.md（本文件）
```

修改过的已有文件：只有 `.zcode/plans/plan-sess_d7f6cf97-8316-4795-9e0d-befd7289ffc0.md`（加了一节，原文未动）。

**没有做、留给阶段 2 的**：`ui/export/`、`ui/camera/`、`VideoExporter`、`MediaSaver`、首页「相机录制」入口、编辑页「导出」按钮、`geometry/FrameTransform.kt`、`AGENTS.md`（M4）。

## 2. 验证结果

| 命令（Git Bash，带 `JAVA_HOME=D:/android_install/jdk-21.0.2`） | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过，Kotlin 0 错误 0 警告 |
| `./gradlew :app:testDebugUnitTest` | 通过，23 个测试全过，0 失败 |
| `./gradlew :app:assembleDebug` | 通过 |

- APK：`D:\myApps\blockFace\app\build\outputs\apk\debug\app-debug.apk`，**10,521,180 字节（约 10.04 MB）**。
- 安装：`E:/androidsdk/platform-tools/adb install -r app/build/outputs/apk/debug/app-debug.apk`
- 额外跑了 `:app:lintDebug`（不在要求内）：0 错误，22 条警告。警告是「有新版本可用」10 条（版本是锁定的，不动）、KTX 写法建议 5 条、其余 6 条是风格或可选提示，都不影响运行。

## 3. 与计划或说明不一致的地方

1. **UI 框架换成 View**（龙哥已定）。不用 Compose 和 Navigation 3，写法照 LongGeMusic：`findViewById`、Fragment 返回栈、`by viewModels()` + `AndroidViewModel`、`StateFlow` + `repeatOnLifecycle(STARTED)`。计划里所有 Compose、`NavKey`、`Theme.kt` 的写法都作废。
2. **画面宽高比不按旋转交换宽高**。查过 Media3 1.11.1 源码：`VideoSize.unappliedRotationDegrees` 已标 `@Deprecated`、恒为 0，播放器上报的 `videoSize` 就是竖直显示方向的尺寸；`PlayerView` 内部也按 `width × pixelWidthHeightRatio / height` 算。所以直接用，这样画面框和 PlayerView 的算法一致。
3. **`applyGesture` 的签名和计划不同**：多了 `frameW`、`frameH`（边界钳制需要画面尺寸），四个增量参数打包成 `TransformGesture`。
4. **`FrameTransform.kt` 没写**。它只给相机页用，坐标基准已经改成 `Frame.cropRect`，等阶段 2 写相机页时一起写，那时才能对着真实 `Frame` 验证。
5. **贴纸位图不直接从 LruCache 取**。`StickerRenderer` 和三个宿主共用同一个绘制器这一点没变；但编辑页的 ViewModel 自己持有当前布局的位图。原因：缓存预算只有应用堆的 1/16，贴纸一多，缓存会把还在画面上的位图淘汰掉，贴纸会凭空消失。`StickerBitmaps.load()` 的接口不变。
6. **lifecycle 实际解析到 2.10.0，不是 catalog 里写的 2.9.4**。`fragment-ktx:1.9.1` 带的依赖组约束把它抬上去了；LongGeMusic 也是同样的结果，两个工程一致，没有强制改。
7. **自定义图片的解码放在 `StickerImporter.kt`**，不在计划写的 `StickerBitmaps.kt` 下（一个完整流程放在一起更好读）。导入器只负责落盘并返回文件名，显示时的解码复用 `StickerBitmaps`。
8. **主题和品牌色是我定的**：固定深色、琥珀黄 `#F5B544`，写法照 LongGeMusic。没人给过规范，要改只动 `themes.xml` 和 `colors.xml`。
9. `proguard-rules.pro` 建了一个（计划的结构里有，MyTodoList 里其实没有这个文件）。

**查证过的 API 和结论**

- Media3 1.11.1 `PlayerView`：`app:use_controller` 默认 true，必须关；`resize_mode` 默认就是 fit，没动。`setPlayer`、`useController`、`Player.Listener`、`VideoSize` 的字段都是稳定 API，不需要 `@OptIn(UnstableApi)`。
- `ContentResolver.takePersistableUriPermission(Uri, int)` 和 `Intent.FLAG_GRANT_READ_URI_PERMISSION`：对着本机 SDK 的 `android.jar` 核对过。持久化数量超上限会抛 `SecurityException`，已捕获，失败不影响本次使用。
- `android.util.AtomicFile.readFully()`：文件不存在时返回空内容。
- Compose 时期查到的两条（现在用不上，留个记录）：Media3 `PlayerView.updateAspectRatio()` 的算法；`lifecycle-viewmodel-navigation3` 最低版本是 2.10.0，会把整个 lifecycle 抬上去。

## 4. 需要真机验证的点

准备三段视频：横拍、手机竖拍（带 90° 旋转信息）、一段大视频（4K 或时间较长的）。日志用 `adb logcat -s BLOCK_FACE` 过滤。

| 验证什么 | 步骤 | 不对的话改哪里 |
| --- | --- | --- |
| 导入并进入编辑页 | 首页点「导入视频」→ 选一段 → 自动进入编辑页并开始播放 | 没反应看日志；进去了但黑屏或提示「无法播放」看 `EditorViewModel` 里 `onPlayerError` 打的异常（多半是机型不支持这种编码） |
| **竖拍视频方向** | 导入手机竖拍的视频：画面应该是竖的，上下不颠倒，没有被拉扁 | 方向不对（画面躺倒）先记录机型和系统版本；被拉扁或有黑边看 `EditorViewModel.videoAspectRatio` 和 `FrameBox.onMeasure` |
| **画面有没有黑边** | 横拍、竖拍各看一次。加一张贴纸拖到四个角：贴纸应该正好贴着画面边缘被裁掉，不会延伸到黑边上 | 同上一行 |
| **拖动手感** | 按住一张没选中的贴纸直接拖：应该立刻选中并跟手。把贴纸往画面外拖：中心到画面边缘就停住，贴纸至少留一半在画面里 | 起跳或跟手慢看 `StickerLayerView.moveOneFinger`；停住的位置不对看 `StickerGeometry.applyGesture` 里的 `coerceIn` |
| **缩放、旋转手感** | 两指：第一根手指按在贴纸上，或者先点选中再任意两指。贴纸应跟着两指中点移动、按间距比例缩放、跟着两指连线转。手指捏住贴纸的那个点应一直在手指下 | 增量不对看 `StickerLayerView.moveTwoFingers`；「捏住的点跑偏」看 `StickerGeometry.applyGesture` |
| 第三根手指误触 | 两指操作中途再按下一根手指再抬起任意一根：贴纸不应跳动 | `StickerLayerView.onPointerUp` |
| **删除** | 点贴纸选中 → 点右上角红色按钮 → 删除。把贴纸拖到贴边：按钮仍在画面内，点得到 | 按钮位置看 `deleteButtonCenter`，点击范围是 `deleteHitRadius`（22dp） |
| 点空白处 | 取消选中；在空白处拖动不移动任何贴纸（有意这样设计，要改说一声） | — |
| 从相册选图 | 选一张手机竖拍的 JPEG（带方向信息）：贴纸应该朝上。再选一张超大图：能加上，不卡死不崩 | `StickerImporter.applyExif` 和 `decodeUpright` |
| 贴纸上限 | 加到第 21 张：提示「最多只能放 20 张贴纸」 | `EditorViewModel.hasRoom` |
| 旋转屏幕 | 播放不中断，贴纸都在，进度条继续走 | `EditorFragment.onViewCreated` 和 `EditorViewModel` 的作用域 |
| 切后台、按返回 | 切后台声音停；按返回回到首页，声音停。logcat 里没有泄漏警告 | `EditorFragment.onStop`、`onDestroyView`、`EditorViewModel.onCleared` |
| 系统栏 | 刘海屏和手势导航下，播放按钮和「添加贴纸」不被系统栏挡住 | `MainActivity` 里给根布局加 padding 的那段 |
| 最低系统 | Android 8.0（API 26）的机器装上不崩 | `themes.xml` 里 `windowLightNavigationBar` 只对 27 及以上生效 |

## 5. 给阶段 2 的备注

**导出**

- 直接调 `StickerRenderer.draw(canvas, stickers, frameW, frameH, bitmaps)` 画到整帧透明 Bitmap 上。`bitmaps` 要先用 `StickerBitmaps.load()` 取齐（它是 suspend，在 IO 线程解码）。
- 编辑页**不保存布局**（每次进入都是空的）。导出时需要当前布局，直接用 `EditorViewModel.layout`。如果要做到离开页面后还能导出，用 `LayoutStore(context, 文件名)`，它已经可用：文件不存在或损坏时返回空布局。
- 编辑页的坐标系就是竖直显示方向，和 Transformer 效果链里的帧方向一致（已核实），整帧位图按输出帧的尺寸建就行。
- 贴纸位图长边最大 1024，而导出帧长边是 1920：贴纸放大到比画面还宽时会略糊，编辑页里也是同样效果，所见即所得。想更清楚，把 `StickerBitmaps.MAX_LONG_SIDE` 调大。
- 贴纸超出画面的部分：编辑页靠 View 的边界裁掉，导出靠 Bitmap 的边界裁掉，两边一致。选中框和删除钮只画在 `StickerLayerView` 里，不会进成片。
- 视频 URI 的只读授权已经在 `HomeFragment` 持久化，Transformer 读同一个 URI 没问题。授权从不释放，超上限后只是不再持久化，不崩溃；要清理用 `releasePersistableUriPermission`。
- 导出时页面常亮、显示进度、可取消，离开页面就取消并删临时文件（已批准的修改第 3 条）。

**相机页**

- 复用 `StickerLayerView`。坐标换算的入口是 `toFrameX` / `toFrameY`（触摸）和 `onDraw`（绘制）。加 `mirrorX` 时：触摸的 x 取反；`onDraw` 里先 `canvas.scale(-1, 1, width / 2f)` 再调 `StickerRenderer.draw`，选中框和删除钮也走同一个翻转。两指旋转的角度会随 x 取反自动变号，不用另外处理。
- 预览用 `PreviewView` 加 `StickerLayerView`，叠在 `FrameBox` 里（和 `fragment_editor.xml` 同样的结构），`FrameBox.aspectRatio` 按 `preview.resolutionInfo` 更新。
- `FrameBox` 用 EXACTLY 约束子 View，所以预览流的比例必须和它一致，否则贴纸和画面对不上。用 `UseCaseGroup` 加 `ViewPort`（16:9）保证这一点。
- `BlockFaceApp.cameraLayoutStore` 已经建好（`filesDir/camera_layout.json`）。
- `geometry/FrameTransform.kt` 还没写：竖直坐标和 `Frame.cropRect` 内缓冲坐标的换算，基准用 `cropRect`。
- `StickerBitmaps` 出来的是 ARGB_8888 普通位图，可以直接用在 `overlayCanvas` 上。
- Manifest 目前没有任何权限，相机页要加 `CAMERA` 和 `RECORD_AUDIO`。

**接手的人要知道的**

- `D:\android_install\` 下的同门项目是只读的，**不要在那里跑 `gradlew`**，查询类命令也不行。我在这次任务里为了对比依赖版本，在 LongGeMusic 目录跑过一次 `dependencyInsight`：只刷新了它自己被 gitignore 的 `.gradle/` 缓存，核实过没有改动任何源码、资源和构建产物。
- 增量打包出来的 APK 可能偏大（见过 12 MB），`clean` 之后是 10 MB，交付以 clean 构建为准。

**本次创建后又删除的文件**：`build/preview/preview.html`、`build/preview/preview.png`（渲染手写矢量图的临时预览，已删）。
