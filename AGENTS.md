# AGENTS.md

blockFace — Android 视频「打贴纸」工具。单模块 Gradle 项目，Kotlin + 传统 View 体系（Activity + Fragment + XML），Media3 播放和导出，CameraX 录制。git 仓库（远程 `https://github.com/DaiHanlong/BlockFace_Android`，主分支 `main`）；直接在现有工作区里改，不开 worktree；未经明确要求不 commit / push，要求了才提交并推送。

## 构建命令

```bash
./gradlew :app:compileDebugKotlin   # 最小验证
./gradlew :app:testDebugUnitTest    # 单测：几何、帧坐标换算、镜像映射、布局编解码、裁剪区间、归轨迹、轨迹后处理、跟随换算和手势、一键遮挡配贴纸、导出时间换算、多角度重试顺序、脸部轮廓的插值/翻转/过渡/命中和 JSON 兼容
./gradlew :app:assembleDebug        # 构建 APK
./gradlew :app:lintDebug            # lint，error 级必须清零
```

- Gradle 用 JDK 21 跑，编译用 Java 17 toolchain：`JAVA_HOME=D:/android_install/jdk-21.0.2 ./gradlew <任务>`。Windows 下也可用 `gradlew.bat`；本环境是 Git Bash，`./gradlew` 可用。
- 交付的 APK 用干净构建：`./gradlew :app:clean :app:assembleDebug`。增量打包出来的 APK 会偏大（见过 12 MB，干净构建是 10 MB）。
- **干净构建是可重复的**（2026-12-24 验证过）：源码不变时两次干净构建的 APK 逐字节相同；只改注释、行数不变，APK 也不变。Kotlin 的源码映射会记文件的行数，哪怕只在文件里多出一行注释，那个类的调试行号就会变、APK 的哈希也就不同（指令没变）。改完东西想证明「和真机上验过的是同一个包」，比 SHA-256 就行；`./gradlew :app:testDebugUnitTest --rerun` 可以绕开 build cache 把单测真跑一遍。
- 工程开着 Gradle 的 build cache（`gradle.properties` 里 `org.gradle.caching=true`），`clean` 之后不少任务会显示 `FROM-CACHE`。这是正常的：缓存里只存成功执行的结果，输入没变才会命中。要确认一段新代码真的被编译过，加 `--no-build-cache`；要全量重跑，用 `--no-configuration-cache --no-build-cache <任务> --rerun-tasks`。
- debug 包只带 `arm64-v8a` 的原生库（`defaultConfig.ndk.abiFilters`）：x86_64 的模拟器装不上，真机测试要用 arm64 的手机。
- `gradle.properties` 开启了 configuration-cache，并把 tmpdir 指到 `D:/android_install/tmp`。`local.properties` 已 gitignore。
- **`D:\android_install\` 下的同门项目（MyTodoList、LongGeMusic、MyBigAndroid）只读。** 要对比版本或写法，直接读它们的文件（比如 `gradle/libs.versions.toml`），不要在那里跑 `gradlew`，查询类命令也不行。
- **真机调试**：adb 在 `E:\androidsdk\platform-tools\adb.exe`。在 Git Bash 里给 adb 传手机上的路径（`/sdcard/...`）必须加 `MSYS_NO_PATHCONV=1`，否则路径会被转换到本机的 Git 安装目录下；加了之后本机路径要写成 `C:/...`。给没连手机的 adb 发其它命令会一直等，先确认 `adb devices` 里有设备。
- **这台电脑上 adb 偶尔会在批量传输（截图、拉文件、安装）途中丢掉设备**：线其实没掉，只是电脑上的 adb 服务没重新识别。`adb kill-server` 再 `adb start-server` 就回来，不用重新插线，授权也还在。十几 MB 的文件一次拉容易断，分块拉（每次 4MB）更稳。连 `adb devices` 都卡住不返回时，是电脑上的 adb 服务没响应：结束全部 `adb.exe`（`Stop-Process -Name adb -Force`）再 `adb start-server`。
- adb 的输出带 `\r`，脚本里匹配行尾要先 `tr -d '\r'`。
- 这台 vivo 上 `uiautomator dump /dev/tty` 不输出 XML：用默认路径，再 `adb shell cat /sdcard/window_dump.xml`。相机页录制中红点一直在闪，`uiautomator dump` 会报 `could not get idle state`，这时按固定坐标点。
- vivo 上 `adb install -r` 会弹安装确认框：`uiautomator dump` 里找「继续安装」（`android:id/button1`），`input tap` 它的中心。安装命令会一直等到有人点，放后台跑。**装包之前先按返回退出相机页**，原因见下面「校准开关」里的 `live_effect_running`（1.2.2 起停在相机页 5 秒后标记会自动清掉；但手机上可能是旧包，这条提醒照样要遵守）。
- 要量动画的节奏（闪烁、走秒），用 `screenrecord` 录屏，再在电脑上逐帧分析。录屏是可变帧率，ffmpeg 要加 `-fps_mode passthrough`，不然多出来的帧被丢掉，帧号和时间戳对不上。点按和录屏用 `adb shell "nohup sh -c '…' >/dev/null 2>&1 &"` 放到手机侧执行，adb 中途掉了也会照常做完。
- 用 `uiautomator dump` 找控件时要注意：它要等界面空闲。视频正在播放（编辑页用的是 `TextureView`）、导出或处理的进度条在动的时候都导不出来，要先暂停或等它结束；等不到就改用固定坐标点。
- 真机测试的完整记录和逐项结论在 `docs/device-test-report.md`；遮挡人脸漏帧修复和相机三路流探针在 `docs/phase-face-follow-fix.md`。
- **相机三路流探针**（只在 debug 包里有：`app/src/debug/kotlin/com/blockface/app/ProbeActivity.kt` 和 `app/src/debug/AndroidManifest.xml`，release 包不带）：`adb shell am start -n com.blockface.app/.ProbeActivity`，看 tag 为 `BLOCK_FACE_PROBE` 的日志，约 10 秒后自己结束。先绑「预览 + 录制 + 640×480 人脸分析」并空闲数 3 秒分析帧率，再加只作用于录制流的 `OverlayEffect` 重新绑定、录 3 秒看能否正常收尾；哪步失败就停在哪步，记异常类型和消息。换一台手机要定相机页能不能实时跟脸时先跑它。2026-12-23 在 V2232A 上三步全过（结果和原始日志见 `docs/phase-face-follow-fix.md` 第 4 节）。

## 技术栈与版本

- 版本统一在 `gradle/libs.versions.toml`（version catalog），依赖一律用 `libs.*` 别名。
- Kotlin 2.2.21 / AGP 8.13.2 / Gradle 9.1.0 / Java 17 toolchain；minSdk 26，target/compileSdk 36。
- Media3 1.11.1（exoplayer、ui、transformer、effect）；CameraX 1.7.0（core、camera2、lifecycle、video、view、effects）；ML Kit 人脸检测 16.1.7（`com.google.mlkit:face-detection`，bundled 版，模型在包里）；kotlinx-serialization 1.9.0；appcompat 1.8.0、material 1.14.0、fragment 1.9.1。
- lifecycle 在 catalog 里写的是 2.9.4，实际解析到 2.10.0（`fragment-ktx` 带的依赖组约束），和 LongGeMusic 一致，不用处理。
- 版本是锁定的，升级前先在同门项目里验证。
- 无 DI 框架：共享对象在 `BlockFaceApp`（Application）手动创建，页面用 `(application as BlockFaceApp)` 取。ViewModel 都是 `AndroidViewModel` + `by viewModels()`，用默认工厂构造。

## 架构与分层

包根 `com.blockface.app`，源码在 `app/src/main/kotlin/`：

- `model/` — `Sticker`、`StickerLayout`：贴纸的位置和大小全是归一化坐标，和分辨率、屏幕大小无关；布局带 JSON 编解码，损坏时回到空布局。`Sticker` 的 `heightFraction` 可选（1.4.2 起）：有值时高按占画面高的比例画（跟随贴纸按脸框分别拉宽拉高），为 null 时按位图宽高比由宽推出（固定贴纸、旧文件）。`faceShaped`（1.4.5 起，默认 false）为 true 的贴纸只露出贴脸的圆角矩形并跟着脸的倾角转：跟随贴纸由 `FollowResolver` 解析时置上，固定贴纸不置。`TrimRange`：裁剪区间（保留原视频的哪一段），夹紧规则（最少 1 秒、不超出原视频）都在它里面，有单测。`FaceTrack.kt`：`FaceSample`（一张脸某一刻的位置）、`FaceTrack`（一条人脸轨迹，每秒 10 个点，`sampleAt()` 按时间插值）、`Follow`（贴纸跟哪条轨迹、偏移、缩放）。`FaceOutline.kt`（1.4.6 起）：`FaceOutline`（遮挡贴纸的可见形状——ML Kit 轮廓点连成的多边形；逐点插值、倾角翻转、向「不确定」形状过渡、点在不在轮廓里，纯 Kotlin，有单测）。`StickerLayout.withFollowingStickers()`：一键遮挡时怎么给轨迹配贴纸（旧的跟随贴纸丢掉、固定贴纸保留、受 `MAX_COUNT` 限制）。
- `geometry/` — 纯 Kotlin，无 Android 依赖，都有单测：`StickerGeometry`（外接矩形：有 `heightFraction` 用 `heightFraction × 画面高`，否则按图片宽高比；旋转命中、固定贴纸和跟随贴纸的手势；1.4.6 起还有遮挡贴纸可见形状的顶点 `facePoints`（按贴纸的框摆放，**不转倾角**）、位图绘制范围 `FACE_BITMAP_SCALE`、余量对应多少「不确定」成分 `uncertainShare`）、`FrameTransform`（相机帧的 cropRect 和竖直画面坐标互转）、`LayerMapping`（贴纸层的镜像映射）、`FollowResolver`（跟随贴纸按脸框宽高分别算宽高和中心、偏移/缩放的正反换算、手势之后换回 `Follow`、播放器位置和导出时间到原视频时间的换算）。
- `render/` — `StickerRenderer.draw()` 是唯一的绘制器，三个宿主共用（遮挡贴纸用 `facePath()` 裁出可见形状，贴纸层的选中框也用它）；`StickerBitmaps` 位图缓存，IO 线程解码。
- `data/` — `LayoutStore`（AtomicFile + JSON）、`StickerImporter`（相册图片 → 私有目录里的 PNG）、`ThumbnailLoader`（按时间均分取视频缩略图，IO 线程，用 Flow 逐张吐）、`FrameSource` + `RetrieverFrameSource`（给扫描人脸用的取帧：先按帧序号取，不行退到按时间点取）、`LogTag.kt`（包内共用的日志 tag）。
- `vision/` — 人脸跟随的核心逻辑，除了 `MlKitFaceDetector` 和 `VideoScanner` 都是纯 Kotlin，有单测：`FaceDetector`（接口）、`MlKitFaceDetector`（ML Kit 实现）、`RollSearch`（正面检不到时依次转哪些角度再检，1.4.5 起）、`FaceTracker`（逐帧归轨迹）、`TrackPolisher`（离线后处理：断开、接回、缺口放大、重取样、真实检测点平滑、缺口后大小衰减、去短）、`VideoScanner`（取帧 → 检测 → 归轨迹 → 后处理，报进度，可取消）。
- `ui/common/` — `StickerEditor`（贴纸布局的状态和操作，编辑页和相机页共用；`followTracks()` 给轨迹配跟随贴纸，`transform()` 带上「贴纸层显示的是哪一刻」才能改跟随贴纸）、`ProcessingOverlay`（处理中覆盖层，编辑页的导出和检测人脸共用）。
- `ui/export/` — `VideoExporter`（Transformer 烧录贴纸，挂起函数，可以带裁剪区间；有跟随贴纸时用内部的 `AnimatedOverlay` 逐帧重画）、`MediaSaver`（发布到相册或应用专属目录、用系统播放器打开）。
- `ui/editor/` — `EditorFragment` + `EditorViewModel`（含一键遮挡人脸 `coverFaces()`；每帧按播放位置解析跟随贴纸再交给贴纸层）、`FrameBox`（按宽高比约束尺寸）、`StickerLayerView`（自定义 View，画贴纸和处理手势）、`StickerPicker`、`TrimRangeView`（裁剪时间轴，自定义 View：缩略图带、两端的把手、播放头）。
- `ui/camera/` — `CameraFragment` + `CameraViewModel`：预览、录制、实时效果、录后补画、回退。底部一栏是「添加贴纸（图标）/ 录制 / 切换摄像头（图标）」，录制时画面上方有红点加已录时长的提示（`recordedSeconds`）。
- 根目录 — `MainActivity`（单 Activity，一个 Fragment 容器，靠 Fragment 返回栈切换）、`BlockFaceApp`。

核心设计是「一份数据、一套几何、一个绘制器、三个宿主」：编辑页的贴纸层、相机的录制流、导出的整帧位图都调 `StickerRenderer.draw()`，所见即所得靠同一段代码保证。`StickerRenderer` 只依赖 `android.graphics.Canvas`，不依赖任何 UI 框架。

贴纸和人脸轨迹用同一个坐标系：转正后的画面，左上角是 (0, 0)，宽高各为 1；x 和宽以画面宽为单位，y 和高以画面高为单位。轨迹的时间是原视频的时间。

## 约定

- 代码注释与 `strings.xml` 全部使用中文；KDoc 解释「为什么」；2 空格缩进。
- 日志统一 `android.util.Log`，tag 为 `BLOCK_FACE`。
- UI 是传统 View：`findViewById`（不开 ViewBinding），不用 Compose，不用导航库。
- 页面状态用 `StateFlow`，在 `viewLifecycleOwner.lifecycleScope` 的 `repeatOnLifecycle(STARTED)` 里收集。
- Media3 的 `@UnstableApi` 用的是 androidx 版的 `@RequiresOptIn`，要写 `@androidx.annotation.OptIn(UnstableApi::class)`；Kotlin 的 `@OptIn` 对它无效（只会有警告）。
- 构建配置照 MyTodoList，UI 写法照 LongGeMusic。
- lint 的调用点判断是方法内的：用了新 API 的地方，系统版本判断要写在同一个方法的分支条件上，lint 才认。
- 同一个包里，不同文件的顶层声明不能同名，哪怕一个是 `private`、另一个是包内可见的：编译报 `Redeclaration` 或 `Overload resolution ambiguity`（它们在 JVM 上是同名的包级类）。只给自己用的枚举起带前缀的名字，或者嵌在类里。日志 tag 就是因为这个才每个包只留一处：`data` 包在 `data/LogTag.kt`，`vision` 包在 `vision/FaceDetector.kt`，都是包内可见的 `TAG`，同包的文件直接用，不要再声明。

## 已知坑

**已核实的事实（2026-12-22）**

- CameraX 1.7.0 的效果可以只作用于 `VIDEO_CAPTURE`。
- `Preview.Builder.setMirrorMode` 默认 `MIRROR_MODE_ON_FRONT_ONLY`，Android 13 及以上才生效，Android 12L 及以下是空操作（前置预览只能是镜像的）；`VideoCapture` 默认不镜像。
- 相机 `Frame`：`cropRect` 之外画的看不见；处理顺序是裁切、旋转、镜像；`overlayCanvas` 是软件画布，位图不能是 `Config.HARDWARE`。
- Media3 1.11.1：效果链里的帧是已转正的竖直帧，整帧位图按竖直尺寸建；`OverlayEffect` 把 overlay 拉伸到整帧，同尺寸位图就是 1:1；竖屏输出是横向编码加旋转元数据，播放器显示正常。
- Media3 1.11.1 的 `VideoSize.unappliedRotationDegrees` 已废弃、恒为 0，`videoSize` 就是竖直尺寸，画面宽高比直接用。
- Media3 1.11.1 的 `Presentation` 没有 `createForWidth`，只有 `createForHeight`、`createForWidthAndHeight` 等；`Composition.Builder` 不接受单个 `EditedMediaItem`，要用 `EditedMediaItemSequence.withAudioAndVideoFrom(...)`；`Effects` 的参数顺序是（音频, 视频）。
- `Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL`：SDR 输入不受影响；HDR 输入在 Android 10 以下导出失败。
- CameraX 1.7.0 的 `ViewPort(Rational, int)` 构造函数是包内私有的，要用 `ViewPort.Builder`；`Preview.getResolutionInfo()` 同步返回可空值；`Recorder.prepareRecording` 只接受具体的输出类型，没有接受基类 `OutputOptions` 的重载。
- **CameraX 1.7.0 的 `camera-effects` 源码里没有任何 try/catch。** GL 初始化（失败会重新抛出异常）、每帧的绘制回调、GL 渲染都跑在传给 `OverlayEffect` 的那条线程上，任何异常都是未捕获异常，会让进程退出。CameraX core 对外部效果的包装层（`SurfaceProcessorWithExecutor`）只接 `ProcessingException`，所以传给 `OverlayEffect` 的 `errorListener` 对其余异常无效。`CameraViewModel` 因此自己给那条线程装了未捕获异常处理器。
- CameraX 的 `HandlerScheduledExecutorService` 在线程退出后投递任务只是返回失败的 future，不抛 `RejectedExecutionException`。
- 效果被 `close()` 之后，CameraX 还可能在它上面触发回调，源码里都有 `mIsReleased` 或空值保护，不会碰已释放的 GL 资源；所以多条效果可以先后共用一条 GL 线程。
- Fragment 的 `onDetach()` 里已经取不到 Activity，要动 Activity 得在 `onAttach` 时记下引用。
- 相机页离开时把方向恢复成「未指定」，而不是进来时记下的值：锁定竖屏本身就可能引起 Activity 重建，重建后的 Fragment 记下的很可能已经是竖屏了。
- 导出缩放后的帧尺寸要取偶数：Media3 自己不做这个对齐，奇数尺寸可能让部分机型的硬件编码器初始化失败（没在真机上验证，取偶数没有副作用）。
- **`android.util.AtomicFile.readFully()` 对不存在的文件会抛 `FileNotFoundException`**（Android 14 真机实测），并不是返回空内容。第一次进相机页时 `camera_layout.json` 一定不存在。这就是「点相机录制应用直接退出」的真正原因：阶段 2 里我凭印象以为它返回空内容，还写成了「已核实」，结果把这条崩溃放进了正式包。`LayoutStore.load()` 现在接住 `IOException` 回到空布局。
- **ViewPort 的宽高比是「屏幕上看到的」宽比高，旋转量取屏幕的旋转量**，这是 CameraX 自己的 `PreviewView.getViewPort()` 的构造方式。竖屏手机上是 9:16 加 `ROTATION_0`。写成 16:9 加 `ROTATION_0` 会把画面裁成竖向画面中间的一条横向宽带，预览变成一条横带，录出来也是横的 1080x608（Android 14 真机实测）。`CameraViewModel` 现在直接用 `previewView.viewPort`，没布局好时按 9:16 占位。
- 相机成片的方向：带实时效果时，编码器拿到的已经是转正的帧，成片是 1080x1920、没有旋转元数据；不带效果（录后补画）时，中间文件和补画后的成片都是横向编码 1920x1080 加旋转元数据。两种播放时都是竖的。
- `androidx.camera.media3:media3-effect`（`Media3Effect`）还是 alpha，不用。

**裁剪（2026-12-23，查的是 Media3 1.11.1 的源码，都还没在真机上跑过；清单见 `docs/phase-trim-report.md`）**

- 裁剪只有一个入口：`MediaItem.Builder.setClippingConfiguration(MediaItem.ClippingConfiguration)`。1.11.1 的 `EditedMediaItem.Builder` 没有裁剪的 setter。预览的播放器和 Transformer 用的是同一个配置（`ui/export/VideoExporter.kt` 里的 `TrimRange.toClippingConfiguration()`），所以预览里的保留区间就是成片的那一段。裁剪写在 `MediaItem` 上，和贴纸叠加、HDR 转 SDR、输出方向互不相干。
- 区间是整段时不设裁剪配置：`DefaultMediaSourceFactory` 只在起点不为 0 或终点不是「到结尾」时才包 `ClippingMediaSource`。不设的话播放和导出都和没有这个功能时一模一样。
- **不要用 `Player.replaceMediaItem` 给正在播的视频加裁剪。** 新旧 `MediaItem` 的地址相同时，1.11.1 会就地改写素材：`ProgressiveMediaSource.canUpdateMediaItem` 只比较地址、图片时长和缓存键，不看裁剪配置，所以不会给素材套上 `ClippingMediaSource`，播放器其实还在播整段。`EditorViewModel.applyTrim()` 用的是 `setMediaItem(mediaItem, 起始位置)`，每次都重新建素材。
- 带上裁剪配置之后，播放器的 `duration` 和 `currentPosition` 都是保留区间内的时间，不是原视频的时间，两者用 `TrimRange.toSourceTime()` / `toPosition()` 互转。`TrimRangeView` 只认原视频时间，换算都在 `EditorViewModel` 里做。
- 拖把手的过程中只改 `EditorViewModel` 里的区间，播放器照旧按旧区间播；松手才 `setMediaItem`，位置停在原来那一帧上（不在新区间里就停在离它最近的边上）。拖播放头是「先暂停、定位、松手恢复」。
- 按源码，Transformer 的裁剪两端都是帧精确的：起点之前的帧只解码不输出（`ExoAssetLoaderVideoRenderer`），到终点的数据在读的时候就被换成流结束（`ClippingMediaPeriod`）。音频按压缩块裁（AAC 一块约 21 毫秒），起点可能晚一块。端点的实际表现要在真机上验证。
- `Player.REPEAT_MODE_ONE` 用来循环播放保留区间。

**人脸跟随（2026-12-23，查的是源码和 javap；导入视频的遮挡人脸/导出已在 V2232A 上真机验证，见 `docs/phase-face-follow-fix.md`；相机页实时跟脸/录后补画退路见 `docs/phase-camera-face-follow.md`。核心逻辑在 `docs/phase-face-follow-core.md`，界面和导出在 `docs/phase-face-follow-ui.md`）**

- **ML Kit 只认倾角大约 ±45° 以内的脸（2026-12-24 在 V2232A 上用探针量的，1.4.5）**：把合成画面转到各个角度、各正面检一次，0–45° 的 24 个样本检出 23 个，60° 以上的 48 个只检出 4 个。相机页锁竖屏，手机横着、倒着拿的时候脸在画面里就是侧的、倒的。所以 `MlKitFaceDetector` 正面检不到时会把画面转 45° 的整数倍再检（顺序在 `vision/RollSearch.kt`），结果换回原来的画面，并记下脸的倾角：`DetectedFace.roll` → `FaceSample.roll`（顺时针度数，(-180, 180]，0 是头朝上）。倾角由 36 个轮廓点的固定顺序定出来（第 0 个在头顶正中、第 18 个在下巴正中）。贴纸跟着脸转（`FollowResolver` 给跟随贴纸 `rotation = face.roll`），跟随贴纸仍然不跟手势旋转。
- **倒着的脸会被 ML Kit 按「脸朝上」标出来**（V2232A 实测）：小一点、运动模糊的倒脸偶尔直接检得到，但轮廓点、眼睛、嘴是按脸朝上标的，算出来的倾角差 180°，只看这一帧分不出来。脸不会在两帧之间转 180°，所以 `LiveFaceSession.onDetected`（和上一次检测隔不超过 `ROLL_CONTINUITY_MS = 1000`）和 `TrackPolisher.alignRolls`（和上一个点隔不超过 `MAX_GAP_MS`）拿上一回的倾角对照，差 90° 以上就翻回来（`model/FaceTrack.kt` 的 `Float.rollAfter`）。框的位置、大小不受影响。一条轨迹一开始就是倒着的（比如手机倒着拿时脸才进画面），贴纸图案的上下会一直反着，盖住的范围不变；遮挡贴纸的圆角矩形四角相同、上下对称，就是为了倾角标颠倒时盖住的范围一模一样。
- **ML Kit 的 `InputImage.fromBitmap` 不拷贝像素**（vision-common 17.2.0 的字节码看过：只存 Bitmap 的引用，检测时才读）。位图在 `detector.process()` 的 Task 完成之前不能回收。`MlKitFaceDetector.detectTurned` 转过角度的临时位图在 `finally` 里回收，`await` 被取消时（扫描中途离开页面）ML Kit 可能还在读；`RetrieverFrameSource` 在 `onFrame` 返回或抛出之后回收帧位图也是同一个情况（1.4.3 起就有）。没有复现过，没改。
- **多角度重试的耗时**：画面里有脸、而且上一帧也检到时，第一个角度就命中，和 1.4.4 的单次检测一样（a.mp4 上每个采样点中位 59ms）。画面里没有脸时要把多个角度都查一遍：实时 `detectAvgMs` 后置 106、前置 123（1.4.4 是 21–23），脸重新入画最多晚一两帧找到；离线扫描里没有脸的段落也变慢（a.mp4 扫描 18.5 秒，1.4.4 的记录是 13.8 秒）。
- **遮挡贴纸的可见形状 = ML Kit `FaceContour.FACE` 轮廓点连成的多边形本身（1.4.6 起，龙哥拍板「直接按描点范围遮挡，多的裁掉」）**：不往外扩、不留余量。1.4.3/1.4.4 是比脸框大到 1.22–1.27 倍的椭圆，1.4.5 是脸框 × 1.14 的圆角矩形，龙哥一直觉得遮得太多。描点偏在皮肤里面的地方（下颌两侧 0.05–0.15 个脸高、额头两角 0.03–0.05）会露出一条皮肤，**是 1.4.6 有意接受的，不要当成缺陷去「修」**；要改回去先问龙哥。
- **轮廓的数据格式（`DetectedFace.outline` → `FaceSample.outline` → `Sticker.outline`）**：`List<Float>`，u0,v0,u1,v1…，点是 ML Kit 的轮廓点换到脸框坐标里的位置（原点是脸框中心，u 以脸框半宽为单位、v 以半高为单位，四条边在 ±0.5），顺序照 ML Kit 给的（第 0 个头顶正中、第 18 个下巴正中，从头顶起顺时针）。记在脸的坐标里，脸挪动、变大、转个角度，轮廓跟着脸框走。`Sticker.outline` 是 `@Transient`（解析出来才有，不存盘）；`FaceSample.outline` 会跟着布局 JSON 存（默认值空）。
- **轮廓的三种运算（都在 `model/FaceOutline.kt`）**：相邻采样点之间**逐点**线性插值（点的顺序固定，才是同一处皮肤对同一处皮肤；点数不一样结果为空）；倾角被翻回来（`rollAfter`，ML Kit 把倒脸当成正脸标）时轮廓转 180° **并且序号挪半圈**（`flipped`：ML Kit 的「第 k 个点」物理上是第 k + 半圈个点，只取反不挪序号的话额头会和下巴错配）；余量越大越靠近「不确定」的形状（`towardUncertain`：每个点沿「中心到它自己」的方向往圆角矩形的边上走）。
- **「不确定」的形状 = 脸框 × 1.14 的圆角矩形（就是 1.4.5 的贴纸，`FaceOutline.uncertain`）**。没有描点（ML Kit 没给轮廓点）时按它画；余量（`FaceSample.slack`）到 `StickerGeometry.UNCERTAIN_SLACK = 0.15` 就完全是它，再小按比例靠近（`uncertainShare`）。所以**漏检缺口里、检测卡住时仍是 1.4.5 那个已经验证过的大小**，余量回落后大约一秒内逐点过渡回描点（协调者和龙哥都同意这样做）。
- **`StickerGeometry.facePoints()` 返回的顶点不转倾角**：是贴纸正着时的位置。`StickerRenderer` 先 `canvas.rotate(贴纸倾角)` 再 `clipPath(facePath)`，位图和形状一起转。这里要是把顶点也按倾角转一遍就转了两次——脸正着（倾角 ≤ 20°）时肉眼几乎看不出来，手机横过来（90°）时形状会翻个个。1.4.6 开发中真出过这个错，是靠侧转 90° 的测试视频和实时合成脸（转 25°）查出来的。
- `FaceOutline.contains()` 是点在不在轮廓里（射线法），编辑页跟随贴纸的命中用它：框里、轮廓外面的地方点不中。
- 人脸检测用 ML Kit 的 bundled 版 `com.google.mlkit:face-detection:16.1.7`，模型在包里（原生库 arm64 8.52 MB + 模型文件 4.28 MB）。它的依赖会把 `INTERNET` 权限合并进来，应用不需要联网，`AndroidManifest.xml` 里用 `tools:node="remove"` 摘掉了，出包后 `aapt2 dump badging` 里确认过没有。ML Kit 的依赖还带进 `MlKitInitProvider`（应用启动时初始化 ML Kit）等组件，所以加了它以后整个应用的启动路径都经过了 ML Kit。
- 这台 vivo 没有 Google 服务，bundled 版 ML Kit 在 V2232A 上**实测能用**（2026-12-23，1.3.0 扫描出轨迹并导出，见 `docs/phase-face-follow-fix.md`）；别的机型没试过。
- 跟踪 id 只在同一个检测器实例里有意义：一段视频从头到尾用同一个 `MlKitFaceDetector`，扫完 `close()`。
- **ML Kit 的 `enableTracking()` 在 V2232A 上对极暗/无特征的帧会报假脸**（2026-12-23 实测：全黑画面开着 tracking 报 3–4 张大框假脸，同一帧不开是 0 张）。相机页实时跟脸用 `MlKitFaceDetector(enableTracking = false)`，按位置归轨迹交给 `LiveFaceSession`；离线扫描仍用默认的 `enableTracking = true`（1.3.0 的行为没动）。相机实时检测也没有用 `InputImage.fromMediaImage`，统一把分析帧转成转正后的 Bitmap 再走 `detectBlocking(Bitmap)`，和离线扫描的检测路径一致（见 `MlKitFaceDetector.detectBlocking` 的注释）。
- ML Kit 要求画面里的脸至少 100×100 像素。送检测的画面宽度上限是 `FaceDetector.FRAME_WIDTH_PX`（720）：检测器自己会把更宽的帧缩小。
- `FrameSource.forEachFrame` 是挂起回调：`onFrame` 返回之前不取下一帧，返回之后这一帧的位图就被回收。不要把帧上的 bitmap 留到 `onFrame` 外面用。
- `RetrieverFrameSource` 先按帧序号取（`getFramesAtIndex`，API 28 起），一帧都给不出来才整个换成按时间点取（`getScaledFrameAtTime` + `OPTION_CLOSEST`）。已经交出过帧之后按帧序号再失败，是带着已取到的帧提前结束（会打日志），不重头取。两种取法哪个快没有实测；`VideoScanner(context, byIndex = false)` 可以只用按时间点取，给真机探针用。
- 按帧序号取出来的是整帧大图，一批里的帧是一起解出来的，批大小按 `MAX_BATCH_BYTES` 自动算。4K 视频一批放不下一个检测间隔，会走按时间点取。
- 跟随贴纸（`Sticker.follow` 不为 null）身上的 `centerX`、`centerY`、`widthFraction` 是没有意义的旧值，真正的位置要经 `FollowResolver.stickersAt(layout, 原视频时间)` 换算。**编辑页的贴纸层和导出都是解析之后才画**。**相机页**：`camera_layout.json` 里仍只存固定贴纸，没有 `follow`；实时遮挡是另一份 `LiveFaceSession` 检测结果经 `FollowResolver.coverStickers()` 算出绝对贴纸，交给 `StickerLayerView.overlayStickers` 只画不参与点选；录后补画时才在临时布局里用 `StickerLayout.withCoverStickers(tracks, coverTemplate)` 配跟随贴纸交给 `VideoExporter`，不写回 `camera_layout.json`。
- 编辑页不能再把 `stickers.layout` 直接交给 `StickerLayerView`（跟随贴纸会被画在占位位置上）。`EditorFragment` 每帧做这件事：读播放位置 → 换成原视频时间 → `FollowResolver.stickersAt()` → 交给贴纸层；播放位置和布局都没变就不重算。这一刻没有脸的跟随贴纸不在解析结果里，所以不画也点不到；正好选中的是它时会取消选中。
- **工程依赖的 kotlinx-coroutines 1.10.2 里没有 `withFrameNanos`。** 把 `kotlinx-coroutines-core-jvm` 和 `kotlinx-coroutines-android` 两个 jar 解开搜过，都没有这个名字；工程也不依赖 Compose，没有别的逐帧等待可用。所以每帧刷新用 `Choreographer`：`EditorFragment.awaitFrame()` 用 `postFrameCallback` 包了一个挂起函数，跑在 `repeatOnLifecycle(STARTED)` 里。
- `StickerLayerView` 交出来的 `TransformGesture` 是增量（「自上次回调以来」的量）。跟随贴纸每来一个增量：按贴纸层显示的那一刻解析出绝对位置 → `StickerGeometry.applyFollowGesture()`（绕手势中心缩放、跟着平移，不旋转、不钳在画面里）→ `FollowResolver.followFor()` 换回 `Follow`。所以 `stickers.transform()` 要带上贴纸层显示的是原视频的哪一刻；这一刻脸不在就不响应。
- 一键遮挡是 `EditorViewModel.coverFaces()`：布局里已经有轨迹时不重扫，按现有轨迹重新生成贴纸（所有跟随贴纸的位置和缩放会重置，固定贴纸保留）。扫描跑在 `viewModelScope`，离开页面自动取消；扫描期间暂停预览，扫完恢复成点按钮之前的状态。扫的是整段原视频，时长取 `TrimRange.sourceDurationMs`，不是播放器报的 `duration`（裁剪后那只是保留区间的）。
- 播放器带上裁剪配置之后报的是保留区间内的时间，轨迹用的是原视频的时间。预览用 `EditorViewModel.currentSourceTimeMs`（按播放器实际在播的那个区间换算），导出用 `FollowResolver.exportedSourceTimeMs(trim, presentationTimeUs)`。
- 导出带跟随贴纸：`VideoExporter` 里的 `AnimatedOverlay` 是一张和输出帧等大的透明位图，每帧把 `stickersAt` 的结果和上一帧按值比较，变了才清屏重画。没变就不碰位图，`Bitmap.getGenerationId()` 不变，`BitmapOverlay.getTextureId()` 就不会把整帧重新上传（Media3 1.11.1 源码：位图对象换了或者 `generationId` 变了才调 `GlUtil.setTexture`）。它在效果的处理线程上被调用，用到的布局和位图是导出开始那一刻的快照。
- **导出的时间基准「`presentationTimeUs` 从裁剪起点起算」是按 Media3 源码推断的，没有在真机上验证。** 真机上看 `export overlay first frame` 那条日志。推断错了的话只改 `FollowResolver.exportedSourceTimeMs()` 一处。
- `StickerLayout` 写出的 JSON 多了 `"tracks":[]`，贴纸多了 `"follow":null`。旧版本写的文件读得出来，旧版本读新文件会跳过这两个字段。相机页的 `camera_layout.json` 里不会有轨迹和跟随贴纸。1.4.5 起轨迹的点多了 `"roll":0.0,"slack":0.0`，贴纸多了 `"faceShaped":false`，同样有默认值。

**相机页实时遮挡人脸（1.4.0 起，1.4.1 收紧，1.4.2 按脸框宽高分别贴合，1.4.3 检测框改用 ML Kit 脸轮廓并收紧贴合，1.4.4 修实时录制漏帧/片头等待/漏检安全余量，1.4.5 手机旋转不漏遮挡（多角度重试、贴纸跟着脸转）并把遮挡改成贴脸的圆角矩形，1.4.6 遮挡形状改成 ML Kit 脸部轮廓点连成的多边形，报告在 `docs/phase-camera-face-follow.md`）**

- **1.4.5 的改动（2026-12-24，详见 `docs/phase-camera-face-follow.md` 的 1.4.5 一节）**。这一节下面几条里写的「左右各放宽 10%、上 10%、下 5%」「`KEEP_STALE_*`」「`MAX_STALE_GROW`」是 1.4.3/1.4.4 的做法，1.4.5 已经不是了：
  - 检测：正面检不到就把画面转 45° 的整数倍再检，记下脸的倾角，贴纸跟着脸转（根因和探针数据见上面「人脸跟随」开头的几条）。检测框是轮廓点按倾角摆正后的包围盒，不再左右 / 上 / 下放宽。
  - 没脸时省检测：刚丢（查全了也没有，连着不超过 `RollSearch.RECENTLY_LOST_MISSES = 3` 回）隔一帧就查全；之后每查全一次，接着几帧只查一个角度——实时 1 帧，离线 `FaceDetector.LOST_SHALLOW_RUN = 3` 帧。只查一个角度的帧没找到一定回到查全（写错过一次：侧着录的视频后半段 4 秒没有贴纸）。
  - 形状：遮挡贴纸只露出贴脸的圆角矩形（`Sticker.faceShaped`，`FollowResolver.resolve()` 和 `coverStickers()` 解析出来时置上）；位图按 `StickerGeometry.FACE_BITMAP_SCALE = 1.5` 放大画再裁，所以贴纸的眼睛、嘴比 1.4.4 大 1.5 倍，用相册图当遮挡贴纸时看到的是中间约三分之二。`COVER_WIDTH_SCALE` 从 1.08 改成 1.14。**这个形状变化龙哥还没确认过**，回退成圆形的办法写在报告 1.4.5 的 0.6。
  - 余量：有检测的帧不留余量，只在不确定的时候留（`FaceSample.slack`，贴纸按 (1 + slack) 放大）。实时：脸在动就按「等检测结果的这段时间里它能挪多远」留，离最近一次检测超过 `STALE_DELAY_MS = 150ms` 才算卡住；现行常量见下面「校准开关和常量」。
  - 实测（合成脸，1.4.4 对照 → 1.4.5）：可见贴纸面积 ÷ 脸框面积中位 1.23 → 1.20（90 分位 2.07 → 1.81），`missing` 都是 0；代价是快速移动加检测丢失的那几秒，脸露出 2% 以上的帧 9.1% → 10.4%。**最终干净包上只用无脸场景验过链路**（后置、前置开着遮挡录制都能保存），有脸的实时遮挡只在注入调试包上用合成脸验过，真人要龙哥验。

- 底栏上方多一行：`btn_cover_face`（关着是「遮挡人脸」，点一下用默认贴纸 `res:sticker_love` 爱心眼笑脸开；1.4.3 从马赛克换掉，换贴纸面板里仍可选马赛克/其它内置/相册图；开着是「关闭遮挡」）和 `btn_cover_pick`（开着才出现，点开 `StickerPicker` 可换内置或相册图，标题 `cover_pick_sticker`）；录后补画时多一行 `cover_hint` 说明。录制中两个按钮禁用。
- 实时跟脸只在实时效果可用时挂：`UseCaseGroup` 是 `Preview + VideoCapture + ImageAnalysis(640×480, KEEP_ONLY_LATEST)`，再加只作用于 `VIDEO_CAPTURE` 的 `OverlayEffect`。分析流的分辨率/裁切/旋转和录制流不同（V2232A 实测分析 `640×480, crop=640×360, rotation=90/270`，录制 `crop=1080×1920, rotation=0`），先用 `LiveFaceBitmap.upright()` 按 `FrameTransform.toUpright` 转正，再 `AnalysisMapping.toViewport()` 把整帧归一化框换到 ViewPort 裁切后的归一化坐标（和预览/录制同一坐标系，单测覆盖四个旋转）。
- 实时检测路径：`ImageProxy.toBitmap()` → `LiveFaceBitmap.upright()` → `MlKitFaceDetector(enableTracking=false).detectBlocking(Bitmap)`（1.4.3 起开 `CONTOUR_MODE_ALL`，把 `FaceContour.FACE` 点包围盒左右各放宽 10%、上 10%、下 5% 当检测框，离线扫描和实时共用；没有轮廓点时退回原始 `boundingBox`）→ `AnalysisMapping.toViewport()` → `LiveFaceSession.onDetected(timestampNanos, faces)`。时间戳是相机单调时钟纳秒，和 `Frame.timestampNanos` 同一个时钟；`LiveFaceSession` 按 tracking id（实时检测没有 id，所以按最近的框）归到同一条在线轨迹，最多同时盖多张脸。
- **宁可多遮，但要收住**：在线停留 `LiveFaceSession.HOLD_MS = 800`（1.4.3 从 1000 收紧，只用于普通预览/非录制状态），没检测到的帧继续按最后的位置盖住，停留期间框按 `STALE_GROW_PER_SECOND = 0.35/s` 放大（封顶 `MAX_STALE_GROW = 1.25`，1.4.3 从 0.5/1.4 收紧；1.4.0 是 1.0/s 封顶 2）；无 id 关联的 `MAX_JUMP = 1.5`；帧时间戳比最近检测早 `LOOK_BACK_MS = 500` 以内也按最近一次检测盖（排队帧）；精确帧时间戳留 `EXACT_HISTORY = 16` 个。**1.4.3 起录制期间 `setKeepTracks(true)`：轨迹到 `Finalize` 才恢复过期，检测卡顿/连续漏检超过 800ms 也不会出现无贴纸帧；同时按最近两次检测（间隔 ≤`VELOCITY_WINDOW_MS=300ms`）估速度，最多往前外推 `PREDICT_MS=300ms`、往回外推 `LOOK_BACK_MS`，速度限速 `MAX_SPEED_FACES_PER_SEC=5` 个脸宽/秒并做 0.5 平滑；录制中只有一张脸、大跳后直接复用旧轨迹，不留下过期鬼影。** 1.4.4 起录制中（keepTracks）漏检超过 `KEEP_STALE_DELAY_MS=50ms` 后额外按 `KEEP_STALE_GROW_PER_SECOND=0.8/s` 放大安全余量、封顶 `KEEP_STALE_GROW_MAX=1.5`（普通预览仍 0.35/s 封顶 1.25；预测窗口仍 300ms，试过 400ms 在折返时误差更大已回退）。检测失败时：没在录制就 `markEffectBroken()` 并重绑成录后补画；录制中则记 `liveCoverFailedDuringRecording`，录完走录后补画。
- **录制片头没有空白贴纸帧（1.4.3 起，1.4.4 加长等待）**：`toggleRecording()` 发现开了遮挡、实时遮挡已绑定，且 `liveSession.hasLiveTrack()` 为空、`analysisDone == 0`（第一帧分析还没处理完）时，先挂起 `pendingStartJob`，最多等 `START_WAIT_FOR_FACE_MS = 1500ms`，或者等到有脸 / 第一帧分析处理完（`analysisDone >= 1`）再真正 `startRecording()`；等待中再点一次录制按钮取消等待。真机实测绑定到首帧分析日志约 0.7–0.9s，第一帧 ML Kit 初始化/检测还要 ~0.3s，1.4.3 的 700ms 会提前超时导致片头空白帧。`live cover stats` 日志里的 `missing=N`：开着遮挡但该帧 `facesForFrame()` 为空、画不出贴纸的录制帧数（有脸且正常应为 0；无人脸场景等于总帧数）。CameraX 1.7.0 的 `OverlayEffect` 源码和实测：队列满时旧帧走 `drawFrameAndMarkEmpty → drawOverlay` 仍会画，不会跳过监听器；1.4.3 合成复现的空白帧根因是检测卡顿 1 秒时 `HOLD_MS=800` 把唯一轨迹过期删掉。**`queueDepth` 必须保持 2**：V2232A 合成实测 q2 输出 173 帧/5.77s（30fps、1.7MB），q4 只有 113 帧/5.77s（19.6fps），q3 只有约 121 帧且文件异常/17MB——加深队列会让出帧掉帧，不能用来等检测。
- `OverlayEffect` 的 `queueDepth = 2`（`CameraViewModel.LIVE_EFFECT_QUEUE_DEPTH`，实测检测+转正约 46–54ms，约一帧半；切两帧让检测完的帧能按 `drawFrameAsync(timestamp)` 精确放行，分析跟不上的帧队列满后自动放行，用最近一次检测结果画）。检测耗时不足 `MIN_DETECT_TO_DRAW_MS = 20ms` 时先等到 20ms 再放行，避免分析帧比同时间戳的录制帧先到、把更早的帧挤掉（实测分析帧早于录制帧到会让 `getFrameToRender` 丢弃帧，极端时 `ERROR_NO_VALID_DATA`）。`drawFrameAsync` 只在 `recordingActive`（收到录制 `Start` 到 `Finalize`）时调用，预览阶段 VIDEO_CAPTURE 没有帧缓冲。
- 预览：`LiveFaceAnalyzer` 每帧把 `LiveFaceSession` 的活动脸发布到 `CameraViewModel.liveFaces`，`CameraFragment` 和 `cover`/`stickers.bitmaps` 一起组合，用 `FollowResolver.coverStickers()` 算出贴纸交给 `StickerLayerView.overlayStickers`（只画、不参与命中/选中框，位图也并进 `layer.bitmaps`）；1.4.2 起 `coverStickers` 按脸框宽高把贴纸拉成矩形，偏移/校验不再传画面宽高比（`aspectRatio` 仍单独给画面框用）。前置摄像头 Android 12L 及以下的预览镜像仍由 `StickerLayerView.mirrorX` 翻转整层处理（`LayerMapping`），Android 13+ 预览不镜像、坐标和录制流一致（V2232A API34 实测）。
- 录后补画退路（实时效果不可用、绑定失败、`live_effect_broken`、`DEBUG_FORCE_FALLBACK` 或录制中检测失败）：不挂效果，录到 `cache/record`（`live=false`）；录完 `CameraCoverPolicy.finish()` 决定去向；开着遮挡时先 `VideoScanner` 扫成片得轨迹，再用 `StickerLayout.withCoverStickers()` 配跟随贴纸，连同固定贴纸交给 `VideoExporter` 导出到相册；进度把扫描映射到前 `SCAN_SHARE = 40` %、导出占其余，`cancelProcessing()` 取消协程（扫描/导出都会停），最后删中间文件。录制途中实时检测坏了时（`live=true` 但 `liveCoverFailedDuringRecording`）走同一套补画，输入是那条待定相册记录，成功后删掉原记录。扫描失败按 `face_scan_frames_failed` / `face_scan_detector_failed` 提示。
- **修了一个 1.3.0 之前就存在的 bug**：`processDiedDuringLiveEffect()` 原来只读 `live_effect_running`，没读 `live_effect_broken`，导致 `markEffectBroken()` 写下的标记下次进相机页不生效。现在启动时先读 `live_effect_broken`，为 true 直接回退并打 `live effect is marked broken; fall back to post-processing`。

**相机页界面（2026-12-23，查的是 Material 1.14.0 的源码和 AAR，Android 14 真机实测；报告在 `docs/phase-camera-ui.md`）**

- Material 1.14.0 自带只有图标的按钮样式：`?attr/materialIconButtonOutlinedStyle`（还有 `…FilledStyle`、`…FilledTonalStyle`）。没有文字，图标当作复合图标交给 `TextView` 排；要配 `android:contentDescription`。
- **`MaterialButton` 会把 inset 加到内边距上**（`MaterialButtonHelper.loadFromAttributes()` 里是 `setPaddingRelative(paddingStart + insetLeft, …)`）。M3 的按钮四边 inset 4dp；图标按钮样式是内边距 10dp、图标 20dp，加上 inset 正好是 48dp。按钮宽高写死、又改了图标大小时，要让「内边距 + inset + 图标」正好等于写死的宽高，否则图标偏在一侧。相机页的两个圆钮是 24dp 图标配 `android:padding="8dp"`。这种偏移在截图上目测不出来（偏 2dp 时我没看出来），要按像素量图标和圆的外接矩形。
- XML 里的 `android:padding` 优先于样式里的 `paddingLeft` 等各边的值，但盖不过 `paddingStart` / `paddingEnd`（SDK 自带的属性文档写明的，真机上也验了）。
- `FrameBox` 会把所有子 View 都拉成和自己一样大。要浮在画面上的东西（录制提示）做成它的兄弟，放在外层的 `FrameLayout` 里。
- 浮在贴纸层上面的 View 只要不是 `clickable`，触摸就会落到贴纸层上，不挡手势（真机上验过：选中贴纸后点录制提示的位置，贴纸被取消选中）。
- 只作用于 `VIDEO_CAPTURE` 的 `OverlayEffect` 不录制就不出帧：绑定之后要等第一次开始录制才有 `first frame`，之后才打 `live effect is running`。
- vivo 的 Toast 最多两行，放不下的末尾换成省略号。「已停止录制，已保存到 Movies/blockFace/文件名」会被截掉文件名的后半，所以 1.2.2 起这条提示不带文件名（「已停止录制，已保存到 Movies/blockFace」，真机上是两行，完整）。

**校准开关和常量（真机上要钉死的）**

- `FrameTransform.ROTATION_SIGN`（`geometry/FrameTransform.kt`，默认 -1）：相机帧画布的旋转方向，按 `Frame.getRotationDegrees()` 的文档推导。已在 vivo V2232A（Android 14）真机上验证是对的：后置 `rotationDegrees=90`、前置 270，成片里的贴纸都是正的。别的机型上如果成片里画面是正的、贴纸却是横的或倒了，就改成 1。
- `CameraViewModel.DEBUG_FORCE_FALLBACK`（默认 false）：改成 true 强制走「录后补画」，用来在真机上验证回退路径。
- 实时效果的回退状态存在 SharedPreferences `camera` 里（`CameraViewModel` 的常量）：
  - `live_effect_broken`：实时效果在这台机器上出过问题（绑定失败、GL 线程异常、绘制出错、上一次进程在效果运行期间没了）。一旦置上，以后进相机页都走录后补画。要重新试实时效果：`adb shell run-as com.blockface.app rm shared_prefs/camera.xml`（debug 包），或者清除应用数据。**删之前先把应用停掉**（`adb shell am force-stop com.blockface.app`）：应用活着的时候这个文件的内容缓存在内存里，删了也会被写回去。
  - `live_effect_running`：保险标记，意思是「实时效果刚启动，还没证明它是好的」。绑定带上效果时落下（在 `bindToLifecycle()` 之前，绑定本身把进程带崩也留得下），开始带效果录制时再落一次。清掉的时机有四处：
    1. **绑定成功后 5 秒**（`CameraViewModel.LIVE_EFFECT_GRACE_MS`）到点，而且当时没在录制（`disarmLater()`，1.2.2 加的）；
    2. 效果连续出了 10 帧（`HEALTHY_FRAMES`）。它只在录制时才出帧；
    3. 带效果录制收尾，或者开始录制失败；
    4. 效果被关掉（`closeEffect()`：重新绑定、效果出错、页面销毁都会走到）。

    那个 5 秒的任务在开始录制、关效果、页面销毁时取消。进程在标记落着的窗口里没了（原生崩溃，或者别的线程上的崩溃，应用接不住），下次启动读到它就改走录后补画。
  - **标记落着的窗口只有两个**：绑定后的头 5 秒；带效果录制的前 10 帧。真机上验过（1.2.2，V2232A）：停在相机页不录，6 秒后设置文件是空的，这时强行停止再进来是 `fallback=false`；绑定后 0.94 秒强行停止，再进来是 `fallback=true`。要这个 5 秒是因为不录制效果就不出帧，没有它的话停在相机页不录时标记会一直落着。
  - **1.2.1 及以前的包没有这个 5 秒**：停在相机页不录时标记一直落着，`adb install -r`、强行停止、退到后台被回收都会让下次启动永久回退。在这些包上装包之前要先按返回退出相机页。
- 相机页底栏（`fragment_camera.xml`）：两头 48dp 的图标按钮、中间 128dp 的录制按钮、间距 16dp，合计 256dp，320dp 宽的屏幕也放得下。录制中的红色是 `@color/camera_record_red`（提示的红点和录制按钮的底色共用），红点的闪烁在 `res/anim/record_blink.xml`（500ms 淡到 0.2、500ms 淡回）。1.4.0 起底栏上方多了遮挡人脸按钮行（不塞进底栏）。
- 相机遮挡人脸常量：`CameraViewModel.DEFAULT_COVER_PATH = "res:sticker_love"`（默认贴纸，爱心眼笑脸；换贴纸面板仍有 `res:sticker_mosaic` 等）、`LIVE_EFFECT_QUEUE_DEPTH = 2`、`MIN_DETECT_TO_DRAW_MS = 20`、`START_WAIT_FOR_FACE_MS = 1500`、`SCAN_SHARE = 40`；`LiveFaceSession.HOLD_MS = 800`、`STALE_DELAY_MS = 150`（离最近一次检测超过它才算卡住，1.4.4 是 50）、`STALE_GROW_PER_SECOND = 0.35`（预览时卡住后余量的增速，引用 `FaceTrack.HOLD_GROW_PER_SECOND`）、`RECORD_STALE_GROW_PER_SECOND = 1.5`（录制中卡住后的增速）、`MOTION_SLACK_PER_FACE = 1`（脸在动时，等检测结果的这段时间里每挪一个脸宽高补多少余量）、`SLACK_MAX = 0.7`（余量最多多放大 70%；1.14 × 1.7 ≈ 1.94，和 1.4.4 卡住时的绝对大小一样）、`ROLL_CONTINUITY_MS = 1000`、`MAX_JUMP = 1.5`、`LOOK_BACK_MS = 500`、`PREDICT_MS = 300`、`VELOCITY_WINDOW_MS = 300`、`MAX_SPEED_FACES_PER_SEC = 5`、`VELOCITY_SMOOTHING = 0.5`、`EXACT_HISTORY = 16`（`KEEP_STALE_GROW_PER_SECOND = 0.8`、`KEEP_STALE_DELAY_MS = 50`、`KEEP_STALE_GROW_MAX = 1.5`、`MAX_STALE_GROW = 1.25` 是 1.4.4 的，1.4.5 已删）；`RollSearch.TURNS`（0/45/…/315 共 8 个角度）、`REFINE_ABOVE_DEGREES = 30`（检出的脸离「在这个角度上正过来」差这么多以上，就换最近的 45° 复检一次）、`RECENTLY_LOST_MISSES = 3`、`FaceDetector.LOST_SHALLOW_RUN = 3`；`StickerGeometry.FACE_BITMAP_SCALE = 1.6`（位图比贴纸的框大这么多倍；「不确定」的圆角矩形的角离中心 1.40 个半框，圆底位图（可见圆半径是位图半边的 100/108）至少要 1.52 倍才盖得住，1.4.5 的 1.5 倍其实差 1%；正常的帧贴纸是脸的轮廓，用不到这么大）、`UNCERTAIN_SLACK = 0.15`（余量到这么多，遮挡贴纸的形状就完全是「不确定」的圆角矩形）；`FaceOutline.FACE_CORNER` 没有了，圆角矩形的圆角（半宽、半高的 45%）写在 `FaceOutline.uncertain` 里；`CameraCoverPolicy.finish()` 决定录制收尾走直接保存 / 补固定贴纸 / 补固定贴纸+扫脸跟随；`AnalysisMapping.toViewport()` 是分析帧坐标到 ViewPort 的换算。
- `VideoExporter.MAX_LONG_SIDE = 1920`：导出帧长边上限。超过时会缩放，缩放后的宽高各自向下取到偶数。
- `StickerBitmaps.MAX_LONG_SIDE = 1024`：贴纸位图长边上限。
- `Sticker.MAX_COUNT = 20`、`Sticker.MIN_WIDTH_FRACTION`、`MAX_WIDTH_FRACTION`：贴纸数量和大小范围。
- `TrimRange.MIN_DURATION_MS = 1000`：最短保留时长；视频本身不足 1 秒时就是整个视频，没法再裁。
- `ThumbnailLoader.COUNT = 24`：时间轴缩略图的张数，按时间均分取。时间轴上的格子数由屏幕宽度定，格子比缩略图多时相邻格子重复用同一张。
- `TrimRangeView.TRACK_HEIGHT_DP = 36`（缩略图带高度）、`HANDLE_HIT_RADIUS_DP = 24`（把手的可点半径，缩略图带左右也各留这么多）。颜色在 `res/values/colors.xml` 的 `trim_*`。
- `FaceTrack.SAMPLE_INTERVAL_MS = 100`：轨迹两个点之间的间隔，也是扫描时的检测频率（每秒 10 帧）；`COVER_BEFORE_START_MS = 500`：轨迹第一次检测到脸之前，离起点不超过这么久也提前按第一个点盖住，更早的不出现；`HOLD_AFTER_END_MS = 1500`：轨迹结束后贴纸在最后位置再停 1.5 秒，停留期间余量按 `HOLD_GROW_PER_SECOND = 0.35/s` 加、封顶 `HOLD_GROW_MAX = 1.25`（1.4.3 从 0.5/1.4 收紧；1.4.5 起加在 `FaceSample.slack` 上，叠在最后一个点自己的余量上，再由 `FollowResolver` 按脸框宽高分别换算）。两者都在 `coverAt()` 里。
- `Follow`（**1.4.6 起的现行值**）：`DEFAULT_SCALE = 1`、`COVER_CENTER_DROP = 0.0`。`COVER_WIDTH_SCALE` / `COVER_HEIGHT_SCALE` 已删：跟随贴纸的框就是脸框（宽 = 脸框宽 × (1 + 余量)，高 = 脸框高 × (1 + 余量)），可见形状是脸的轮廓（`Sticker.outline`，见 `FaceOutline`），不是框。a.mp4 干净包导出：贴纸面积占画面中位 34.1%（1.4.5 是 46.0%），贴纸像素 ÷ 脸轮廓面积中位 0.93（1.4.5 是 1.31）；按「脸框内的皮肤没盖住超过 4%」的旧口径 249 帧里有 106 帧算露脸（露出像素合计 155 万、最差 11.5%；露出的是额头两角、下颌两侧、下巴以下），**这是龙哥选的方案，不是回归**。
- `Follow`（**下面是 1.4.5 的值，1.4.6 起见上一条**）：`DEFAULT_SCALE = 1`、`COVER_WIDTH_SCALE = 1.14`、`COVER_HEIGHT_SCALE = 1.14`、`COVER_CENTER_DROP = 0.0`。检测框已经不含放宽量（轮廓点按倾角摆正后的包围盒），可见贴纸是贴脸的圆角矩形，每边超出脸轮廓 7%（1.4.4 是 14%–18%）。宽取 1.14 是在 a.mp4 的 249 帧上量的：1.10 倍有 38 帧露出一条脸颊（最差约 4% 脸面积），1.14 倍 5 帧（约 2%），1.18 倍 2 帧；调低之前先重跑。最终包导出脸轮廓口径露脸 0 帧（露出像素合计 1,513、最差 1.24%），离线重放 54 组（2 组真实 + 52 组非空扰动）两种口径都是 0/0。**但盖住的面积和 1.4.4 基本一样**（a.mp4 上贴纸像素占画面的中位 44.5% → 46.0%）：形状变了，大小没怎么变；漏检缺口里的帧还比 1.4.4 宽 6%–7%。`FollowResolver` 的宽 = `face.w × (1 + slack) × COVER_WIDTH_SCALE`、高 = `face.h × (1 + slack) × COVER_HEIGHT_SCALE`。
- `Follow`（**下面是 1.4.3/1.4.4 的值，1.4.5 起见上一条**）：`DEFAULT_SCALE = 1`（相对「刚好盖住整张脸」的倍数）；1.4.3 起 `COVER_WIDTH_SCALE = 1.08`、`COVER_HEIGHT_SCALE = 1.14`、`COVER_CENTER_DROP = 0.0`（1.4.2 是 1.20/1.32/0.06）。检测框改为 ML Kit 脸轮廓点包围盒放宽左右各 10%、上 10%、下 5% 后，实测中位约为皮肤宽的 1.17 倍、皮肤高的 1.01 倍；再乘 1.08/1.14 让笑脸/椭圆贴纸贴合脸轮廓，去掉 1.4.2 专门给下巴/脖子留的 0.12 倍高度和 0.06 下移。`FollowResolver` 仍是宽 = `face.w × COVER_WIDTH_SCALE`、高 = `face.h × COVER_HEIGHT_SCALE`，**不乘位图宽高比、也不和画面宽高比有关**，任何贴纸（方形/长条/相册图）都直接贴合检测框；`MAX_WIDTH_FRACTION = 12`（跟随贴纸宽上限，截断时高按同一比例缩放；固定贴纸仍受 `Sticker.MAX_WIDTH_FRACTION` 限制）。实际 a.mp4 干净包导出用脸轮廓口径露脸 0 帧（最差 3.87% < 4%），但下巴以下脖子露出（旧 `cover.py` 全肤色口径报 30 帧、最差第 159 帧 12%）——这是 1.4.3 的取舍：只保脸轮廓，脖子不特意遮。收紧再低于 1.08/1.14（如 1.05/1.12）离线 67 组重放就会在 32 组里露脸（139 帧），不要再降。`followFor` 的 `offsetY` 扣掉 `COVER_CENTER_DROP`（现在为 0）。
- 一键遮挡（1.3.0 起）先弹 `StickerPicker` 选贴纸（内置贴纸或相册图，标题 `R.string.cover_pick_sticker`），选好后才扫描；已有轨迹时只换贴纸不重扫（`EditorViewModel.coverFaces(imagePath)`）。内置里仍有 `res:sticker_mosaic`（108×108 灰色马赛克格子）。
- `FaceDetector.FRAME_WIDTH_PX = 720`：送检测的画面宽度上限。
- `FaceTracker`：`MAX_BREAK_MS`（5000，= `TrackPolisher.MAX_RECONNECT_MS`，同一个跟踪 id 断了超过它才另起一条）、`MAX_JUMP`（1.5，没有跟踪 id 时中心点离多远就不认，以脸的宽高为单位）。`finish()` 不丢短轨迹，去误检在 `TrackPolisher` 最后一步。
- `TrackPolisher`（**1.4.5 起的现行值**）：`MAX_GAP_MS`（500）、`MAX_RECONNECT_MS`（5000）、`MAX_RECONNECT_JUMP`（1.5）、`MAX_RECONNECT_SPEED`（4）、`MAX_SIZE_RATIO`（3）、`MIN_DURATION_MS`（300）没变。新增 `DIP_RATIO = 0.93`（单个真实点比前后两个点（都在 `GAP_MS = 150` 内）都小了 7% 以上，才补到两边的大小；`guardDips`，替代 1.4.3/1.4.4 的「前后各 3 个真实点取最大」——那个本意是防检测器偶尔给小一次，结果脸凑近、远离镜头时正常的帧也被放大）、`GAP_COVER_SCALE = 1.22`（缺口里的点：`slack = (1 + 2 × gapMargin) × 1.22 − 1`，贴纸再乘脸框系数 1.14，所以缺口帧是脸框的 (1 + 2 × gapMargin) × 1.39 倍，比 1.4.4 的 × 1.31 宽 6%–7%；要收紧缺口就从这里调，调完重跑离线重放）、`SLACK_DECAY_PER_SAMPLE = 0.82`（缺口里的余量向两边每个取样点衰减到 82%，缺口边界上不会一帧大、一帧小）。**有检测的帧 `slack = 0`**，位置、大小就用检测到的。`gapMargin` 的公式和系数没变（`GAP_MARGIN_MIN=0.05`、`GAP_MARGIN_PER_JUMP=1.2`、`GAP_MARGIN_MOTION_FREE=1.8`、`GAP_MARGIN_MOTION_PER_SPEED=0.115`、`GAP_MARGIN_LONG_FREE_SEC=1.0`、`GAP_MARGIN_LONG_PER_SECOND=0.3`、`GAP_MARGIN_CAP=1.0`）。倾角按连续性纠正（`alignRolls`，见上面「人脸跟随」）。处理顺序：断开（`split`）→ 接回（`join`）→ `guardDips` → `alignRolls` → `fillGaps` → `smoothSlack` → `dropStrayFlashes`；`smoothReal`、`limitSizeChanges`、`REAL_SIZE_WINDOW`、`REAL_SIZE_CAP`、`SIZE_DECAY_PER_SAMPLE` 已删。离线重放 54 组（2 组真实 + 52 组非空扰动）露脸 0/0（放宽框口径最差 3.42%）。
- `TrackPolisher`（**下面是 1.4.3/1.4.4 的值；`REAL_SIZE_WINDOW`、`REAL_SIZE_CAP`、`SIZE_DECAY_PER_SAMPLE` 和处理顺序里的 `smoothReal`、`limitSizeChanges` 1.4.5 已删，现行值见上一条**）：`MAX_GAP_MS`（500，相邻两点隔了超过它算断开）、`MAX_RECONNECT_MS`（5000，断开不超过它且位置和大小连得上就接回）、`MAX_RECONNECT_JUMP`（1.5）、`MAX_RECONNECT_SPEED`（4，缺口每长 1 秒允许多挪 4 个脸宽，距离取 1.5 和它的大者）、`MAX_SIZE_RATIO`（3，两头大小最多差 3 倍）、`REAL_SIZE_WINDOW`（3，真实检测点大小取前后各 3 个里最大）、`REAL_SIZE_CAP`（1.25，真实点大小最多比自己的框大这么多倍）、`SIZE_DECAY_PER_SAMPLE`（0.82，相邻两个 100ms 取样点大小最多缩 18%，缺口的大框按它向两边衰减）、`MIN_DURATION_MS`（300，孤立短轨迹丢掉）。1.4.3 起：**真实检测点的中心不再做 ±200ms 平均**（快速转头时平滑会滞后，收紧后直接露脸；`SMOOTH_HALF_WINDOW` 已删），每个真实点保持检测到的中心；缺口里横向位置线性插值，纵向用两端相邻检测（`VELOCITY_WINDOW_MS=300` 内）的速度做三次 Hermite 插值，大小在两头之间线性插值再乘 `1 + 2 × gapMargin`。`gapMargin = min(GAP_MARGIN_CAP, GAP_MARGIN_MIN + GAP_MARGIN_PER_JUMP × jump + GAP_MARGIN_MOTION_PER_SPEED × max(0, speed − GAP_MARGIN_MOTION_FREE) + GAP_MARGIN_LONG_PER_SECOND × max(0, gapSec − GAP_MARGIN_LONG_FREE_SEC))`，常量 `GAP_MARGIN_MIN=0.05`、`GAP_MARGIN_PER_JUMP=1.2`、`GAP_MARGIN_MOTION_FREE=1.8`、`GAP_MARGIN_MOTION_PER_SPEED=0.115`、`GAP_MARGIN_LONG_FREE_SEC=1.0`、`GAP_MARGIN_LONG_PER_SECOND=0.3`、`GAP_MARGIN_CAP=1.0`（最大放大 3 倍）；`jump` 是两头中心位移除以脸尺寸，`speed` 是两端相邻检测的移动速度（脸大小/秒）。旧 `GAP_MARGIN_PER_SECOND`、`span`、`connected` 已删。处理顺序 `smoothReal`（真实点只取邻近最大框，不拿缺口框）→ `fillGaps` → `limitSizeChanges` → `dropStrayFlashes`。离线 15 组有效真实 + 52 组非空扰动（57 组名义里 5 个原始文件为空）=67 组重放脸部露脸 0/0、最差 3.7%、跳过无贴纸 18 帧；因此 a.mp4 不再因为缺口就盖满整屏。
- `RetrieverFrameSource.MAX_BATCH_BYTES`（64 MB，按帧序号取时一批的上限）。

**看日志（tag `BLOCK_FACE`）**

- 导出：`export start: input=WxH, frame=WxH, bitmap=WxH, trim=起始-结束ms, animated=…`，前三个要对得上；不裁时 `trim=none`；`animated=true` 表示布局里有跟随贴纸，这时紧跟一条 `export overlay first frame: presentationTimeUs=…, sourceTimeMs=…ms`（两个时间之差应该正好是裁剪起点，不裁时两个相等）；`export done: WxH, frames=N`，裁剪后帧数应该约等于保留时长 × 帧率；失败是 `export failed, code=…`。
- 缩略图取不到是 warning，不影响编辑和导出，时间轴上留灰块：`read frame failed`（某一帧解不出来）、`open video for thumbnails failed`（整个视频打不开）。
- 人脸扫描（1.3.0 起）：点「遮挡人脸」先弹选贴纸面板，选好后是 `face scan start: duration=…ms, aspectRatio=…`；取帧是 `frames by index: delivered=N, stride=…, batch=…, stoppedAt=…`（按帧序号）或 `frames by time: delivered=N, size=WxH`（按时间点，按帧序号不行时会两条都有）；中途失败是 `getFramesAtIndex(…) failed`；扫描结束是 `face scan done: tracks=N, frames=N, framesWithFaces=N, detectorInitMs=…, firstDetectMs=…, bridged=…, bridgedMs=…, maxBridgedMs=…, droppedShort=…, maxNoFaceMs=…, maxUncoveredMs=…, elapsed=Tms`。`elapsed ÷ frames` 是每个检测间隔「取帧 + 检测」的耗时，`detectorInitMs` 是创建检测器的耗时，`firstDetectMs` 是第一帧光检测就花了多久（V2232A 上实测 31 / 318 ms，推断第一帧还带着模型加载）；`bridged` / `bridgedMs` / `maxBridgedMs` 是接回的缺口数 / 一共 / 最长（毫秒），`droppedShort` 是当成误检丢掉的孤立短轨迹数，`maxNoFaceMs` 是检测到过脸之后最长一段没检测到脸的空档，`maxUncoveredMs` 是轨迹空隙里最长一段一条轨迹都没有（算上轨迹结束后的停留）；检测器起不来是 `create face detector failed`，检测出错是 `detect faces failed`。
- 相机绑定：`camera fragment attached` → `camera fragment view created` →（`live_effect_broken` 已置上时先打 `live effect is marked broken; fall back to post-processing`）→ `camera page created: fallback=…` → `camera provider ready` → `permission result: …` → `bind: front=…, withEffect=…, withAnalysis=…, cover=…, viewPort=宽/高, rotation=…` → `bound: front=…, liveEffect=…, liveCover=…, analysis=…, fallback=…, api=…`；`preview: …`（竖屏手机上应该是 `cropRect=Rect(0, 0 - 1920, 1080)`、`upright=1080x1920`，不是整帧就说明 ViewPort 配错了）；开着遮挡且绑上分析流时多一条 `analysis: 640x480, crop=Rect(0, 60 - 640, 420), rotation=90`；`mirrorX=…`；效果正常是 `live effect is running`（V2232A 上实测：绑定时不打，要到开始录制之后、连续出了 10 帧才打）。
- 相机实时遮挡：分析流首帧 `live face analysis: size=640x480, crop=Rect(0, 60 - 640, 420), rotation=90, t=…`（t 是 ImageInfo 纳秒时间戳）；首次检测到脸 `live face first: t=…, cx=…, cy=…, w=…, h=…, faces=N`（ViewPort 归一化坐标）；录制收尾（开着遮挡时任何收尾都打）`live cover stats: live=…, analysis=N, withFaces=N, exact=N, fallback=N, missing=N, grown=N, maxSlack=X, detectAvgMs=N, failed=…`（analysis 是分析帧数，withFaces 是其中检测到脸的帧数，exact/fallback 是叠加层按该帧时间戳查到/没查到检测结果的帧数，missing 是开着遮挡但该帧查不到脸、无贴纸可画的帧数，grown（1.4.5 起）是画了贴纸并且带了余量的录制帧数、maxSlack 是其中最大的余量（0.7 = 多放大 70%），detectAvgMs 是转正位图+ML Kit 的平均耗时；1.4.5 起画面里没有脸时 detectAvgMs 是 100–120，有脸时 35–70）；`live face detect failed`（检测器异常，带堆栈）；录制中检测失败 `live face detection failed while recording; will post-process when it stops`，录制前检测失败 `live face detection failed; fall back to post-processing`；`drawFrameAsync(…) failed`。
- 相机录后补画（开着遮挡时多两步）：`cover fallback scan start: duration=…ms, aspectRatio=…` →（`video scanner` 的 `frames by index` / `face scan done`，和编辑页同一条）→ `cover fallback scan done: tracks=N`（没脸/没扫出轨迹也会继续导出固定贴纸）；扫不了 `cover fallback scan failed: …` 或 `cover fallback: read recording info failed`；然后 `export start/done`、`saved:`、`export_saved` 提示。
- 相机出问题（都会回退到录后补画，日志里带完整堆栈）：`bind with effect failed`（带效果的分组绑定不了）、`bind camera failed`（相机完全绑不上，会提示「无法启动相机」）、`overlay thread crashed`（效果的 GL 线程上有没被接住的异常）、`draw overlay failed`（绘制回调出错）；启动时看到 `the process died while the live effect was running`，说明上一次进程是在保险标记落着的窗口里没的：绑定后 5 秒内，或者带效果录制的前 10 帧（1.2.2 起；更早的包停在相机页时被非正常结束也会，见「校准开关」里的 `live_effect_running`）。
- 相机第一帧（每次绑定打一条，前后摄各一份）：`first frame: cropRect=…, rotationDegrees=…, size=…, isMirroring=…, cover=…, t=…`。同样要到开始录制之后才出现。
- 录制：`record start: live=…, cover=…, liveCover=…, file=…`；`recorded: …`（成片的分辨率和裁切）；`saved: …`；失败是 `record failed: …`、`start recording failed`、`handle recording result failed`。
- 实时检测失败后再录制收尾：`live cover failed during recording; post-processing the recording`（文件不当成品，改走补画）；扫描失败的提示文案沿用编辑页的 `face_scan_frames_failed` / `face_scan_detector_failed`。

**崩溃日志文件**

- `BlockFaceApp` 给所有线程装了默认的未捕获异常处理器：先把堆栈写进 `files/crash.log`（最多 64 KB），再交给系统照常处理，进程还是会退出。崩溃时没连 adb 也能事后把堆栈拉回来：`adb shell run-as com.blockface.app cat files/crash.log`（debug 包）。原生崩溃（SIGSEGV 之类）不会经过这里，那种只能看 `adb logcat -b crash`。

**其他坑**

- 贴纸位图由 `StickerEditor` 持有，不直接从 `StickerBitmaps` 的 LruCache 取：缓存预算只有应用堆的 1/16，贴纸多了会把还在画面上的位图淘汰掉，贴纸会凭空消失。
- **量遮挡范围的脚本要知道贴纸跟着脸转了（1.4.5 起）**：按贴纸像素取水平外接框的指标（`export_eval.py` 的「外接框占画面」「宽高 ÷ 皮肤宽高」）量的是转过之后的外接框，倾角只有 5° 时就比贴纸本身大 8% 左右，不能直接和 1.4.4 比；比大小用「实际盖住的面积」（贴纸像素数），比贴合用按倾角摆正之后的探出比例（`export_tightness.py`）。1.4.5 的成片指标不能和 1.4.3/1.4.4 报告里的数混着看。1.4.6 起贴纸是脸的轮廓多边形（也是凸的，「黄色像素的凸包」照样适用），评估脚本和 1.4.6 的产物位置见 `docs/phase-camera-face-follow.md` 的 1.4.6 一节。自己写离线标定时，脸框中心要像 `MlKitFaceDetector.toDetected()` 那样从「摆正后的坐标系」转回原画面：留在转正后的坐标系里，倾角越大描点整体偏得越多，量出来的「皮肤超出描点」是假的（1.4.6 开发中犯过，拿 `prod720` 探针日志的 cx/cy 对一下就能发现）。这些脚本不在工程里，位置见 `docs/phase-camera-face-follow.md` 的 1.4.5 一节。
- Android 9 及以下不申请存储权限：成品放应用专属目录 `Movies/blockFace`，通过 FileProvider 才能交给系统播放器「打开」。
- 首页导入视频时用 `takePersistableUriPermission` 持久化了只读授权，从不释放；超上限后只是不再持久化，不崩溃。
- 相机页强制竖屏，所以 lint 会报 `SourceLockedOrientationActivity`，这是有意为之。
- 相机页在 Android 10 及以上直接写相册时，记录先标成 `IS_PENDING`，录完才解除；中途失败会删掉这条记录。
- 相机页的 `bind()` 是幂等的：已经是想要的状态（同一个页面生命周期、同一个摄像头、带不带效果/实时遮挡一致、用例还绑着）就跳过。CameraX 会跟着页面生命周期自己开关相机，回到前台不需要重绑。切换摄像头、开关遮挡用 `forceRebind` 强制重绑（开着遮挡只换贴纸模板时不用重绑，`applyCover` 只换模板和位图）。
- 没有贴纸时实时效果不碰效果的画布（省掉每帧锁画布和清屏）。贴纸从有变成没有的那一帧还会再画一次空白的，不然上一帧的贴纸会留在后面的成片里。
- 编辑页的 `PlayerView` 用的是 `texture_view`（`fragment_editor.xml`）：默认的 `SurfaceView` 在应用切到后台时表面会被销毁，视频暂停或播完时播放器不会往新表面上重绘，回来就是一片黑（比如去相册选完贴纸回来）。
- 编辑页导出成功（`ExportUi.Done`）时 `EditorFragment` 用 `parentFragmentManager.setFragmentResult(HomeFragment.REQUEST_EXPORT_SAVED)` 把 `location`/`uri` 交给首页再 `popBackStack()`，首页用 Material `Snackbar` 显示完整 `export_saved` 文案并带「打开」（`MediaSaver.open`），避开 vivo Toast 两行截断文件名。导出失败、取消仍留在编辑页；相机页停止录制仍留在相机页（行为未动）。WIP 包里若看到「导出后仍留在编辑页」是 1.4.0 及以前的包。
- `cover.py --sticker yellow` 的「肤色」包含下巴以下脖子/领口：1.4.3 不再专门遮脖子/下巴，所以 a.mp4 干净包导出用旧 `cover.py` 全肤色口径会报 30 帧（150–168、201–205、211–216，最差第 159 帧 12%），这些像素都在下颌以下；用脸轮廓口径（`FaceContour.FACE` 包围盒去掉放宽量后的皮肤区域）复查是 0 帧（最差 3.87% 第 126 帧 < 4% 阈值），轮廓内切椭圆口径也是 0 帧（最差 3.41%）。帧差法 `cover_diff.py` 报的「未变肤色」要再分类：棕眼睛/笑线色 `#4E342E` 与原片暗肤色重合占大头，真露脸同样 0；`v143-final/a-metrics.txt` 有完整分类。离线重放用「检测器放宽轮廓框内的皮肤」当脸参考区域，15 真实 + 52 非空扰动 0/0。a.mp4 约 3–4 秒仍有一段检测器漏检，1.4.3 的 Hermite + 运动/位移/时长余量让缺口框不再盖满整屏（可见 bbox 面积中位 54.4%、≥90% 0 帧）。
- 编辑页的裁剪时间轴（`TrimRangeView`）横贯屏幕底部，两端的把手离屏幕边缘很近。它用 `systemGestureExclusionRects`（API 29 起）把自己从系统手势里排除了，免得全屏手势下拖左把手触发「返回」；这段留白没在真机上验证过。
- 麦克风被拒两次之后，vivo 不再弹麦克风的权限框，`permission result` 直接返回 `RECORD_AUDIO=false`，这时可以录，成片没有音轨。
- lint 的警告条数要和上一版比，多出来的那一条往往是真的写错了：2 期下多出的一条 `UnusedResources`，是布局里把 `@string/export` 写成了 `@string_export`（少了冒号）。构建不报错，lint 里表现为那条字符串资源没有被用到。
