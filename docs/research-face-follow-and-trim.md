# blockFace 调研：贴纸跟随人脸 + 简单剪辑

- 日期：2026-12-22
- 性质：只调研，不改代码。本文件是这次在工程里唯一新增的东西。
- 读法：
  - **确认过**：看过一手来源（所用版本的源码包、Maven 上的 AAR/POM、官方文档引文、本机 SDK 源码）。出处见第五节。
  - **估计**：没有实测也没有官方数据，靠推断得出。第五节单列。
  - **没查到**：找了，没找到依据。第五节单列。
- 取证的限制：这台机器直连不到 `developer.android.com`、`developers.google.com`、`ai.google.dev`、`github.com`。官方文档的内容是通过 Context7 索引和网页读取工具取到的引文，页面地址都标了，但没有逐页通读。源码、AAR、POM 都是从 Google Maven 下载的原始文件，放在工程外（见文末）。

---

## 一、结论先行

### 1. 总表

| 需求 | 能不能做 | 推荐做法 | 工作量（人日） | 最大风险 |
| --- | --- | --- | --- | --- |
| 需求二：裁掉头尾 | 能，全是现成 API | 一份裁剪区间同时交给预览（ExoPlayer）和导出（Transformer） | 3.5–5.5 | Transformer 的裁剪没在真机上跑过（端点、非关键帧起点）。风险低 |
| 需求一 (a)：导入视频里贴纸跟脸 | 能 | 导入后离线扫一遍得到「人脸轨迹」，一键遮挡；导出时逐帧按轨迹定位贴纸 | 7–11 | 这台手机上 ML Kit 能不能用、多快，没验证；侧脸、远脸会漏检 |
| 需求一 (b)：相机录制时贴纸跟脸进成片 | 能 | 预览跟随 + 录后补画：检测帧从预览画面取，录完后用导入视频那套流程补画。「三路流实时烧录」按源码在这台手机上大概率绑不上，不做 | 3.5–5.5 | 录完要等一会儿处理；预览的检测频率比三路流低 |

三期加起来是 14–22 人日。另外建议先花 0.5–1 人日做一轮真机探针（第四节第 0 期），它决定离线扫描用哪种取帧方式，并确认下文「先要真机才能定的三件事」的第 2 条。

**工作量的口径**：1 人日 = 一个熟悉本工程的人完整干一天，含自测、单测和真机验证，不含需求变更。每一项的拆分写在各自的设计一节里。

### 2. 推荐方案

- **检测引擎用 ML Kit 的 bundled 版**（`com.google.mlkit:face-detection:16.1.7`）。模型打进包里，文档层面不依赖 Google 服务；支持多张脸和跟踪 id；最低系统版本满足 minSdk 26。代价是应用包增大约 7 MB（官方数字），而且它的依赖会把 `INTERNET` 权限带进清单，可以用清单合并规则摘掉。
- MediaPipe 的 `tasks-vision` 不推荐：最新稳定版 1.5.0 的 minSdk 是 28，比工程的 26 高；arm64 原生库 22.3 MB，是 ML Kit 的 2.6 倍。
- **导入视频**：解码取帧，逐帧送检测器，得到「每张脸在每个时刻的位置」。用户点一个按钮「遮挡人脸」，应用给每条轨迹自动贴一张贴纸。
- **导出**：沿用现在的「整帧透明位图」，只是改成贴纸位置变了就重画一次，每一帧按该帧的时间查轨迹。绘制器还是 `StickerRenderer.draw()`，「一份数据、一套几何、一个绘制器」不变。
- **相机**：不动现有的相机绑定（还是预览 + 录制两路），检测帧从预览画面上取，预览里贴纸跟着脸走；录完后用导入视频那套流程补画进成片。这样不新增崩溃面。代价是录完要等一会儿处理。
- 不做「加 `ImageAnalysis`、录制流实时烧录」：按 CameraX 1.7.0 的源码，预览 + 录制 + 分析这一组在 Android 15 的手机上会被直接拒绝，这台测试机用不了（2.4 节，按源码推断，待试绑确认）。
- **剪辑**：Transformer 1.11.1 的裁剪只有一个入口，就是 `MediaItem.ClippingConfiguration`。预览和导出用同一份裁剪区间。

### 3. 先要真机才能定的三件事

1. 这台 vivo 上 ML Kit bundled 能不能初始化、单帧多久。测试机是国产手机，不能假设有 Google 服务。
2. 预览 + 录制 + `ImageAnalysis` 确实绑不上吗。按 CameraX 1.7.0 的源码推断是绑不上、会抛 `IllegalArgumentException`，试绑一次就能确认。
3. 60 秒的视频离线扫描要多久。没有官方数据，也没有实测。

### 4. 需要龙哥先定的三件事

完整的列表在 2.10 和 3.9。最影响做法的是这三件：

1. 接不接受 ML Kit（包体、Google 的条款、统计上报）。
2. 相机页用「预览跟随 + 录后补画」行不行。代价是录完要等一会儿处理。
3. 剪辑一期只做「裁掉头尾」行不行。

---

## 二、需求一：贴纸跟随人脸

### 2.1 现状

- `Sticker`（`model/Sticker.kt`）记中心、宽度比例、旋转，全是相对「竖直画面」的归一化坐标，和时间无关。
- 三个宿主都调 `StickerRenderer.draw(canvas, stickers, frameW, frameH, bitmaps)`：编辑页的 `StickerLayerView`、相机 `OverlayEffect` 的绘制回调、导出的整帧位图。
- 导出（`ui/export/VideoExporter.kt`）把贴纸画进一张和输出帧等大的位图，用 `BitmapOverlay.createStaticBitmapOverlay()` 叠上去，整段视频位置不变。
- 相机页（`ui/camera/CameraViewModel.kt`）绑定 `Preview` + `VideoCapture<Recorder>` + 16:9 的 `ViewPort`，`OverlayEffect` 只作用于录制流；回退路径是录到缓存再补画。
- 相机帧到竖直画面的换算在 `geometry/FrameTransform.kt`（基准是 `cropRect`，`ROTATION_SIGN` 没在真机验证过）；`geometry/LayerMapping.kt` 负责 Android 12L 及以下前置预览镜像时的左右翻转。
- 工程现在没有任何联网权限，清单里只有 `CAMERA` 和 `RECORD_AUDIO`。

### 2.2 人脸检测方案对比

字节都是实际下载 AAR 量出来的，按 arm64 算，未压缩。「连带新进来的类库」是递归解析 POM 后按类文件大小加出来的，算上限。

| | ML Kit bundled<br>`com.google.mlkit:face-detection:16.1.7` | MediaPipe<br>`com.google.mediapipe:tasks-vision:1.5.0` | 系统自带<br>`android.media.FaceDetector` | 系统自带<br>Camera2 人脸统计 | Jetpack 自带 |
| --- | --- | --- | --- | --- | --- |
| 依赖 Google 服务吗 | 不依赖。模型在编译期静态链接进应用；要 Google 服务的是另一个 unbundled 版。这台手机上没验证 | 不依赖 | 不依赖 | 不依赖 | 没有自带的检测器。`androidx.camera:camera-mlkit-vision:1.7.0` 只是接 ML Kit 的桥，自己不检测 |
| 包体积增量 | 本包 13.4 MB：原生库 8.52、模型资源 4.28、类 0.58。连带新进来的类库约 4.2 MB。官方口径是「应用包增大约 6.9 MB」 | 约 29.5 MB：原生库 22.3（tasks-core 12.75、LiteRT 5.94、GPU 3.42、API 0.22），类库约 7.2。模型另算：短距离 0.23，全距离 0.68，带关键点的 3.76 | 0 | 0 | 桥本身 6.5 KB |
| 单帧耗时 | 官方数据没查到。估计 10–40 毫秒（480–720 像素宽的输入，FAST 模式） | 官方数据：BlazeFace 短距离模型，Pixel 6，CPU 2.94 毫秒，GPU 7.41 毫秒。只是单次推理，不含图像格式转换 | 没查到。估计 10–50 毫秒（320 像素宽的图） | 相机 HAL 每帧给出结果，应用这边不占 CPU | — |
| 跟踪 id | 有，要调 `enableTracking()` | 没查到公开的跟踪 id 字段。Face Landmarker 内部有跟踪 | 没有 | 只有 FULL 模式才有，SIMPLE 模式下是 -1 | — |
| 多张脸 | 支持。官方提醒不要同时开轮廓检测，因为轮廓模式只检测一张脸 | Face Detector 文档写的是一张或多张。Face Landmarker 的 `numFaces` 默认是 1，为 1 时才做时间平滑 | 可以设最多几张 | 有上限，取决于相机 HAL | — |
| 能拿到什么 | 外接框、头部姿态角 | 外接框和几个关键点（Face Detector）；478 个三维关键点（Face Landmarker） | 两眼中点、眼距、置信度、姿态角。没有外接框 | 外接框、置信度；FULL 模式下可能有眼睛和嘴的位置 | — |
| 最低系统版本 | 文档写 API 23，AAR 清单里是 21 | **28**（AAR 清单），比工程的 26 高 | API 1 | API 21 | — |
| 许可证和商用限制 | ML Kit Terms of Service，并入 Google APIs Terms of Service。已核对的三条正文里没有禁止商用；禁止反编译和提取模型。Google APIs 条款全文没读 | POM 是 Apache 2.0。模型文件的许可证写在模型卡上，这次没取到 | Android 框架，Apache 2.0 | 同左 | Apache 2.0 |
| 隐私（会不会联网） | 输入图像的处理全在端上，不上传。SDK 会向 Google 发性能和使用统计。依赖 `transport-backend-cct` 会把 `INTERNET` 和 `ACCESS_NETWORK_STATE` 合并进应用清单 | 输入不上传，同样会发性能和使用统计。包里有 `RemoteLoggingClient` 类，依赖里同样有 `transport-backend-cct`；`litert-api` 会带进前台服务权限 | 不联网 | 不联网 | — |
| 结论 | 推荐，待真机验证 | 不推荐：系统版本不够，体积大 | 只能当兜底：没有外接框，只适合正脸（推断，SDK 文档没写） | 用不上：CameraX 1.7.0 没有读取它的接口 | — |

几点说明：

- **四个 ABI 的问题**：ML Kit 的 AAR 里有四个 ABI 的原生库，合计 33.3 MB（未压缩）。工程现在打的是不拆 ABI 的通用包，直接加依赖的话四个都会进去。要只带 arm64，需要加 `abiFilters` 或者按 ABI 拆包。这是构建配置的改动，要龙哥点头。
- **MediaPipe 的系统版本**：要用它，要么把 minSdk 提到 28，要么用 `tools:overrideLibrary` 强行覆盖（26、27 上不保证能跑）。两者都不划算。
- 还有一个没展开调研的方向：只要 BlazeFace 模型（0.23 MB），直接用 LiteRT 运行时自己跑。能省掉 MediaPipe 的 12.75 MB 原生库和它带进来的 WorkManager、Room 等依赖，但前处理、后处理都要自己写。LiteRT 自己的 arm64 原生库是 5.94 MB，它的依赖和许可证这次没查。

