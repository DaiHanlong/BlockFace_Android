# blockFace v1 — 阶段 2（M2 导出 + M3 相机页 + M4 收尾）报告

- 日期：2026-12-22
- 结论：四条命令全部通过，APK 可以安装。
- **重要前提：本机没有真机和模拟器，M2、M3 的代码都没有在任何设备上运行过。** 相机页和导出都涉及设备相关的行为，第 4 节的真机清单是第一次真正运行。

## 1. 做了什么

**M2 导出**

- `ui/export/VideoExporter.kt`：挂起函数 `export()`，用 Media3 Transformer 把贴纸烧录进视频。输入可以是 content Uri 或本地文件，输出可以发布到相册（`Target.ToGallery`）或写到指定文件（`Target.ToFile`）。
- `ui/export/MediaSaver.kt`：Android 10 及以上发布到相册 `Movies/blockFace`（`IS_PENDING` 两阶段写入）；Android 9 及以下写到应用专属目录；用系统播放器「打开」。
- 编辑页加了「导出」按钮和导出覆盖层（进度 + 取消，不用 Dialog）。导出期间 `keepScreenOn`，用的是点击那一刻的布局快照。导出任务在 `viewModelScope` 里，离开页面自动取消，临时文件在 `finally` 里删。
- Manifest 加了 FileProvider（Android 9 及以下的成品要靠它才能「打开」）。

**M3 相机页**

- 页面基础：首页「相机录制」入口；`CameraFragment` + `CameraViewModel`（`AndroidViewModel`，Fragment 作用域）；`FrameBox` 里叠放 `PreviewView` 和 `StickerLayerView`；录制 / 切换摄像头 / 添加贴纸；竖屏锁定；画面常亮；权限申请和引导；贴纸布局 500ms 防抖存到 `camera_layout.json`。
- 绑定：`UseCaseGroup`（16:9 的 `Preview` + FHD 的 `VideoCapture<Recorder>` + 16:9 的 `ViewPort`），`bindToLifecycle(viewLifecycleOwner, …)`。
- 录后补画（回退路径）：录到 `cacheDir/record/<name>.mp4`，录完用停止那一刻的布局快照调 `VideoExporter` 补画并发布，再删中间文件。处理期间显示覆盖层，可取消，取消删两个临时文件。
- 实时效果（主路径）：`OverlayEffect(CameraEffect.VIDEO_CAPTURE, 0, handler, errorListener)` 加进同一个分组；直接录到相册（Android 9 及以下直接写到应用专属目录）。坐标基准是 `frame.cropRect`，映射在纯 Kotlin 的 `FrameTransform` 里；绘制在专门的一条线程上，只做绘制，每帧用最新的布局（`@Volatile` 引用）。
- 回退：带效果的分组绑定抛异常、效果的 `errorListener` 报错、或调试开关 `CameraViewModel.DEBUG_FORCE_FALLBACK = true`，都重新绑定成不带效果的分组，走录后补画。
- 前置镜像：Android 13 及以上 `Preview.Builder.setMirrorMode(MIRROR_MODE_OFF)`；Android 12L 及以下贴纸层整体左右翻转（`StickerLayerView.mirrorX`，接在阶段 1 留的坐标互转入口上，实现在 `geometry/LayerMapping.kt`）。切换前后摄会重新计算。
- 日志（tag `BLOCK_FACE`）：绑定结果、每次绑定的第一帧（`cropRect` / `rotationDegrees` / `size` / `isMirroring`）、`mirrorX` 的取值和依据、成片尺寸。

**M4 收尾**

- 权限引导和错误提示全部中文，文案都在 `strings.xml`。
- 写了 `AGENTS.md`（项目简介、构建命令、技术栈与版本、架构与分层、约定、已知坑，含已核实的事实、校准开关和常量）。
- 没有做前台服务（按已批准的修改）。

**顺带做的重构**：贴纸布局的状态从编辑页 ViewModel 抽成了 `ui/common/StickerEditor`，编辑页和相机页共用；覆盖层抽成了 `ui/common/ProcessingOverlay`，两个页面共用。

## 2. 验证结果