### 2.3 导入视频的离线检测怎么做

目标是：对一段视频，按固定频率取帧送检测，得到「时间 → 每张脸的位置」。下表按 60 秒、1080p、30fps（1800 帧）、每秒检测 10 帧（600 帧）估。**耗时和代码行数全部是估计**，依据在第五节。

| 取帧办法 | 60 秒视频耗时（估计） | 实现复杂度（估计） | 准确度 | 评价 |
| --- | --- | --- | --- | --- |
| **B. `MediaCodec` + `MediaExtractor` 解码到 `ImageReader`**，顺序解码，隔帧检测 | 10–25 秒 | 中高，约 200–280 行 | 最好。每帧的时间戳是解码器给的，定帧率和变帧率的视频都对得上 | 最稳、最快，代价是代码最多 |
| **D. `MediaMetadataRetriever.getFramesAtIndex()`** 分批取连续帧（API 28+） | 15–35 秒 | 中，约 80–120 行 | 时间按「帧序号 ÷ 平均帧率」推，定帧率视频没问题，变帧率会偏 | 代码少。返回的是整帧 ARGB 位图（1080p 一张 8.3 MB），要小批量取，4K 更要小心；各机型可靠性不清楚 |
| **A. `getScaledFrameAtTime(t, OPTION_CLOSEST)`** 逐个时间点抽帧 | 30–120 秒 | 低，约 60 行 | 帧是准的，但 API 不返回实际时间戳，只能当它等于请求的时间 | 慢。适合当兜底 |
| A′. 同上，用 `OPTION_CLOSEST_SYNC` | 整段 1–3 秒 | 低 | 只拿得到关键帧，间隔通常 1–2 秒，跟不上移动的脸 | 只适合「这段视频里有没有脸」 |
| C. Media3 1.11.1 的 `FrameExtractor.getFrame()`（`media3-inspector-frame`） | 60–300 秒 | 低 | 帧是准的 | 每次取帧都是一次 seek，默认用软件解码器，不适合密集取帧；适合做缩略图 |
| E. Media3 的 `VideoSink` 或自定义效果读帧 | 不适用 | 高 | — | `VideoSink` 是一整套要自己实现的接口；ExoPlayer 按播放时钟出帧，落后就丢帧（推断），不适合把每帧都读出来 |

关于 C 的来历：Maven 索引里 `androidx.media3` 组有一个 `media3-inspector-frame:1.11.1`，源码里是 `FrameExtractor`（`@UnstableApi`）。`getFrame(positionMs)` 返回带时间戳的 `Bitmap`，可以挂 `Presentation.createForHeight(480)` 之类的效果，在取帧时就缩小。类注释写明：有的输入会出现偏色或对比度过高。它的操作都跑在主线程的 Handler 上。

Media3 自己的叠加通道也做不了检测：`TextureOverlay.getOverlaySettings(presentationTimeUs)` 每帧都调，但拿不到像素。

**推荐**：定义一个取帧接口 `FrameSource`，先写 D（半天）上探针；60 秒视频能在 15 秒内扫完、没有取帧失败，就用 D，否则写 B。A 留作兜底：API 26、27 没有 D；个别机型 D 或 B 失败时也退到 A。

### 2.4 相机实时检测怎么做

**能不能在现有绑定之外再加 `ImageAnalysis`：按 CameraX 1.7.0 的源码推断，这台手机上绑不上。** 这是推断，试绑一次就能确认。依据：

- CameraX 文档：一次最多绑 3 个用例，「超出设备能力会抛 `IllegalArgumentException`」。`CameraController` 的文档写明，视频录制默认关着，就是因为它可能影响别的用例，低端机上可能要先关 `ImageAnalysis` 才能开录制。
- CameraX 1.7.0 判断组合支不支持，用的是自己的表，表在 `GuaranteedConfigurationsUtil.kt` 里，和 `CameraDevice.createCaptureSession` 的官方表一致。匹配规则是：路的数量要相等，类型要一一对应（PRIV 对 PRIV，YUV 对 YUV），大小不能超出。表里三路流的组合都带一路 JPEG 或 RAW。预览（PRIV）+ 录制（PRIV）+ 分析（YUV）这一组**不在** 8 位的保证表里，Android 13 起的 Stream Use Case 表里也没有。
- 表里找不到时，CameraX 会退到「系统组合查询」那张表。那张表在 Android 15 上只有单路 PRIV 和「PRIV + JPEG」；要到 Android 16 才有 `PRIV s1080p + YUV s1080p + PRIV s1080p` 这一组。测试机是 Android 15，用不上。
- 另有一份机型名单可以额外放行几组组合，但只有三星 S7、Pixel 6 到 9、Galaxy S24 和 S25 系列，放行的是「预览 + 一路 VGA 大小的 PRIV + 分析」，录制 1080p 也用不上。vivo 不在名单里。
- 绑不上时抛的是 `IllegalArgumentException`，消息是「No supported surface combination is found for camera device」（`SupportedSurfaceCombination.kt` 第 730 行）。工程里 `bind()` 已经接住异常并提示「无法启动相机」，所以不会崩。
- `CameraXConfig.Builder.setExtraSupportedSurfaceCombinations()` 可以往表里加组合，但它是 `@RestrictTo(LIBRARY_GROUP)`，不是给应用用的。

以上几条的出处是事实清单的 B1–B4 和 B14–B16。

所以结论是：这台手机上拿不到第三路流来做检测，只能从预览画面取帧。

**这台手机上的替代办法（API 都确认过）**：

1. **从预览画面取帧**（推荐）。`PreviewView.getBitmap()` 返回和 View 等大的 ARGB 位图，内容就是屏幕上看到的预览。它必须在主线程调，文档提醒不要在绘制回调里调。取回来的坐标已经是「显示坐标」，除以 View 的宽高就是归一化坐标，用不着 `FrameTransform`。代价是主线程上每次有一次读回，估计每次 5–15 毫秒（这台手机整屏 1260×2800，一张位图约 14 MB），只能用较低频率（每秒 8 次左右）。`PixelCopy` 有一组异步接口可以把回调放到工作线程，目标位图也可以比源小，省掉一次缩放。但它的重载只收 `SurfaceView`、`Surface`、`Window`；`PreviewView` 是 `FrameLayout`，类注释说它内部是一个 `SurfaceView` 或 `TextureView`，遍历子 View 应该拿得到，这次没核实。
2. **只走录后补画**：录制时什么都不做，录完再扫。最省事，但预览里看不到贴纸跟没跟上。
3. **`OverlayEffect` 的 `Frame` 里读像素**：不行。`Frame` 只有 `getCropRect()`、`getRotationDegrees()`、`getSize()`、`isMirroring()`、`getTimestampNanos()`、`getSensorToBufferTransform()` 和 `getOverlayCanvas()`，没有图像数据。

**三路流要是绑得上该怎么做**（留作记录，这台手机用不上）：`OverlayEffect` 的类注释里就是这么举例的：用 `ImageAnalysis` 做检测，这一帧的结果出来后，调 `drawFrameAsync(ImageInfo.getTimestamp())` 放行这一帧。队列深度大于 0 时帧先排队，等到被放行才渲染；队列满了最老的帧会被自动渲染，那几帧就没有贴纸。`Frame.getTimestampNanos()` 和 `ImageInfo.getTimestamp()` 是同一个时间戳，所以贴纸可以做到不滞后。注意 `camera-effects` 里没有任何 try/catch（AGENTS.md 已记录），`drawFrameAsync` 在异常处理上也要小心。

**为什么不边录边用预览的检测结果烧录**：预览取帧的结果比画面晚 100–250 毫秒（估计），和录制帧的时间戳也对不上，贴纸会滞后，头一动就可能露脸。录后补画用的是成片自己的帧，位置是准的。

### 2.5 检测结果怎么变成贴纸的移动

**坐标换算**

- 归一化坐标空间不变：仍然是「转正后的画面，左上角是 (0, 0)，宽高各为 1」。轨迹数据也用这个空间存，和贴纸是同一个坐标系。
- **导入视频**：解出来的帧本来就是竖直的（工程现有的尺寸探测也是这么假设的，没在真机核对过）。检测框的像素坐标除以帧的宽高即可，用不到 `FrameTransform`。
- **相机，从预览取帧（一期）**：`PreviewView.getBitmap()` 的坐标是显示坐标。前置摄像头在 Android 12L 及以下，预览是镜像的，要先经 `LayerMapping.toFrameX()` 换回布局坐标，之后的绘制沿用现在的镜像处理。
- **相机，用 `ImageAnalysis`**（只在三路流绑得上的设备上才有这一段）：分析帧是传感器方向的。用 ML Kit 的 `InputImage.fromMediaImage(image, 0)`（不传旋转角），检测框就留在缓冲区坐标里，再用 `FrameTransform.toUpright()`（传入分析帧的 `cropRect` 和 `rotationDegrees`）转成竖直坐标。分组里有 `ViewPort`，所以分析帧的 `cropRect` 和预览、录制是同一个视野（CameraX 文档）。`ROTATION_SIGN` 这个校准常量两边共用，校准一次就够。

**平滑**

- 实时：每条轨迹对中心点和大小各做一个指数平滑，静止时加死区，避免贴纸发抖。检测间隔不固定，平滑系数按实际间隔算。
- 离线：数据是全的，可以做前后双向平滑，没有滞后。短缺口（0.5 秒以内）线性插值补上。

**丢脸**

- 短时间丢（转头、被手挡、漏检一两次）：贴纸停在最后位置等着。
- 离线：同一条轨迹丢了之后又在 2 秒内出现，就线性插值连过去；超过 2 秒或者换了人，当作轨迹结束，贴纸消失，新出现的脸另起一条轨迹。
- 实时：丢了 0.5 秒内保持最后位置，超过就消失，等再次出现。这里的取舍见 2.10 第 4 条。
- 自动遮挡时贴纸默认比脸大，取 1.4 倍，宁可多遮也不露脸。

**多张脸的关联**

- ML Kit 开 `enableTracking()` 后每张脸有 `trackingId`，直接按 id 归轨迹。
- 如果 id 缺失或者换了引擎，退到按外接框的重合度和中心点距离做最近邻关联（连续两帧之间）。
- 轨迹持续时间短于 0.5 秒的丢掉，滤掉误检。

### 2.6 导出怎么带动画

**Media3 1.11.1 的叠加可以每帧变位置。** 确认过的源码都在 `media3-effect-1.11.1-sources.jar` 和 `media3-common-1.11.1-sources.jar` 里：

- `OverlayShaderProgram.drawFrame(inputTexId, presentationTimeUs)` 每一帧都对每个叠加层调一遍 `getTextureId()`、`getVertexTransformation()`、`getOverlaySettings()`、`getTextureSize()`，参数都是这一帧的时间。
- `TextureOverlay.getOverlaySettings(long presentationTimeUs)` 默认返回空设置，子类可以覆盖。`StaticOverlaySettings.Builder` 能设 `setBackgroundFrameAnchor(x, y)`、`setOverlayFrameAnchor(x, y)`、`setScale(x, y)`、`setRotationDegrees()`、`setAlphaScale()`。
- 锚点和缩放的实际算法在 `OverlayMatrixProvider.getTransformationMatrix()`：叠加图按自己的像素大小放在画面上（和画面等大的叠加图就是铺满），绕自己的中心旋转，让「叠加图的锚点」落在「画面的锚点」上，最后整体乘 `scale`。锚点用归一化设备坐标，范围 -1 到 1，文档写明 (1, 1) 是右上角；旋转是逆时针为正。
- 换算成工程的坐标：画面锚点 = `(2 × centerX − 1, 1 − 2 × centerY)`，叠加图锚点取 (0, 0)，`scale = 贴纸宽度比例 × 帧宽 ÷ 贴纸位图宽`，旋转取 `−sticker.rotation`。旋转的正负号要真机核对。
- 一个 `OverlayEffect` 里的叠加层按列表顺序叠放，最后一个在最上面。SDR 输入最多 15 个叠加层，超了构造时抛 `IllegalArgumentException`。HDR 输入只接受 `BitmapOverlay` 和 `TextOverlay`。
- `BitmapOverlay.getTextureId()` 每次都会调 `getBitmap(presentationTimeUs)`；位图对象变了，或者位图被改过（`getGenerationId()` 变了），就调 `GlUtil.setTexture()` 重新上传。所以「同一张位图反复改内容」是被支持的。

**和现在的整帧位图方案怎么共存（推荐做法）**

还是一张和输出帧等大的透明位图，还是用 `StickerRenderer.draw()` 画，只是从 `BitmapOverlay` 继承一个 `AnimatedOverlay`，每一帧按时间算出贴纸位置，位置变了才重画：

```kotlin
/** 导出用的叠加层：每一帧按该帧的时间解析贴纸位置；位置变了才重画整帧位图，没变就不重画，也就不会重新上传 */
private class AnimatedOverlay(
  private val overlay: Bitmap,
  private val width: Float,
  private val height: Float,
  private val stickersAt: (timeMs: Long) -> List<Sticker>, // 已按轨迹解析好的贴纸；内容没变时返回同一个对象
  private val bitmaps: Map<String, Bitmap>,
) : BitmapOverlay() {
  private var drawn: List<Sticker>? = null

  override fun getBitmap(presentationTimeUs: Long): Bitmap {
    val stickers = stickersAt(presentationTimeUs / 1000)
    if (stickers !== drawn) {
      drawn = stickers
      val canvas = Canvas(overlay)
      canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
      StickerRenderer.draw(canvas, stickers, width, height, bitmaps)
    }
    return overlay // 内容改过之后 generationId 会变，BitmapOverlay 会自己重新上传
  }
}
```

- 没有跟随贴纸，或者跟随贴纸这一帧没动的时候，不重画，性能和现在完全相同。
- 跟随贴纸移动时，每一帧多一次软件重画和一次整帧纹理上传（1080p 是 8.3 MB）。估计每帧多 5–12 毫秒。这个数是估计，要在探针里量。
- 贴纸的层叠顺序、超界裁剪都和编辑页一致，因为走的是同一个绘制器。
- 如果导出慢得不能接受，再换成「每张贴纸一个叠加层」：纹理只上传一次，每帧只算矩阵。那时有 15 个的上限和锚点、旋转的校准问题，所以不作为首选。

**时间基准**：Transformer 交给效果的 `presentationTimeUs` 是相对本段起点的微秒数，裁剪之后从裁剪起点起算（`ExoAssetLoaderVideoRenderer` 里 `presentationTimeUs = 解码时间戳 − streamStartPositionUs`）。所以轨迹时间 = 裁剪起点毫秒数 + `presentationTimeUs / 1000`。这一条是按源码推断的，探针里打一行日志就能确认。

### 2.7 交互怎么设计才算操作简单

代价是估计，指在 2.8 的基础上多出来的。方案 A 已经算在 2.8 的工作量里；B 和 C 没算。

| 方案 | 用户操作 | 实现代价（人日） | 评价 |
| --- | --- | --- | --- |
| **A. 一键遮挡** | 点「遮挡人脸」，等一个进度条，画面里每张脸都贴好了。想换样式就点贴纸再选图，想微调就拖 | 1–1.5（按钮、进度、状态） | 推荐。步骤最少，而且轨迹数据本来就得算 |
| B. 点贴纸，再点脸 | 先加一张贴纸，点一下它选中，再点画面里的一张脸，贴纸吸上去 | 再加 0.5–1（按当前时间找脸的命中测试和状态机） | 能挑「哪张脸贴哪张贴纸」。可以放在 A 之后做 |
| C. 手动模式下靠近自动吸附 | 拖动普通贴纸，靠近脸时自动吸上去 | 再加 0.5–1 | 容易误吸，不推荐 |

A 和 B 都建立在同一份轨迹数据上，B 只是多一个入口。

**相机页**：加一个开关「自动挡脸」。打开后，画面里每出现一张脸就自动贴上默认贴纸；用户手动加的固定贴纸照旧。

### 2.8 推荐方案的详细设计

**新增依赖和构建配置**（依赖要进 `gradle/libs.versions.toml`）

- `com.google.mlkit:face-detection:16.1.7`，Maven 索引里是最新的稳定版。本机的 Gradle 缓存里没有 `com.google.mlkit`，说明本机的其它工程没有解析过它（推断），属于首次引入。
- 清单：用 `tools:node="remove"` 摘掉依赖带进来的 `INTERNET` 和 `ACCESS_NETWORK_STATE`，这样统计上报发不出去。摘掉之后 ML Kit 能不能正常初始化是推断「能」（模型在本地），要验证。
- `abiFilters` 只留 arm64，或者按 ABI 拆包。待龙哥定。
- `androidx.camera:camera-mlkit-vision:1.7.0` 这台手机上用不到，它只在有 `ImageAnalysis` 时才有意义。它只是把帧转交检测器并负责关闭。在 camera-core 的 `ImageAnalysis` 上它只能用 `COORDINATE_SYSTEM_ORIGINAL`，坐标换算还是得自己做，所以到做第 4 期时自己写一个 Analyzer 也一样。

**数据模型**

```kotlin
/** 一张脸在某个时刻的位置，都是竖直画面的归一化坐标 */
@Serializable
data class FaceSample(val timeMs: Int, val cx: Float, val cy: Float, val w: Float, val h: Float)

/** 一条人脸轨迹：被当成同一个人的脸连续出现的一段 */
@Serializable
data class FaceTrack(val id: Int, val samples: List<FaceSample>)

/** 贴纸跟着哪条轨迹走。偏移以脸的宽度为单位，这样离镜头远近变化时偏移跟着缩放 */
@Serializable
data class Follow(val trackId: Int, val offsetX: Float = 0f, val offsetY: Float = 0f, val scale: Float = 1.4f)
```

- `Sticker` 加一个可空字段 `follow: Follow? = null`。`StickerLayout` 加一个可空字段 `tracks: List<FaceTrack> = emptyList()`。现有的 JSON 配置是 `ignoreUnknownKeys = true` 加 `encodeDefaults = true`，旧文件读得出来；旧版本读新文件时会跳过不认识的字段。
- 轨迹按每秒 10 个点存，60 秒视频一张脸约 600 个点、24 KB 左右（估计）。编辑页不存盘，轨迹只在内存里。相机页存的 `camera_layout.json` 里不写跟随贴纸，它们每次录制时现生成。
- 一键遮挡产生的贴纸也受 `Sticker.MAX_COUNT = 20` 限制，超出就提示。

**模块**

| 模块 | 位置 | 职责 |
| --- | --- | --- |
| `FaceDetector`（接口）和 `MlKitFaceDetector` | 新包 `vision/` | 包住 ML Kit。输入 `android.media.Image`（YUV）或 `Bitmap`，输出人脸框、跟踪 id、时间戳 |
| `FaceTracker` | `vision/`，纯 Kotlin，有单测 | 归轨迹（按 id，或按重合度）、平滑、丢脸处理 |
| `TrackPolisher` | `vision/`，纯 Kotlin，有单测 | 离线用的后处理：双向平滑、补缺口、去掉短轨迹 |
| `FrameSource`（接口）、`RetrieverFrameSource`（D 和 A）、`CodecFrameSource`（B） | 新包 `media/` | 按时间顺序吐出帧和时间戳，带取消 |
| `VideoScanner` | `media/` | 取帧、检测、跟踪串起来，报进度，可取消 |
| `FollowResolver` | `geometry/`，纯 Kotlin，有单测 | 给一张贴纸、轨迹和一个时刻，返回这一刻贴纸的绝对位置；脸不在就返回 null |
| `FaceTrack`、`Sticker`、`StickerLayout` | `model/` | 上面的数据模型 |
| `StickerEditor`、`StickerLayerView`、`EditorViewModel`、`EditorFragment` | `ui/` | 入口按钮、进度、预览按时解析、跟随贴纸的拖动和缩放 |
| `VideoExporter` | `ui/export/` | 有轨迹时用 `AnimatedOverlay`，否则和现在一样 |
| `CameraViewModel`、`CameraFragment` | `ui/camera/` | 开关、取预览帧、录后补画 |

包名 `vision/` 和 `media/` 是建议，可以并进现有的 `data/`。

**预览怎么跟着动**：`StickerLayerView` 不改。编辑页每次取播放位置（现在是每 200 毫秒轮询，要改成每帧一次）时，把贴纸列表经 `FollowResolver` 解析一遍再交给贴纸层。固定贴纸解析前后一样，跟随贴纸变成这一刻的绝对位置。

**跟随贴纸的手势**：一期只支持单指拖动（改 `offsetX`、`offsetY`）和双指缩放（改 `scale`），不支持旋转，贴纸始终是正的。`StickerEditor.transform()` 里按贴纸有没有 `follow` 分支。

**关键 API 和出处**