| 命令（Git Bash，带 `JAVA_HOME=D:/android_install/jdk-21.0.2`） | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过，Kotlin 0 错误 0 警告 |
| `./gradlew :app:testDebugUnitTest` | 通过，36 个测试全过（新增 `FrameTransformTest` 9 个、`LayerMappingTest` 4 个） |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:lintDebug` | 通过，0 错误 30 警告 |

- 最终 APK 用干净构建：`./gradlew :app:clean :app:assembleDebug` → `D:\myApps\blockFace\app\build\outputs\apk\debug\app-debug.apk`，**13,500,494 字节（约 12.9 MB）**。
- 安装：`E:/androidsdk/platform-tools/adb install -r app/build/outputs/apk/debug/app-debug.apk`
- lint 的 30 条警告：「有新版本可用」12 条（版本是锁定的，不动）、KTX 写法建议 9 条、其余 9 条是风格或可选提示。其中两条和本阶段的新代码有关，都是有意为之：`SourceLockedOrientationActivity`（相机页只支持竖屏）、`Overdraw`（覆盖层背景）。

## 3. 和计划或本说明不一致的地方

1. **`Presentation` 没有 `createForWidth`**。1.11.1 只有 `createForHeight`、`createForWidthAndHeight` 等。我统一用 `createForWidthAndHeight(w, h, LAYOUT_SCALE_TO_FIT_WITH_CROP)`，两个方向都直接给出输出尺寸：长边超过 1920 时缩到 1920，短边按比例取整。这样位图尺寸和输出帧尺寸由构造保证完全相等，不依赖取整规则。
2. **`Composition.Builder` 不接受单个 `EditedMediaItem`**（1.11.1 里那个构造函数已不可用），要用 `EditedMediaItemSequence.withAudioAndVideoFrom(listOf(item))`。
3. **`ViewPort(Rational, int)` 构造函数在 CameraX 1.7.0 里是包内私有的**，用的是 `ViewPort.Builder(Rational(16, 9), Surface.ROTATION_0).build()`，含义不变。
4. **方向恢复没有按字面写在 `onDetach` 里**。`onDetach()` 被调用时 Fragment 已经和 Activity 解绑，`requireActivity()` 会抛异常。改成 `onAttach` 时记下 Activity 引用，`onDetach` 时用它恢复。
5. **实时效果每帧自己清一次画布**。CameraX 1.7.0 的源码只在输入尺寸变化时清一次叠加层，之后每帧的旧内容还在；不清的话贴纸会拖影。
6. **`MediaSaver` 放在 `ui/export/`**（计划的结构里是 `data/MediaSaver.kt`），和 `VideoExporter` 放一起。没有写 `ExportSheet.kt`，覆盖层是共享的 `ProcessingOverlay`。
7. **Android 9 及以下的「实时效果」路径直接录到应用专属目录**，不经过 MediaStore（那需要存储权限，v1 不申请）。
8. **HDR 模式**显式设成 `HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL`。查到 1.11.1 的文档写明「SDR 输入不受影响」，所以对普通视频没有副作用；HDR 输入在 Android 10 以下会导出失败，给了提示。
9. **Android 9 及以下读不到旋转角元数据**（`METADATA_KEY_VIDEO_ROTATION` 是 Android 10 才公开的），回退成解一帧出来量尺寸。
10. **加了 FileProvider**（Manifest 和 `res/xml/file_paths.xml`），这是「打开」按钮在 Android 9 及以下能工作的前提。

**查证过的 API 和结论**

- Media3 1.11.1（读的是该版本的源码包）：`Presentation.configure` 的取整；`Effects` 的参数顺序是（音频, 视频）；`OverlayEffect` 只有 `(List<TextureOverlay>)` 一个构造函数；HDR 模式的取值和默认值（默认 `KEEP_HDR`）；`Transformer.cancel()` 在没有导出进行时是空操作；`Transformer.Listener.onCompleted / onError` 的签名；`ExportException` 的错误码。
- Media3 的 `@UnstableApi` 用的是 androidx 版的 `@RequiresOptIn`，必须写 `@androidx.annotation.OptIn(UnstableApi::class)`，Kotlin 的 `@OptIn` 对它无效。
- CameraX 1.7.0（源码包 + 官方参考应用）：`UseCaseGroup.Builder` 的 `setViewPort / addUseCase / addEffect`；`OverlayEffect(int, int, Handler, Consumer<Throwable>)` 和 `setOnDrawListener(Function<Frame, Boolean>)`；`Frame` 的 `getCropRect / getRotationDegrees / getSize / isMirroring / getOverlayCanvas`；`Preview.getResolutionInfo()` 同步返回可空值；`PendingRecording.withAudioEnabled()` 带 `@RequiresPermission(RECORD_AUDIO)`；`Recorder.prepareRecording` 只接受具体的输出类型；`VideoRecordEvent.Finalize` 的错误码。这些 API 上都没有实验性注解。
- `MediaMetadataRetriever.release()` 和 `getFrameAtTime(long)` 在 API 28 的 SDK 里就有。

## 4. 真机验证清单

准备：横拍、竖拍（手机拍的，带 90° 旋转信息）、4K 各一段视频；一台 Android 12 或更低的手机（验证前置镜像）和一台 Android 13 及以上的更好。日志用 `adb logcat -s BLOCK_FACE` 过滤。

### 4.1 导入和编辑

阶段 1 的清单仍然有效（`docs/phase1-report.md` 第 4 节）。这次新加的部分：

| 步骤 | 预期 | 不对时 |
| --- | --- | --- |
| 放几张贴纸后按返回再进同一个视频 | 贴纸是空的（每次进入都是新布局，有意这样设计） | — |

### 4.2 导出

| 步骤 | 预期 | 不对时改哪里、看哪条日志 |
| --- | --- | --- |
| 放几张贴纸（含旋转过的、贴近边缘的）→ 点「导出」 | 出现覆盖层，进度条有百分比或来回滚动 | 没反应：`btn_export` 的点击是否到了 `EditorViewModel.export()` |
| 等它完成 | 显示「已保存到 Movies/blockFace/…」，点「打开」能播，点「关闭」回到编辑页 | 打不开（Android 9 及以下）：FileProvider 的配置 |
| 检查成片 | 贴纸的位置、大小、旋转和编辑页看到的一致；声音还在 | 见下面两条 |
| 导出中途点「取消」 | 立刻回到编辑页，没有成品，`cacheDir/export` 下没有残留文件 | `VideoExporter.export()` 的 `finally` |
| 横拍、竖拍、4K 各导出一次 | logcat：`export start: input=AxB, frame=CxD, bitmap=CxD`。**frame 和 bitmap 必须完全相同**，长边不超过 1920 | 见下面两条 |
| 离开编辑页触发取消 | 按返回键，导出停止，没有残留文件 | 同「取消」那一行 |

不对时的两种情况：

- **贴纸整体偏移或比例不对**（校准 B：「整帧位图 1:1 铺满输出帧」的假设在这台机器上不成立）：日志里 frame 和 bitmap 是否一致。一致但成片仍然偏，把 `export start` 和 `export done` 两行日志记下来给我，需要改 `VideoExporter.prepare()`。
- **贴纸横着或倒了**（校准 A 的假设不成立：效果链里的帧没有转正）：改 `VideoExporter.readUprightSize()`——不要再交换宽高，并在画位图时加旋转补偿。
- 提示「不支持导出」：看日志 `export failed, code=…`。`ERROR_CODE_DECODING_FORMAT_UNSUPPORTED` 之类多半是机型不支持这种编码，或者 HDR 视频在 Android 10 以下。

### 4.3 相机 — 先后置

| 步骤 | 预期 | 不对时改哪里、看哪条日志 |
| --- | --- | --- |
| 首页点「相机录制」，同意权限 | 出现预览，画面是竖的，没有拉伸；logcat 有 `bound: front=false, liveEffect=true, fallback=false` | 没画面：`bind camera failed`；`fallback=true` 说明这台机器带不了实时效果，会自动走录后补画 |
| 加贴纸，拖到脸上 | 贴纸跟手 | 手感问题同阶段 1 |
| 点「开始录制」，说几句话，点「停止录制」 | 提示「已保存到 Movies/blockFace/…」，成片里有声音，贴纸位置和预览一致 | 见下面 |
| 连续录三段 | 不崩，三段文件都在相册里 | 崩溃看 logcat |
| 录制中切到后台再回来 | 预期录制会中断并提示失败（按 CameraX 绑定生命周期的机制推断，没有验证；v1 没有前台服务）；回来后预览恢复，能重新录 | 回来没画面：看有没有新的 `bound:` 日志；后台时录制还在继续，或者没有按预期收尾：把日志告诉我 |

不对时：

- **成片里贴纸横着或倒了，画面却是正的**：`FrameTransform.ROTATION_SIGN` 改成 `1`（`app/src/main/kotlin/com/blockface/app/geometry/FrameTransform.kt`）。同时看日志 `first frame: cropRect=…, rotationDegrees=…, size=…, isMirroring=…`，把这一行记下来。
- **贴纸位置有偏移**：看 `first frame` 里的 `cropRect` 是不是整帧（校准 D）。映射已经按 `cropRect` 做基准；如果 cropRect 是整帧但仍然偏，把 `first frame`、`preview:`、`recorded:` 三行日志记下来给我。
- 录制失败：日志 `record failed: <错误码>`。

### 4.4 相机 — 再前置

| 步骤 | 预期 | 不对时改哪里、看哪条日志 |
| --- | --- | --- |
| 点「切换摄像头」 | 换成前置；logcat 有新的 `bound: front=true, …` 和 `mirrorX=… (api=…, front=true)` | — |
| Android 13 及以上 | `mirrorX=false`。预览不镜像（和照镜子左右相反），贴纸不镜像，点到哪张就是哪张 | 预览仍然是镜像的而日志是 `mirrorX=false`：这台机器的 `setMirrorMode` 没生效，把 `CameraViewModel.updateMirrorX()` 里的版本判断去掉（一律按镜像处理） |
| Android 12L 及以下 | `mirrorX=true`。预览是镜像的，贴纸层跟着左右翻转（贴纸上的字是反的），点到哪张就是哪张 | 点不中贴纸或位置左右反：`updateMirrorX()` 的条件，或 `geometry/LayerMapping.kt` |
| 前置录一段 | **成片不镜像**（和预览左右相反），贴纸盖住的是同一张脸 | 成片里的贴纸盖错位置：把 `mirrorX` 那行日志和成片截图给我 |

### 4.5 回退路径

| 步骤 | 预期 | 不对时改哪里、看哪条日志 |
| --- | --- | --- |
| 把 `CameraViewModel.DEBUG_FORCE_FALLBACK` 改成 `true`，重新安装，进相机页 | logcat：`bound: front=false, liveEffect=false, fallback=true` | — |
| 录一段 | 点停止后出现「正在处理录制的视频…」覆盖层，有进度；完成后提示已保存，成片里有贴纸 | 看 `export start` 和 `export done` |
| 处理中途点「取消」 | 覆盖层消失，没有成品；`cacheDir/record` 和 `cacheDir/export` 下都没有残留文件 | `CameraViewModel.postProcess()` 的 `finally` |
| 改回 `false` | 又回到实时效果 | — |

真实的回退（效果绑定失败或报错）很难人为触发，日志分别是 `bind with effect failed, fall back to post-processing` 和 `overlay effect failed, fall back to post-processing`。真机上如果自然出现了，说明这台机器需要回退，请把机型和日志告诉我。

### 4.6 拒绝权限

| 步骤 | 预期 | 不对时改哪里 |
| --- | --- | --- |
| 拒绝相机权限 | 画面区显示「需要相机权限才能录制…」和「去设置」按钮；「开始录制」是灰的 | `CameraFragment.updatePermissionViews()` |
| 点「去设置」，开启相机后回到应用 | 回到页面就有预览 | 回来没画面：看有没有 `bound:` 日志；没有就是权限回调没触发重新绑定 |
| 允许相机、拒绝麦克风 | 画面下方提示「没有麦克风权限，录出来的视频没有声音」；能录；成片没有声音；成片有贴纸 | 崩溃或没提示：`CameraViewModel.startRecording()` 里的权限判断 |
| 两项都永久拒绝后重新进入页面 | 引导还在，不会反复弹系统的权限框 | — |

## 5. 已知风险和没把握的地方

1. **所有运行时行为都没有在设备上验证过。** 上面每一项都可能第一次跑就暴露问题，尤其是相机页。
2. **`FrameTransform.ROTATION_SIGN` 的方向是推导出来的**，没有真机验证。
3. **校准 B（整帧位图 1:1）没有在真机上验证**。另外有一种可能：解码器输出的帧高是编码尺寸（比如 1088）而不是显示尺寸（1080），那样效果链里的帧会比位图高 8 个像素，贴纸会有不到 1% 的偏移。`export start` 和 `export done` 的日志能看出来。
4. **Android 8–9 上有很多没有验证的分支**：旋转角靠解一帧来量（`getFrameAtTime` 在个别机型上可能返回 null，那样竖拍视频的位图尺寸会是横的）；HDR 视频导出不了；CameraX 的实时效果在这么低的系统上能不能用不清楚，不行的话会自动回退到录后补画。
5. **CameraX 的实时效果走流共享**，个别机型有录制流拿不到帧的报告（issuetracker 532577546）。回退路径是为这种情况准备的，但它本身也没在真机上跑过。
6. **叠加层每帧清空是我的判断**：源码显示 CameraX 只在输入尺寸变化时清一次。如果实际上系统每帧会自动清，我多做的这一步只是多一点点开销，没有坏处。
7. **性能**：实时效果每帧在软件画布上画最多 20 张位图，贴纸很多、很大时在中低端机器上可能掉帧或发热。
8. **录制中切到后台的行为没有验证**。预期是中断并提示「录制失败，请重试」，半截文件会被删掉（没有前台服务）。
9. **`setMirrorMode` 在 Android 13 及以上是否被 `PreviewView` 采纳**依赖 CameraX 的实现，没验证。
10. **相机页每次回到前台都会重新绑定相机**，预览会黑一下。
11. **没有任何容错的边界**：导入超过上限的贴纸位图内存占用（20 张 1024 的位图约 80 MB）在低内存机器上可能 OOM。
12. 留给以后的：授权从不释放；贴纸放大到超过画面宽时略糊（位图上限 1024）。

## 6. 复查后的修改（2026-12-22）

协调者复查了阶段 2 的代码，提出两处修改。都已改完并重新出包。

1. **导出缩放后的帧尺寸取偶数**（`ui/export/VideoExporter.kt` 的 `prepare()`）。长边超过 1920 时，缩放后的宽、高各自向下取到偶数（除以 2 再乘以 2），位图按同样的尺寸建；不缩放时保持输入尺寸不变。例：竖拍 1080×2376 得到 872×1920（原来 873×1920），1440×3040 得到 908×1920（原来 909×1920）。原因：奇数尺寸可能让部分机型的硬件编码器初始化失败，而 Media3 自己不做这个对齐（这一点没有在真机上验证，取偶数没有副作用）。`Presentation.createForWidthAndHeight` 两边都给定后输出就是给定的宽高，所以位图和输出帧仍然完全相等。
2. **离开相机页时把方向恢复成未指定**（`ui/camera/CameraFragment.kt`）。删掉了 `previousOrientation`，`onDetach` 里直接设成 `SCREEN_ORIENTATION_UNSPECIFIED`，也就是应用的默认状态（全应用只有相机页设置方向）。原因：锁定竖屏本身就可能引起 Activity 重建，重建出来的 Fragment 在 `onAttach` 里记下的很可能已经是竖屏，按原样恢复会把首页和编辑页也锁在竖屏（协调者的推断，没有验证）。

**验证**（逐条执行，都 exit 0）

| 命令（Git Bash，带 `JAVA_HOME=D:/android_install/jdk-21.0.2`） | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过，Kotlin 0 错误 0 警告 |
| `./gradlew :app:testDebugUnitTest` | 通过，36 个测试全过 |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:lintDebug` | 通过，0 错误 30 警告（和修改前相同） |

- 最终包用干净构建：`./gradlew :app:clean :app:assembleDebug` → `D:\myApps\blockFace\app\build\outputs\apk\debug\app-debug.apk`，**13,500,494 字节（约 12.9 MB）**，和上一版字节数相同（改动很小）。
- 另外核对了编译产物：`CameraFragment` 里已经没有 `previousOrientation`，`onDetach` 调用的是 `setRequestedOrientation(-1)`（`SCREEN_ORIENTATION_UNSPECIFIED`）；`VideoExporter.prepare` 里有取偶数用的整除和乘法。

**真机清单里和这两处相关的检查**

- 用一段竖拍的长视频（长边超过 1920）导出，logcat 的 `export start` 那行里 `frame` 和 `bitmap` 应该相同，并且两个数都是偶数。
- 横着拿手机进相机页，再按返回回到首页，然后转动手机：首页应该跟着转，不会锁在竖屏。