| 用途 | API | 出处 |
| --- | --- | --- |
| 配置和取检测器 | `FaceDetectorOptions.Builder().setPerformanceMode(PERFORMANCE_MODE_FAST).enableTracking().build()`，`FaceDetection.getClient(options)` | 已发布的 `play-services-mlkit-face-detection:17.1.0` 里的类，方法签名用 javap 核对过；官方指南 |
| 送帧 | `detector.process(InputImage.fromMediaImage(image, rotation))` 或 `fromBitmap(bitmap, 0)`，回调里取 `List<Face>` | 官方指南 |
| 结果 | `Face.getBoundingBox()`、`Face.getTrackingId()`、`Face.getHeadEulerAngleZ()` | 同上 |
| 相机分析帧 | `ImageAnalysis.Builder` 默认输出 YUV_420_888，默认背压策略是「只留最新一帧」 | `ImageAnalysis.java` |
| 实时烧录（三路流绑得上的设备才做） | `OverlayEffect(VIDEO_CAPTURE, queueDepth > 0, …)`，结果到了调 `drawFrameAsync(timestamp)` | `camera-effects` 的 `OverlayEffect.java` 类注释 |
| 导出动画 | `BitmapOverlay.getBitmap(presentationTimeUs)` | `media3-effect` 的 `BitmapOverlay.java` |

ML Kit 官方给的输入要求：图像至少 480×360，每张脸至少 100×100 像素。所以送检测的图不能太小，预览取帧后要缩到 480–720 像素宽再送。

**工作量拆分（第 2 期和第 3 期，估计）**

| 内容 | 人日 |
| --- | --- |
| 第 2 期：依赖、清单、ABI 配置，检测器的包装 | 1 |
| 第 2 期：取帧 D 加兜底 A，扫描流程（进度、取消）。探针不达标要换成 B 的话，取上限 | 1.5–3.5 |
| 第 2 期：`FaceTracker`、`TrackPolisher` 和单测 | 1–1.5 |
| 第 2 期：数据模型、`FollowResolver`、编解码和单测 | 0.5–1 |
| 第 2 期：界面（按钮、进度、跟随贴纸的手势）和预览按时解析 | 1–1.5 |
| 第 2 期：导出的 `AnimatedOverlay` 和时间映射 | 1 |
| 第 2 期：真机测试和调参 | 1–1.5 |
| **第 2 期合计** | **7–11** |
| 第 3 期：取预览帧、实时跟踪接到预览、镜像处理 | 1–1.5 |
| 第 3 期：录后补画（扫描加自动贴纸） | 1 |
| 第 3 期：开关、状态、文案 | 0.5 |
| 第 3 期：真机测试（前后摄、发热）和调参 | 1–2.5 |
| **第 3 期合计** | **3.5–5.5** |

### 2.9 风险

| 风险 | 说明 | 对策 |
| --- | --- | --- |
| 没有 Google 服务的手机上 ML Kit 不可用或很慢 | 文档只说了模型是静态链接的，没有明说「无 Google 服务也能用」 | 探针第一项。不行的话退到 LiteRT + BlazeFace 模型（未调研，工作量另估） |
| 相机三路流绑不上 | 见 2.4。按源码这台手机绑不上 | 不依赖它：检测帧从预览取，成片靠录后补画 |
| 录后补画要等 | 一段 15 秒的录像，估计要等 10–20 秒 | 用现有的「处理中」覆盖层，有进度、可取消 |
| 预览里的贴纸慢半拍 | 预览取帧的频率低、结果有延迟 | 预览只是参考，成片是按成片自己的帧算的 |
| 漏检 | 侧脸、远脸、被遮挡、暗光下检测不到，脸就露在外面。ML Kit 要求脸至少 100×100 像素 | 自动遮挡只能做到「检测得到的都挡住」。挡不住的地方，用户可以在预览里看到并手动加固定贴纸。说明里要讲清楚 |
| 误检 | 把不是脸的东西当脸，贴纸贴错 | 靠时长阈值过滤；用户可以删 |
| 发热和性能 | 相机页同时跑预览、录制、检测、贴纸绘制 | 检测限在每秒 10 次左右；取帧分辨率取够用的最小值；探针里量温度和掉帧 |
| 导出变慢 | 跟随贴纸移动时要逐帧重画整帧位图 | 探针里量；不行再换每张贴纸一个叠加层 |
| 离线扫描慢 | 见 2.3 | 探针里量；D 不够快就上 B |
| 隐私和合规 | 人脸处理全在端上，不上传；但 ML Kit 和 MediaPipe 都会发使用统计。人脸信息在国内属于敏感个人信息（这不是技术结论，要法务确认） | 摘掉联网权限；隐私政策里写明有人脸检测功能 |
| 许可证 | ML Kit 是 Google 的条款，不是 Apache | 发行前把 ML Kit Terms 和 Google APIs Terms 读一遍 |
| 轨迹时间基准 | 导出回调的时间是不是从裁剪起点起算，是按源码推断的 | 探针里打日志确认 |

### 2.10 待龙哥拍板

1. **检测引擎**：接受 ML Kit bundled 吗？代价是应用包增大约 7 MB，以及它的条款和统计上报（联网权限可以摘掉）。如果不接受，备选是 LiteRT + BlazeFace 模型，需要再调研一轮。
2. **四个 ABI**：加 `abiFilters` 只留 arm64，还是按 ABI 拆包，还是四个都要（原生库 33.3 MB）？
3. **相机页用「预览跟随 + 录后补画」**：录完要等一会儿处理，估计一段 15 秒的录像要等 10–20 秒。能接受吗？不接受的话没有别的路：三路流在这台手机上按源码绑不上（2.4 节）。
4. **丢脸时贴纸怎么办**：停在最后位置，还是消失？这关系到「挡脸」的严格程度。
5. **一键遮挡的默认贴纸**：用现有的三个内置贴纸之一，还是新画一个（比如马赛克格子）？真正的马赛克模糊要读画面像素，现有的画布绘制路径做不到。
6. **一键遮挡是自动遮所有人脸**，还是列出来让用户勾选？前者最简单。

---

## 三、需求二：简单剪辑导入的视频

### 3.1 现状

- 编辑页：`ExoPlayer` 播放整段，`SeekBar` 调进度，每 200 毫秒轮询一次位置。
- 导出：`MediaItem.fromUri(input)` 直接交给 `EditedMediaItem`，不做任何时间上的处理。
- 贴纸坐标是归一化的，和视频长短无关。

### 3.2 Transformer 1.11.1 怎么做时间段裁剪

**写法（确认过源码和官方文档）**

```kotlin
val mediaItem = MediaItem.Builder()
  .setUri(input)
  .setClippingConfiguration(
    MediaItem.ClippingConfiguration.Builder()
      .setStartPositionMs(trim.startMs)
      .setEndPositionMs(trim.endMs)
      .build()
  )
  .build()
val edited = EditedMediaItem.Builder(mediaItem).setEffects(Effects(emptyList(), videoEffects)).build()
```

- 1.11.1 的 `EditedMediaItem.Builder` **没有**裁剪的 setter，裁剪只能写在 `MediaItem` 上。`EditedMediaItem` 内部读的就是 `mediaItem.clippingConfiguration`。
- `ClippingConfiguration` 的 `setStartPositionMs()`、`setEndPositionMs()` 是稳定 API，不需要 `@OptIn`。
- 官方文档的示例（「Trim a clip」，`developer.android.com/media/media3/transformer/transformations`）和这个写法一致。

**能不能和贴纸叠加、HDR 转 SDR、输出方向一起用**：能，它们互不相干。

- 裁剪发生在读素材这一层：`ExoPlayerAssetLoader` 默认用 `DefaultMediaSourceFactory`，后者看到裁剪配置就包一层 `ClippingMediaSource`。
- 贴纸叠加是视频效果；HDR 转 SDR 是 `Composition` 上的设置；方向是解码时就转正的帧（AGENTS.md 已核实）。
- 源码里唯一的互斥是「慢动作展平」和裁剪不能同时用，工程没开慢动作展平。
- 变速和裁剪可以同时用：`SpeedChangingMediaSource` 同时收了这两个参数。

**裁切点是不是帧精确**：按源码是，两端的规则不同。

- **起点**：时间戳早于起点的帧照常解码，但解码出来的画面被丢掉，不送进效果链（`ExoAssetLoaderVideoRenderer.onDecoderInputReady()` 把 `inputBuffer.timeUs < getLastResetPositionUs()` 的记为「只解码」，`feedConsumerFromDecoder()` 里把它们 `releaseOutputBuffer(false)`）。所以输出的第一帧是时间戳大于等于起点的第一帧。
- **终点**：时间戳大于等于终点的样本在读的时候就被换成了流结束标记（`ClippingMediaPeriod.ClippingSampleStream.readData()`），所以最后一帧是时间戳小于终点的那一帧。
- 结果是输出时长等于「终点 − 起点」，误差在一帧以内；输出的时间戳从 0 开始（解码时间戳减去了段起点）。

**声音怎么处理**：跟着一起裁。

- 起点处，时间戳早于起点的压缩音频块整块丢掉（`ExoAssetLoaderAudioRenderer.shouldDropInputBuffer()`）。AAC 一块大约 21 毫秒，所以声音的起点可能比画面晚最多一块。
- 终点处到终点就结束，最后一块可能多出不到一块的长度。

这一节里帧精确和音频端点都是按源码推断的，没有实测。第一期验收时要用「起点落在两个关键帧之间」的视频专门测一次。

### 3.3 更进一步的剪辑能不能做

代价是估计，都是在头尾裁剪的基础上多出来的。

| 功能 | 能不能做 | 代价（人日） | 说明 |
| --- | --- | --- | --- |
| 删掉中间一段，保留两段 | 能 | 3–5 | 导出：一个 `EditedMediaItemSequence` 里放两个 `EditedMediaItem`，各带各的裁剪。源码注释：「序列里的 `EditedMediaItem` 在时间上不重叠」。预览：播放列表里放两个裁剪过的 `MediaItem`。人脸轨迹要按段重新映射时间 |
| 保留多段 | 能 | 再加 3–5 | 机制和上一条一样，工作量在多段时间轴的交互上 |
| 变速 | 能 | 2–4 | `EditedMediaItem.Builder.setSpeed(SpeedProvider)`。效果列表里的 `SpeedChangeEffect` 已标废弃，注释让改用前者。保持音高的 `SpeedParameters` 还是 `@ExperimentalApi`。贴纸轨迹的时间映射会变成非线性的 |

这些都是「数据模型支持，工作量在交互和时间映射上」。这一期不做。

### 3.4 编辑页的预览怎么只播选中的区间

**用 `ClippingConfiguration`，不手动循环。**

- 给播放器的 `MediaItem` 带上和导出一样的裁剪配置。`DefaultMediaSourceFactory` 在起点不为 0 或终点不是「到结尾」时，会自动包成 `ClippingMediaSource`。
- 播到终点时播放器进入 `STATE_ENDED`；设了 `player.repeatMode = Player.REPEAT_MODE_ONE` 就自动从头循环。官方文档提到，循环播放被裁剪的素材是正常用法。
- `player.duration` 变成裁剪后的时长，`currentPosition` 从 0 开始（`ClippingMediaSource` 把窗口时长设成「终点 − 起点」）。进度和显示的时间要按这个来算。
- 起点不在关键帧上时，播放器从前面的关键帧开始解码，把起点之前的画面丢掉，所以开始播放前有一小段延迟。官方文档建议尽量让起点对齐关键帧。编辑页每改一次裁剪都会触发一次，所以拖动过程中不改播放器，松手再改：`player.setMediaItem(newMediaItem, 起始位置)`。
- **更正（2026-12-23，实现时查源码发现）**：这里原来写的是 `player.replaceMediaItem(0, newMediaItem)`，不行。1.11.1 里新旧 `MediaItem` 的地址相同时，`replaceMediaItem` 会就地改写素材（`ExoPlayerImpl.canUpdateMediaSourcesWithMediaItems` → `ProgressiveMediaSource.canUpdateMediaItem`，只比较地址、图片时长和缓存键，不看裁剪配置），不会给素材套上 `ClippingMediaSource`。结果是第一次设裁剪时播放器其实还在播整段。`setMediaItem` 每次都按新的 `MediaItem` 重新建素材，没有这个问题。
- 裁剪配置非法时会在准备阶段出错，原因只有三种（`IllegalClippingException`）：素材的时段数不对、不能定位到起点、起点超过终点。界面把最短时长限制在 1 秒，就能避开最后一种。

**手动循环**（监听 `STATE_ENDED` 再 `seekTo(startMs)`）也能做，但进度的范围、时长都要自己算，不如上面省事。

### 3.5 控件：两个把手的时间轴

**库的情况（确认过）**

- Maven Central 的搜索接口（`search.maven.org`）：`RangeSeekBar` 0 条；`VideoTrimmer` 0 条；「rangeslider」13 条，Android 相关的只有 `kr.co.prnd:flexiblestep-rangeslider:1.0.0`（2021 年 11 月）；「trimmer video」1 条，`life.knowledge4:k4l-video-trimmer:1.0`（2016 年 6 月）。
- JitPack：`Jay-Goo/RangeSeekBar` 没有成功的构建记录；`a914-Gowtham/android-video-trimmer` 取不到。
- `androidx.media3:media3-ui` 里的 `TimeBar` 接口只有一个播放位置（`setPosition()` 和 `OnScrubListener` 的参数都是单个 `position`），`DefaultTimeBar` 只有一个把手。工程编辑页用的 `SeekBar` 也是单把手。

结论：没查到成熟、在维护、能直接拿来的两把手时间轴。**建议自己写一个自定义 View。**

**自定义 View 的要点**

- 一个 `TrimRangeView`：横向的缩略图条，两端各一个把手，选中的区间之外压暗，中间一条播放指示线。
- 触摸处理照 `StickerLayerView` 的写法：按下去时判断离哪个把手近，移动时更新，抬起时回调。把手的可点区域比看到的大（44dp 以上），两条边最小间隔 1 秒。
- 一期缩略图条是固定的，代表整段视频，不滚动。视频很长的时候把手不够精细，以后再做缩放。
- 预计 200–300 行（估计）。

**缩略图怎么取**

- API：`MediaMetadataRetriever.getScaledFrameAtTime(timeUs, OPTION_CLOSEST_SYNC, dstWidth, dstHeight)`，API 27 起。API 26 用 `getFrameAtTime(timeUs, OPTION_CLOSEST_SYNC)` 再自己缩。SDK 源码注释说 `OPTION_CLOSEST`「性能开销通常比其它选项大」，所以缩略图用 `OPTION_CLOSEST_SYNC`。
- 要异步。用 `OPTION_CLOSEST_SYNC` 只解关键帧的话，估计每张 20–60 毫秒，整条约 15–20 张。放在 IO 线程里逐张取、逐张刷，离开页面就取消。
- 返回的位图没有时间戳。`getFrameAtTime` 的注释说「不保证该位置正好有一帧，这时返回附近的一帧」，也可能返回 null。工程在读旋转角的地方已经处理过返回 null 的情况。
- 另一个选择是 2.3 节的 Media3 `FrameExtractor.getFrame()`，同一个 Media3 版本，带缩小效果。但它会多起一个播放器，默认用软件解码，还是 `@UnstableApi`。缩略图用框架 API 就够了。

### 3.6 和现有功能的交互

- **贴纸位置**：裁剪不改画面的大小，贴纸的归一化坐标不受影响。固定贴纸照旧。
- **跟随贴纸**：轨迹的时间是相对原视频的。预览里查轨迹用「裁剪起点 + 当前播放位置」，导出里按 2.6 的时间基准换算。
- **导出时长和进度**：只导出选中的区间。`ExoPlayerAssetLoader` 上报的时长取 `window.durationUs`，也就是裁剪后的时长，所以进度条的 0–100% 对应选中的那一段，选得越短导得越快。这一条是按源码推断的。
- **录后补画**：相机的录后补画调用同一个 `VideoExporter.export()`，加一个可为空的裁剪参数，相机页传 null。

### 3.7 推荐方案的详细设计

| 改动 | 位置 | 内容 |
| --- | --- | --- |
| `TrimRange` | `model/TrimRange.kt`，纯 Kotlin，有单测 | `startMs`、`endMs`，加「播放位置 → 原视频时间」的换算 |
| `TrimRangeView` | `ui/editor/TrimRangeView.kt` | 3.5 节的自定义 View，替换掉 `fragment_editor.xml` 里的 `SeekBar` |
| `ThumbnailLoader` | `media/`（和取帧放一起） | 挂起函数，用 `Flow` 逐张吐缩略图 |
| `EditorViewModel` | `ui/editor/` | 加 `trim` 和 `sourceDurationMs`；建播放器时带上裁剪配置；松手后让播放器按新区间播（原写的是 `replaceMediaItem`，已更正为 `setMediaItem`，见 3.4） |

这一节是调研时的设计，实际实现有几处不同，以 `docs/phase-trim-report.md` 为准。
| `EditorFragment` | `ui/editor/` | 用 `TrimRangeView` 替换进度条；时间显示改成「选中时长」 |
| `VideoExporter.export()` | `ui/export/` | 多一个 `trim: TrimRange?` 参数 |
| 文案 | `res/values/strings.xml` | 裁剪相关的提示 |

**工作量拆分（估计）**

| 内容 | 人日 |
| --- | --- |
| `TrimRange` 和单测 | 0.5 |
| `TrimRangeView` | 1–1.5 |
| `ThumbnailLoader` | 0.5 |
| 预览的裁剪、循环、时间显示 | 0.5–1 |
| 导出的裁剪参数 | 0.5 |
| 真机验证和修 | 0.5–1.5 |
| **合计** | **3.5–5.5** |

### 3.8 风险

| 风险 | 说明 | 对策 |
| --- | --- | --- |
| 端点的实际表现 | 帧精确和音频端点都是按源码推断的 | 第一期验收时专门测一次非关键帧起点 |
| 缩略图取帧慢或者失败 | 各机型不一样 | 异步、逐张刷新；失败的位置留灰块，不影响使用 |
| 拖把手时预览卡顿 | 每次改裁剪配置都要重新准备 | 拖动过程中只改界面，松手才改播放器 |
| 长视频把手不好拖 | 一期是固定比例的时间条 | 先这样，不够再做缩放 |

### 3.9 待龙哥拍板

1. 一期只做「裁掉头尾」，可以吗？删中间、多段、变速放到以后。
2. 最短保留时长定 1 秒，可以吗？
3. 长视频（几分钟以上）一期先不做时间轴缩放，可以吗？

---

## 四、分期建议

| 期 | 内容 | 工作量（人日） | 可验证的产物 |
| --- | --- | --- | --- |
| **第 0 期：真机探针** | 临时加调试开关和日志，在 vivo 上量四件事：(1) ML Kit bundled 能否初始化，单帧多久；(2) 预览 + 录制 + `ImageAnalysis` 试绑是否抛异常；(3) 60 秒视频用 D、A 两种取帧各扫多久；(4) 导出回调里 `presentationTimeUs` 的时间基准，以及逐帧重画的导出速度 | 0.5–1 | 一份实测数据，写进 `AGENTS.md` 的「已核实的事实」；据此定扫描用哪种取帧，并确认三路流确实绑不上 |
| **第 1 期：裁掉头尾** | 3.7 节 | 3.5–5.5 | 单测通过。真机上：裁一段 10–20 秒，成片时长对、首尾帧对、声音在；贴纸位置不变；进度条对 |
| **第 2 期：导入视频贴纸跟脸** | 2.8 节的引擎、扫描、轨迹、解析、一键遮挡、导出动画（不含相机页） | 7–11 | 单测通过（归轨迹、平滑、解析、编解码）。真机上：正脸、侧脸、两人、走动各测一段；成片里贴纸跟住脸，和预览一致；裁剪加跟随一起导出正确 |
| **第 3 期：相机贴纸跟脸（预览跟随 + 录后补画）** | 2.8 节的相机部分 | 3.5–5.5 | 真机上：开关生效；预览里贴纸跟着脸；录完的成片里贴纸跟住脸；前置镜像下位置正确；发热可接受 |
| **第 4 期（可选，测试机做不了）：相机实时烧录** | 加 `ImageAnalysis`，录制流里实时画贴纸。按 CameraX 1.7.0 的源码，只有 Android 16 及以上、并且系统组合查询通过的设备才可能绑上这一组 | 3–5 | 录完即是成品；成片和预览一致；绑不上的设备自动用第 3 期的流程 |

先做第 1 期，因为它最独立、风险最低；第 2 期的导出要用到它的时间映射。

连上手机后，装新包之前可以先用 adb 看一眼（这条命令没在这台手机上跑过，输出的格式各机型不一样）：

```
adb shell dumpsys media.camera
```

在里面找这几个键：

- `android.info.supportedHardwareLevel`：硬件级别。
- `android.scaler.availableStreamUseCases`：是否支持 Stream Use Case。
- `android.statistics.info.availableFaceDetectModes` 和 `android.statistics.info.maxFaceCount`：相机 HAL 的人脸检测模式和最多几张脸。
- `INFO_SESSION_CONFIGURATION_QUERY_VERSION` 对应的键：系统组合查询的版本。这个键是 Android 15 才有的，本机 SDK 源码里没有，字面量没核对。

这几项只能参考。CameraX 1.7.0 判断组合支不支持，主要看它自己的表和机型名单，不看相机 HAL 实际支持什么，所以三路流行不行只能靠试绑。

---

## 五、事实清单

### 5.1 确认过的事实（一手来源）

引号里的中文是官方文档或源码注释的译文。

**A. 人脸检测**

| 编号 | 事实 | 出处 |
| --- | --- | --- |
| A1 | Google Maven 索引（2026-12-22）：`com.google.mlkit:face-detection` 最新 16.1.7；`androidx.camera:camera-mlkit-vision` 最新稳定版 1.7.0，另有 1.8.0-alpha01；`com.google.mediapipe:tasks-vision` 最新 1.5.0；`com.google.android.gms:play-services-mlkit-face-detection` 最新 17.1.0 | `https://dl.google.com/dl/android/maven2/<组路径>/group-index.xml` |
| A2 | ML Kit 人脸检测分两种。unbundled：「模型通过 Google Play 服务动态下载」，应用增大约 800 KB。bundled：「模型在编译期静态链接」，应用增大约 6.9 MB，立即可用。要求 API 23 及以上。依赖写法 `com.google.mlkit:face-detection:16.1.7` | `https://developers.google.com/ml-kit/vision/face-detection/android`，页面更新于 2026-12-18 |
| A3 | bundled 的模型「应用安装时就全部带上，可以直接用」；unbundled 的模型「下载和管理都靠 Google Play 服务」 | `https://developers.google.com/ml-kit/tips/installation-paths` |
| A4 | `enableTracking()` 默认关闭，打开后给脸分配 id。轮廓模式只检测最突出的一张脸，官方提醒不要和跟踪同时开。输入图像至少 480×360，每张脸至少 100×100 像素。实时场景背压策略用「只留最新一帧」 | 同 A2 |
| A5 | AAR 实际字节数（`face-detection-16.1.7.aar`）：`jni/arm64-v8a/libface_detector_v2_jni.so` 8,520,960；armeabi-v7a 5,388,224；x86 9,658,172；x86_64 9,685,400；`assets/models_bundled/` 共 14 个文件 4,277,846；`classes.jar` 582,894 | Google Maven |
| A6 | `face-detection-16.1.7.pom` 的依赖：`transport-api:2.2.1`、`transport-backend-cct:2.3.3`、`transport-runtime:2.2.6`、`play-services-base:18.5.0`、`play-services-basement:18.4.0`、`play-services-mlkit-face-detection:17.1.0`、`play-services-tasks:18.2.0`、`firebase-components:16.1.0`、`firebase-encoders:16.1.0`、`firebase-encoders-json:17.1.0`、`com.google.mlkit:common:18.11.0`、`kotlin-stdlib-jdk7:1.7.20`。许可证字段是 ML Kit Terms of Service | Google Maven |
| A7 | 二进制里的方法签名（javap）：`FaceDetectorOptions.Builder` 有 `enableTracking()`、`setPerformanceMode()`、`setLandmarkMode()`、`setContourMode()`、`setClassificationMode()`、`setMinFaceSize()`、`setExecutor()`；`Face` 有 `getBoundingBox()`、`getTrackingId()`、`getHeadEulerAngleX/Y/Z()`；`FaceDetection.getClient(options)`；`FaceDetector.process(InputImage)` | `play-services-mlkit-face-detection-17.1.0.aar` 里的 `classes.jar` |
| A8 | ML Kit 条款：「输入数据的处理完全在设备上，ML Kit 不把这些数据和结果发给 Google 服务器」；「可能不定期连接 Google 服务器，接收缺陷修复、更新的模型和硬件加速兼容信息；也会发送应用中各 API 的性能和使用指标」；「不得反向工程，或试图提取源码或任何相关软件，模型算相关软件」。条款并入 Google APIs Terms of Service | `https://developers.google.com/ml-kit/terms` |
| A9 | ML Kit Android 数据披露：所有功能都收集设备信息（厂商、型号、系统版本和构建版本、可用的机器学习硬件加速器）、应用包名和版本、标识符（bundled 功能是「不用于唯一标识用户或设备的单次安装标识符」）、性能指标（如耗时）、API 配置（如图像格式和分辨率）、输入输出大小、功能版本、事件类型、错误码 | `https://developers.google.com/ml-kit/android-data-disclosure` |
| A10 | `transport-backend-cct-2.3.3.aar` 的清单里有 `android.permission.INTERNET` 和 `android.permission.ACCESS_NETWORK_STATE`；`transport-runtime` 的清单里有 `ACCESS_NETWORK_STATE`。库清单里的权限会随清单合并进入应用 | AAR 里的 `AndroidManifest.xml` |
| A11 | AAR 清单的最低版本：`face-detection` 是 21；`play-services-mlkit-face-detection` 是 19；MediaPipe 的 `tasks-vision:1.5.0` 和 `tasks-core:1.5.0` 是 **28**；`litert:2.4.2` 和 `litert-api:2.4.2` 是 24 | 同上 |
| A12 | MediaPipe `tasks-vision-1.5.0.pom`：许可证 Apache 2.0；依赖 `tasks-core:1.5.0`、`guava:27.0.1-android`、`annotation:1.1.0`。`tasks-core-1.5.0.pom` 依赖 `litert:2.4.2`、`litert-gpu:2.4.2`、`transport-backend-cct:3.1.0`、`protobuf-javalite:4.26.1`、`flogger` | Google Maven |
| A13 | AAR 实际字节数：`tasks-core-1.5.0.aar` 的 arm64 原生库 12,752,472，类 1,579,712；`litert-2.4.2.aar` arm64 5,935,696；`litert-gpu-2.4.2.aar` arm64 3,415,408；`litert-api-2.4.2.aar` arm64 220,808；`tasks-vision-1.5.0.aar` 类 304,419。传递依赖里还有 `work-runtime:2.9.1`、`room-*:2.5.0`、`play-services-basement:18.4.0`、`asset-delivery:2.3.0`、`protobuf-javalite` | Google Maven；用脚本递归解析 POM 得到 |
| A14 | `tasks-core` 里有 `tasks/core/logging/RemoteLoggingClient`、`TasksStatsLogger`、`TasksStatsProtoLogger` 等类；`litert-api` 的清单带 `FOREGROUND_SERVICE` 和 `FOREGROUND_SERVICE_DATA_SYNC` | AAR 里的类列表和清单 |
| A15 | MediaPipe Tasks 隐私声明：「输入数据的处理在设备上进行，不发送到 Google 服务器」；「会向 Google 发送应用中 API 的性能和使用指标」；开发者有责任就指标的处理取得用户同意 | `https://developers.google.com/edge/mediapipe/solutions/privacy` |
| A16 | MediaPipe 参考延迟：Face Detector（BlazeFace 短距离），Pixel 6，CPU 2.94 毫秒，GPU 7.41 毫秒，单次推理 | `https://developers.google.com/edge/mediapipe/solutions/agents` |
| A17 | BlazeFace 短距离模型「为手机前置摄像头、近距离自拍类图像优化」，输入 128×128。README 写「2 米内效果最好」，全距离模型是 5 米内。Face Detector 的选项有 `runningMode`、`minDetectionConfidence`（默认 0.5）、`minSuppressionThreshold`（默认 0.3），文档的选项表里没有 `numFaces`。Face Landmarker 有 `numFaces`（默认 1，为 1 时做时间平滑）、`minTrackingConfidence`、`outputFacialTransformationMatrixes`，关键点模型输出 478 个三维关键点 | `https://developers.google.com/edge/mediapipe/solutions/vision/face_detector`、`.../face_landmarker`；`github.com/google-ai-edge/mediapipe` 的 `mediapipe/modules/face_detection/README.md` |
| A18 | 模型文件大小：`blaze_face_short_range.tflite` 229,746 字节；`blaze_face_full_range_sparse.tflite` 676,746；`face_landmarker.task` 3,758,596 | `https://storage.googleapis.com/mediapipe-models/...` |
| A19 | `android.media.FaceDetector`（API 1）：找出位图里的人脸；位图必须是 565 格式；宽度必须是偶数；`Face` 有 `confidence()`（「大于 0.3 通常就够好」）、`getMidPoint()`（两眼中点）、`eyesDistance()`、`pose()`。文档里没有外接框，也没有跟踪 id | 本机 SDK 源码 `sources/android-30/android/media/FaceDetector.java` |
| A20 | Camera2 的人脸统计（API 21）：`Face` 有 `getBounds()`、`getScore()`（1–100）、`getId()`、眼睛和嘴的位置；「设备上报 SIMPLE 模式时，人脸 id 应为 -1」；置信度建议过滤掉低于一半的。相关键：`android.statistics.info.availableFaceDetectModes`、`android.statistics.info.maxFaceCount`、`android.statistics.faces`。CameraX 1.7.0 的 camera-core、camera-camera2、camera-camera2-pipe、camera-video、camera-view 里没有人脸检测相关的类 | SDK 源码 `android-30/android/hardware/camera2/params/Face.java`、`CameraCharacteristics.java`；对 AAR 类列表的搜索 |
| A21 | `camera-mlkit-vision:1.7.0` 的 `MlKitAnalyzer`：把帧依次转给一组检测器，全部完成后回调结果；结果里带帧的时间戳；用 camera-core 时只能用 `COORDINATE_SYSTEM_ORIGINAL`，输出坐标是「应用了旋转的缓冲区」 | `camera-mlkit-vision-1.7.0-sources.jar` |

**B. CameraX 1.7.0**

| 编号 | 事实 | 出处 |
| --- | --- | --- |
| B1 | `bindToLifecycle`：「一次最多绑 3 个用例，超出目标相机设备的能力会抛 `IllegalArgumentException`」；能支持的分辨率取决于硬件级别，默认保证见 `CameraDevice.createCaptureSession` | `https://developer.android.com/reference/kotlin/androidx/camera/lifecycle/ProcessCameraProvider` |
| B2 | `CameraController`：「视频录制默认关闭，因为它可能影响其它用例，低端机上尤其如此。可能要先关 `ImageCapture` 或 `ImageAnalysis` 才能开录制」 | `https://developer.android.com/reference/kotlin/androidx/camera/view/CameraController` |
| B3 | `GuaranteedConfigurationsUtil.kt` 的 8 位保证表：LEGACY 没有录制流；LIMITED 加了 `(PRIV, PREVIEW) + (PRIV, RECORD)`、`(PRIV, PREVIEW) + (PRIV, RECORD) + (JPEG, RECORD)` 等；FULL、RAW、BURST、LEVEL-3 的表里也没有「PRIV + PRIV + YUV」 | `camera-camera2-1.7.0-sources.jar` 里 `androidx/camera/camera2/adapter/GuaranteedConfigurationsUtil.kt` 第 78–358 行 |
| B4 | 同一文件：10 位表里有 `(PRIV, PREVIEW) + (PRIV, RECORD) + (YUV, RECORD)`，第 644 行。Stream Use Case 表（第 663 行起，Android 13 及以上）的三路组合是 `PRIV + PRIV + JPEG` 和 `PRIV + YUV + JPEG`，没有 `PRIV + PRIV + YUV`。Android 15 可查询的组合只有 `PRIV + JPEG` 几种。Android 16 可查询的组合里有 `(PRIV, S1080P) + (YUV, S1080P) + (PRIV, S1080P)`，第 1051 行 | 同上 |
| B5 | `CameraDevice.createCaptureSession` 的官方保证表（LEGACY、LIMITED、FULL、RAW、BURST、LEVEL-3）和 CameraX 的一致，没有「预览 + 录制 + 分析」 | SDK 源码 `android-30/android/hardware/camera2/CameraDevice.java` 第 574–680 行 |
| B6 | 找不到支持的组合时抛 `IllegalArgumentException`：「No supported surface combination is found for camera device - Id … and Hardware level …」 | `camera-camera2-1.7.0-sources.jar` 里 `adapter/SupportedSurfaceCombination.kt` 第 730 行 |
| B7 | `CameraXConfig.Builder.setExtraSupportedSurfaceCombinations()` 存在，但标了 `@RestrictTo(Scope.LIBRARY_GROUP)`，注释写的是给合作方用的 | `camera-core-1.7.0-sources.jar` 里 `CameraXConfig.java` 第 560–607 行 |
| B8 | `ImageAnalysis.Builder`：输出格式默认 YUV_420_888，可选 RGBA_8888、NV21、PRIVATE；「请求 RGBA_8888 或 NV21 有额外开销，格式转换要时间」；背压默认「只留最新一帧」；`setOutputImageRotationEnabled(true)` 之后输出帧已转正、旋转角返回 0，「640×480 的图在中端设备上平均多 10–15 毫秒」，API 23 起 | `camera-core-1.7.0-sources.jar` 里 `ImageAnalysis.java` 第 1350–1481 行 |
| B9 | `ViewPort`：同一个 `ViewPort` 下的用例，「输出的裁切区域映射到同一个传感器区域」；`ImageAnalysis` 的裁切区域是 `ImageProxy.getCropRect()`；「裁切之后所有用例产出相同的画面，分辨率可能不同」 | `https://developer.android.com/reference/kotlin/androidx/camera/core/ViewPort` |
| B10 | `OverlayEffect` 类注释：帧到了先进一个 GL 纹理队列；`drawFrameAsync(long)` 把帧取出并渲染；队列满了，最老的帧会被自动取出渲染。「可以用 `ImageAnalysis` 做二维码检测，这一帧的结果出来后，调 `drawFrameAsync` 并传入 `ImageInfo.getTimestamp()`」；不做实时分析就把队列深度设成 0 | `camera-effects-1.7.0-sources.jar` 里 `androidx/camera/effects/OverlayEffect.java` 第 46–71 行 |
| B11 | `Frame.getTimestampNanos()`：「和其它流的同一帧的时间戳一致，比如同一帧的 `ImageAnalysis` 输出，这个值等于 `ImageInfo.getTimestamp()`」。`Frame` 的公开方法只有 2.4 节列的那几个 | 同上，`androidx/camera/effects/Frame.java` |
| B12 | `PreviewView.getBitmap()`：`@UiThread`；返回 ARGB_8888、和 View 等大的位图，「是 View 上显示内容的位图表示」；预览没开始返回 null；「不要在绘制方法里调」 | `https://developer.android.com/reference/kotlin/androidx/camera/view/PreviewView` |
| B13 | `UseCaseGroup.Builder.addEffect()`：效果的目标只能是单独的 `PREVIEW`、`VIDEO_CAPTURE`、`IMAGE_CAPTURE`，或文档列出的几种组合。`OverlayEffect` 构造函数的 `queueDepth`：「分析耗时长的就把值设大，免得结果出来之前帧被释放」 | `https://developer.android.com/reference/kotlin/androidx/camera/core/UseCaseGroup.Builder`、`.../effects/OverlayEffect` |
| B14 | `ExtraSupportedSurfaceCombinationsQuirk.kt`：额外的组合只给三类机型。三星 S7 的 1 号摄像头加一组 `(YUV, ANALYSIS) + (PRIV, PREVIEW) + (YUV, MAXIMUM)`；Pixel 6 到 9 系列、Galaxy S24 和 S25 系列加一组 `(PRIV, PREVIEW) + (PRIV, VGA) + (YUV, MAXIMUM)`，注释说这是 LEVEL_3 保证组合的一个子集；其它机型返回空 | `camera-camera2-1.7.0-sources.jar` 里 `compat/quirk/ExtraSupportedSurfaceCombinationsQuirk.kt` 第 35–140、183–198 行 |
| B15 | `SurfaceConfig.isSupported()`：「另一路的类型必须和这一路一致」「另一路的大小不能超出」；`SurfaceCombination.getOrderedSupportedSurfaceConfigList()`：路的数量必须和组合相等，注释写「保证组合的子集不保证被支持」 | `camera-core-1.7.0-sources.jar` 里 `impl/SurfaceConfig.kt` 第 171–195 行、`impl/SurfaceCombination.java` 第 94–137 行 |
| B16 | 按表找不到组合时会退到系统组合查询：先按表查，抛了 `IllegalArgumentException` 再带查询重试。可查询的组合：Android 15 起、查询版本不低于 VANILLA_ICE_CREAM 时，只有单路 PRIV 和「PRIV + JPEG/JPEG_R」；查询版本不低于 BAKLAVA（Android 16）时才加入 `(PRIV, S1080P) + (YUV, S1080P) + (PRIV, S1080P)` | `camera-camera2-1.7.0-sources.jar` 里 `adapter/SupportedSurfaceCombination.kt` 第 599–626 行、`adapter/GuaranteedConfigurationsUtil.kt` 第 964–1118 行 |

**C. Media3 1.11.1**（除注明外都在对应的 `-sources.jar` 里）

| 编号 | 事实 | 出处 |
| --- | --- | --- |
| C1 | `MediaItem.ClippingConfiguration`：`setStartPositionMs()`（默认 0）、`setEndPositionMs()`（默认到结尾）、`setStartsAtKeyFrame()`。`MediaItem.Builder.setClippingConfiguration()` 是稳定 API | `media3-common` 里 `common/MediaItem.java` 第 181–244、1842–2030 行 |
| C2 | `EditedMediaItem.Builder` 没有裁剪相关的 setter，类里用的是 `mediaItem.clippingConfiguration`。有 `setSpeed(SpeedProvider)`，`setSpeed(SpeedParameters)` 是 `@ExperimentalApi`。`setFlattenForSlowMotion()` 和裁剪互斥，同时用会抛参数异常 | `media3-transformer` 里 `EditedMediaItem.java` 第 140–284 行 |
| C3 | Transformer 的视频裁剪：起点之前的输入帧记为「只解码」，解码出来后不送下游；时间戳减去段起点 | `media3-transformer` 里 `ExoAssetLoaderVideoRenderer.java` 第 165–220 行 |
| C4 | Transformer 的音频裁剪：输入块时间戳减去段起点，早于 0 的整块丢掉 | `media3-transformer` 里 `ExoAssetLoaderAudioRenderer.java` 第 69–83 行 |
| C5 | `ExoPlayerAssetLoader.Factory` 默认用 `DefaultMediaSourceFactory`；上报的时长取 `window.durationUs`；变速和裁剪一起交给 `SpeedChangingMediaSource` | `media3-transformer` 里 `ExoPlayerAssetLoader.java` 第 84、244、362–373、435–449 行 |
| C6 | `DefaultMediaSourceFactory`：起点不是 0 或终点不是「到结尾」时包成 `ClippingMediaSource` | `media3-exoplayer` 里 `source/DefaultMediaSourceFactory.java` 第 652–658 行 |
| C7 | `ClippingMediaSource`：终点超过时长会被截到时长；窗口时长设成「终点 − 起点」；错误原因三种：时段数不对、不能定位到起点、起点超过终点 | `media3-exoplayer` 里 `source/ClippingMediaSource.java` 第 267–283、541–575 行 |
| C8 | `ClippingMediaPeriod.ClippingSampleStream.readData()`：读到时间戳大于等于终点的缓冲，就换成流结束标记；终点不是「到结尾」时给流加 `FLAG_STRICT_DURATION`。起点之前的样本靠「初始不连续」让渲染器只解码不输出 | `media3-exoplayer` 里 `source/ClippingMediaPeriod.java` 第 353–381、446–455、467–472 行 |
| C9 | 官方文档：裁剪的写法；「起点尽量对齐关键帧，否则要从之前的关键帧解码并丢弃，会有短暂延迟，在播放列表里切换或循环播放被裁剪的素材时也是」 | `https://developer.android.com/media/media3/transformer/transformations`、`https://developer.android.com/media/media3/exoplayer/media-items` |
| C10 | `TextureOverlay`：抽象方法 `getTextureId(long)`、`getTextureSize(long)`；`getOverlaySettings(long)` 默认返回空设置；另有 `getVertexTransformation(long)`、`configure(Size)`、`release()` | `media3-effect` 里 `effect/TextureOverlay.java` |
| C11 | `OverlaySettings`：背景锚点和叠加图锚点都是归一化设备坐标，-1 到 1，默认 (0, 0) 是中心；「(1, 1) 把叠加图的锚点移到右上角」；旋转逆时针为正，绕叠加图自己的中心；`getScale()` 的注释只写了「叠加图的缩放」 | `media3-common` 里 `common/OverlaySettings.java` |
| C12 | `OverlayMatrixProvider.getTransformationMatrix()` 的矩阵顺序：先按「叠加图尺寸 ÷ 背景尺寸」缩放，再做旋转和锚点，最后乘 `scale` | `media3-effect` 里 `effect/OverlayMatrixProvider.java` 第 62–194 行 |
| C13 | `OverlayEffect`：「按先进先出的顺序应用，列表里最后一个显示在最上面」；它只建一个 `OverlayShaderProgram` | `media3-effect` 里 `effect/OverlayEffect.java` |
| C14 | `OverlayShaderProgram`：一个着色器最多 15 个叠加层，加 1 个给视频，共 16 个采样器，超了抛 `IllegalArgumentException`；`drawFrame()` 每帧对每个叠加层调 2.6 节列的四个方法；HDR 输入时叠加层必须是 `BitmapOverlay` 或 `TextOverlay`，而且要 API 34 起 | `media3-effect` 里 `effect/OverlayShaderProgram.java` 第 51–53、74–85、118–171、202–226 行 |
| C15 | `BitmapOverlay`：抽象方法 `getBitmap(long)`；`createStaticBitmapOverlay(Bitmap)`；`getTextureId()` 发现位图对象或 `getGenerationId()` 变了就 `GlUtil.setTexture()` 重新上传；顶点变换里做了一次上下翻转 | `media3-effect` 里 `effect/BitmapOverlay.java` 第 65–172、180–187 行 |
| C16 | `GlUtil.setTexture(int, Bitmap)` 就是 `GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)` | `media3-common` 里 `common/util/GlUtil.java` 第 812–815 行 |
| C17 | `EditedMediaItemSequence`：「序列里的 `EditedMediaItem` 在时间上不重叠」；`Builder` 有 `addItems()`、`addGap()`、`setIsLooping()`；`withAudioAndVideoFrom()` 是现成的工厂方法 | `media3-transformer` 里 `EditedMediaItemSequence.java` 第 35–240 行 |
| C18 | `SpeedChangeEffect` 标了 `@Deprecated`，注释让改用 `EditedMediaItem.Builder#setSpeed(SpeedProvider)` | `media3-effect` 里 `effect/SpeedChangeEffect.java` 第 27–32 行 |
| C19 | `Player`：`setMediaItem()`、`replaceMediaItem(int, MediaItem)`、`setRepeatMode()`、`REPEAT_MODE_ONE`、`onMediaItemTransition()` 都是稳定 API | `media3-common` 里 `common/Player.java` 第 908、1425–1441、2332–2363、2452、2640 行 |
| C20 | `androidx.media3:media3-inspector-frame:1.11.1`：`FrameExtractor`（`@UnstableApi`），`getFrame(positionMs)` 返回 `ListenableFuture<Frame>`，`Frame` 有 `presentationTimeMs` 和 `bitmap`；有 `getThumbnail()`；可以挂效果，注释建议用 `Presentation.createForHeight(480)` 缩小；默认 `SeekParameters.DEFAULT`，等同 EXACT，注释说不需要精确就改 `CLOSEST_SYNC`；默认 `MediaCodecSelector.PREFER_SOFTWARE`；内部的 Handler 用主线程的 Looper，每次取帧是 `setVideoEffects` 加 `seekTo`；类注释说明部分输入会偏色 | `media3-inspector-frame-1.11.1-sources.jar` 里 `FrameExtractor.java`、`FrameExtractorInternal.java` |
| C21 | `androidx.media3.exoplayer.video.VideoSink`（`@UnstableApi`）：「消费解码后的视频帧和图像」；要实现 `initialize()`、`getInputSurface()`、`handleInputFrame()`、`setOutputSurfaceInfo()` 等一整套；通过 `MediaCodecVideoRenderer.Builder.setVideoSink()` 挂上 | `media3-exoplayer` 里 `video/VideoSink.java`、`video/MediaCodecVideoRenderer.java` 第 401 行 |
| C22 | `androidx.media3.ui.TimeBar`：`setPosition(long)`、`setDuration(long)`、`setBufferedPosition(long)`，`OnScrubListener` 的三个回调都只带一个 `position`；`DefaultTimeBar` 只有「scrubber」一个把手 | `media3-ui-1.11.1-sources.jar` 里 `androidx/media3/ui/TimeBar.java`、`DefaultTimeBar.java` |

**D. 框架取帧和像素拷贝**

| 编号 | 事实 | 出处 |
| --- | --- | --- |
| D1 | `MediaMetadataRetriever.getFrameAtTime(long, int)`：「不保证数据源在该位置正好有一帧，这时返回附近的一帧」；`OPTION_CLOSEST`「在没有同步帧的位置通常性能开销比其它选项大」；`getFrameAtTime(long)` 默认 `OPTION_CLOSEST_SYNC`；可能返回 null | SDK 源码 `android/media/MediaMetadataRetriever.java` 第 505–545、716 行 |
| D2 | `getScaledFrameAtTime(long, int, int, int)` API 27 起；`getFrameAtIndex()`、`getFramesAtIndex()`、`METADATA_KEY_VIDEO_FRAME_COUNT` API 28 起。后三个在本机 SDK 的 `api-versions.xml` 里是公开的，并用 javap 在 android-28 和 android-36 的 `android.jar` 上确认过 | `E:\androidsdk\platforms\android-36\data\api-versions.xml` |
| D3 | `getFramesAtIndex()`：「要取多个连续帧时，比 `getFrameAtIndex()` 更高效」；「取帧失败时返回的列表可能比请求的少」 | SDK 源码同 D1，第 840–870 行 |
| D4 | `PixelCopy`（API 24）：「源的内容会被缩放到正好填满位图」；回调在指定的 Handler 上执行；重载只收 `SurfaceView`、`Surface`、`Window`；错误码有超时、源还没数据、源无效、目标无效 | SDK 源码 `android/view/PixelCopy.java`；javap 核对重载 |

**E. 控件库**

| 编号 | 事实 | 出处 |
| --- | --- | --- |
| E1 | Maven Central 搜索：`a:RangeSeekBar` 0 条；`VideoTrimmer` 0 条；`rangeslider` 13 条，Android 相关只有 `kr.co.prnd:flexiblestep-rangeslider:1.0.0`（2021-11-09）；`trimmer video` 1 条，`life.knowledge4:k4l-video-trimmer:1.0`（2016-06-10） | `https://search.maven.org/solrsearch/select`，2026-12-22 |
| E2 | JitPack：`com.github.Jay-Goo.RangeSeekBar` 的构建记录里没有成功的；`a914-Gowtham.android-video-trimmer` 的构建信息是 404 | `https://jitpack.io/api/builds/...`，2026-12-22 |

**F. 工程**

| 编号 | 事实 | 出处 |
| --- | --- | --- |
| F1 | 工程清单只有 `CAMERA` 和 `RECORD_AUDIO` 两个权限 | `app/src/main/AndroidManifest.xml` |
| F2 | debug 构建合并进来的 AAR 共 71 个，含 CameraX 1.7.0 九个、Media3 1.11.1 十一个；没有 `com.google.mlkit`、`com.google.mediapipe`、`play-services-*`。本机 Gradle 缓存里也没有 `com.google.mlkit` 和 `com.google.mediapipe` | `app/build/outputs/logs/manifest-merger-debug-report.txt`；`~/.gradle/caches/modules-2` |
| F3 | `release` 没开 `isMinifyEnabled`；`defaultConfig` 没有设 `abiFilters`，也没有 `splits` | `app/build.gradle.kts` |
| F4 | 当前 debug 包是 13,500,494 字节，干净构建 | `docs/device-test-report.md` |

### 5.2 估计（没有实测，也没有官方数据）

| 编号 | 估计 | 依据 |
| --- | --- | --- |
| S1 | ML Kit 单帧 10–40 毫秒，480–720 像素宽，FAST 模式 | AAR 里的模型文件是 230 KB 和 610 KB 两个量级的小模型；参照 MediaPipe 同类模型的官方数据（A16），再加上图像格式转换。很粗 |
| S2 | `android.media.FaceDetector` 单帧 10–50 毫秒，320 像素宽 | 纯经验，没有依据可引 |
| S3 | 2.3 表里各种取帧办法的耗时 | 硬件解码 1080p 每秒几百帧；`getFrameAtTime` 每次调用都要先定位到前面的关键帧再解到目标（SDK 源码对 `OPTION_CLOSEST` 的描述，D1）。模型是推断的 |
| S4 | 跟随贴纸移动时，导出每帧多 5–12 毫秒 | 一张 1080p 的 ARGB 位图是 8.3 MB，每帧要清屏、重画、重新上传（C15、C16） |
| S5 | `PreviewView.getBitmap()` 每次读回 5–15 毫秒，在主线程 | 测试机整屏 1260×2800，一张位图约 14 MB |
| S6 | 录后补画的处理时间：15 秒的录像 10–20 秒 | 由 S3 和现有导出流程推出来 |
| S7 | 缩略图每张 20–60 毫秒 | 只解关键帧 |
| S8 | 轨迹数据大小：每秒 10 个点，每张脸 60 秒约 24 KB | 每个点 5 个数 |
| S9 | ML Kit 装到手机上的实际占用约 17 MB | A5 加上传递依赖里新进来的类库约 4.2 MB。类库按类文件的大小算，是上限 |
| S10 | 所有人日区间和代码行数 | 2.8、3.3、3.7 节的拆分。按「熟悉工程的人、含验证」估，不含需求变更 |
| S11 | 预览取帧的检测结果比画面晚 100–250 毫秒 | 读回（S5）加检测（S1）加平滑 |

### 5.3 没查到，或者要真机验证

| 编号 | 内容 |
| --- | --- |
| U1 | ML Kit 的官方单帧耗时。没找到 |
| U2 | 没有 Google 服务的手机上 ML Kit bundled 能不能用、多快。文档只说了模型是静态链接的（A3），没有明说。要真机验证 |
| U3 | 摘掉 `INTERNET` 权限后 ML Kit 能不能正常初始化。要真机验证 |
| U4 | 这台 vivo 上预览 + 录制 + `ImageAnalysis` 确实绑不上。按源码推断是绑不上（B3、B4、B14–B16），试绑一次就能确认 |
| U5 | 60 秒视频离线扫描的实际耗时；`getFramesAtIndex()` 和「解码到 ImageReader」在这台手机上是否可用。要真机验证 |
| U6 | Transformer 裁剪的端点表现（帧精确、音频端点）。源码支持这个结论，没跑过 |
| U7 | 导出回调里 `presentationTimeUs` 的时间基准。源码支持，没跑过 |
| U8 | 导出时逐帧重画的实际速度。要真机验证 |
| U9 | `BitmapOverlay` 路径里锚点和旋转的正负号，只在以后改用「每张贴纸一个叠加层」时才用得上。源码支持推导，没跑过 |
| U10 | `FrameTransform.ROTATION_SIGN` 的方向，AGENTS.md 已记录没验证；解出来的帧是否已转正 |
| U11 | MediaPipe 模型文件的许可证（模型卡没取到）；Google APIs Terms of Service 全文 |
| U12 | `PixelCopy` 怎么拿到 `PreviewView` 里面的 Surface |
| U13 | LiteRT 运行时单独使用的依赖、体积、许可证，没有展开调研 |
| U14 | 国内法规对人脸「检测」（不是识别）的要求。不是技术问题，要法务确认 |

---

## 附：调研产物

下载的源码包、AAR、POM、模型文件都在工程外：

`C:\Users\NINGMEI\AppData\Roaming\orca\chat-scratch\e2f8e64bb79bcb5298d9b9a464350535\research\`

- `dl\` 下按产物分目录；`dl\deps-mlkit\`、`dl\deps-mediapipe\` 是递归解析出来的依赖树。
- `scripts\` 是读压缩包和解析依赖用的脚本，不依赖工程。
- 工程里只新增了这一个文件。
