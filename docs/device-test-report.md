# blockFace 真机测试报告

## 0. 准备阶段（2026-12-22 08:30–08:38，未完成，手机已断开）

状态：只完成了素材合成。素材没有成功推到手机，应用一项都没测。手机在 08:38 左右断开，按协调者要求停止，没有再碰手机。

### 已做的

- 设备：vivo V2458A，Android 15（API 35），arm64，1260×2800 @560dpi（也就是 360×800dp）。准备期间一直处于锁屏。
- 素材都在测试目录，由 `gen.sh` 生成，全部是人工合成的：
  - `1_landscape_1080p.mp4`：1920×1080，6 秒，声音 440Hz
  - `2_portrait_rot90.mp4`：横向编码 1920×1080 加 90° 旋转元数据，显示成 1080×1920，6 秒，声音 660Hz
  - `3_landscape_4k.mp4`：3840×2160，4 秒，声音 880Hz
  - `sticker_f_arrow.png`：白底，字母 F、朝上的红箭头、TOP 字样
  - 每段都有 TOP / BOTTOM / LEFT / RIGHT 方向标记、四个不同颜色的角块、一个移动的红方块和时间码。抽帧 `frame_*.png` 核对过，方向标记是正的。
- 在手机上执行过的操作：
  - 只读查询：型号、分辨率、锁屏状态、设置值、应用是否已装。
  - `svc power stayon usb`：执行过，成功。原值 `0`，执行后读到 `2`，**没有恢复**。
  - 建目录 `/sdcard/Download/blockface_test/`：**失败**，目录不存在。
  - 推送 4 个文件：2 个显示「推送成功」但目标路径是错的，2 个失败，见下面「出的问题」。
  - 4 条 `MEDIA_SCANNER_SCAN_FILE` 广播：URI 也是错的，等于没做。
  - 事后找残留：按文件名、按文件大小在手机上搜过，都没有找到；按修改时间搜索没跑完就断开了。查找时列出过 `/sdcard/Download` 最新 8 个条目的文件名，没有打开任何文件。

### 出的问题

1. **Git Bash 的路径转换**。以 `/` 开头的参数会被改成本机路径，`/sdcard/Download/blockface_test/` 变成了 `F:/apps/Git/sdcard/Download/blockface_test/`，所以建目录失败，推送和广播的目标都不对。
   - 推送结果：`1_landscape_1080p.mp4`、`2_portrait_rot90.mp4` 显示 `1 file pushed`；`3_landscape_4k.mp4`、`sticker_f_arrow.png` 报 `secure_mkdirs() failed`。
   - 前两个文件实际落在哪里**没有查清楚**。以 shell 用户按名字和大小搜过可访问的存储，都没找到。
   - 以后所有带手机路径的 adb 命令都要加 `MSYS_NO_PATHCONV=1`，或者在 PowerShell 里执行。
2. **竖拍素材第一次生成时倒了 180°**。原因是把竖屏画面转成横向时用错了方向（`transpose=2`），已改成 `transpose=1` 并重新核对。这是测试素材的问题，和应用无关。

### 没来得及做的清理（手机重新连上后）

- 恢复常亮：`adb shell settings put global stay_on_while_plugged_in 0`，然后读一下确认是 `0`。
- 确认那两个文件没有留在手机上：按名字搜 `1_landscape_1080p.mp4`、`2_portrait_rot90.mp4`，找到就删。
- 测试素材还没推到 `/sdcard/Download/blockface_test/`，下次要重推，并补发扫描广播。

### 应用测试

一项都没做。没有发现应用的问题，也没有改工程里的任何代码。

### APK

写这一节时手机上的 APK 和当前代码一致：我没有重新出过包，`app-debug.apk` 是 03:20 干净构建的那一份（13,500,494 字节），之后工程没有改动。（之后因为第 1 节的问题重新出了包，见下。）

### 留给下次的提醒

- 双指缩放和旋转用 adb 不好模拟，要留给龙哥手动验证。
- 成片和测试素材按约定留着不删，在报告里列出手机上的路径。

## 1. 真机问题：点「相机录制」应用直接退出（2026-12-22，按代码排查）

龙哥在 vivo V2458A（Android 15）上装了 03:20 的那份 APK，手动试的结果：导入正常，导出可以导出，点「相机录制」应用直接退出。不确定是点首页的「相机录制」入口时退的，还是进了相机页之后点「开始录制」时退的，两条路径都查了。

手机没连上，等了之后协调者通知不用等了，所以**没有崩溃日志**。下面把「确定的」和「推断的」分开写。

> **更正（2026-12-22 深夜）：这一节的结论被后面的真机测试推翻了，以第 3 节为准。**
> 真正的根因是 `LayoutStore.load()` 没有处理文件不存在时抛的 `FileNotFoundException`，第一次进相机页必现，和 Android 版本无关。
> 下面 1.2 里分析的「GL 线程上的未捕获异常」只是理论上会崩的路径，在真机（vivo V2232A / Android 14）上实时效果一直工作正常，没有触发过。
> 1.3 的表里把「`CameraViewModel` 的初始化」判成「没找到」，是因为我凭印象以为 `AtomicFile.readFully()` 在文件不存在时返回空内容，并没有对照源码或真机验证，这个判断是错的。

### 1.1 崩溃日志

没有。下次连上手机要先取，见 1.5。

### 1.2 根因和改动

**根因没有被证实。** 按源码排查，找到一条确定会让应用退出、而且之前的代码完全兜不住的路径，它和「一进相机页就退出」的现象吻合：

**实时效果的 GL 线程上，任何异常都会直接让进程退出。**

证据（都来自 CameraX 1.7.0 的源码）：

- `camera-effects` 整个源码里**一处 try/catch 都没有**。`GlRenderer.init()` 在 GL 初始化失败时把 `IllegalStateException` / `IllegalArgumentException` 重新抛出去；每帧的流程是 `onFrameAvailable` → 调应用的绘制回调 → GL 渲染，全都没有兜底，GL 出错就直接抛。
- 这些代码都跑在传给 `OverlayEffect` 的那条线程上，也就是我自己建的 `HandlerThread`。它上面没有未捕获异常处理器，所以异常直接让进程退出。我原来那些 try/catch 全在主线程上，碰不到这条线程。
- 传给 `OverlayEffect` 的 `errorListener` 实际上没用：CameraX core 的包装层 `SurfaceProcessorWithExecutor` 只接 `ProcessingException` 一种，其余异常不会被转发。阶段 2 的报告里写「效果报错会回退」是不准确的，以这里为准。
- 没有贴纸时我的绘制回调每帧也在锁画布、清屏，所以**一进相机页、授完权限，这条线程就开始每帧工作**，不需要用户加贴纸或者开始录制。

没有证据的部分：**具体是哪个异常**（GL 初始化失败、EGL 错误、`lockCanvas` 出错、还是别的），没有堆栈就无法确定。

改动（设计不变，效果仍然只作用于录制流）：

1. **GL 线程装未捕获异常处理器**（`CameraViewModel.glHandler()`）。出异常就记下完整堆栈，回到主线程做回退：关掉效果，重新绑定成不带效果的分组，走录后补画。我的绘制回调自己也接住异常，出错就触发回退，这一帧照常渲染出去。
2. **跨进程的保险**。绑定效果和开始带效果录制之前，先往 SharedPreferences `camera` 里落下 `live_effect_running`；效果连续出了 10 帧、录制收尾、或效果被正常关闭时清掉。进程在它清掉之前没了（原生崩溃，或者在别的线程上崩了，上面那条兜底接不住），下次启动读到它就直接走录后补画。回退状态 `live_effect_broken` 会存下来，以后进相机页也不再试实时效果。
3. **绑定幂等**。已经是想要的状态（同一个页面生命周期、同一个摄像头、带不带效果一致、用例还绑着）就跳过，少一次「关相机再开」。切换摄像头仍然强制重绑。
4. **没贴纸时不碰效果的画布**。省掉每帧锁画布和清屏，也少一个出错点。贴纸从有变成没有的那一帧还会再画一次空白的，不然会拖影。
5. **`startRecording()` 和录制结束的回调整体兜住**。之前 `prepareRecording`、`withAudioEnabled` 在 try/catch 外面；按源码它们在当前输入下不会抛，但没兜住。现在出异常只提示「录制失败」，不让页面退出。
6. **补日志，并加了崩溃日志文件**。`BlockFaceApp` 给所有线程装了默认的未捕获异常处理器：先把堆栈写进 `files/crash.log`，再交给系统照常处理（进程还是会退出）。崩溃时没连 adb 也能事后把堆栈拉回来。相机页关键位置都加了日志，见 1.5。
7. GL 线程改成 ViewModel 存活期间只有一条，不跟着效果重建；页面销毁后延迟 3 秒再退。

涉及文件：`ui/camera/CameraViewModel.kt`、`ui/camera/CameraFragment.kt`、`BlockFaceApp.kt`、`AGENTS.md`。

### 1.3 其它排查过的点

| 排查点 | 结论 | 依据 |
| --- | --- | --- |
| 首页到相机页的导航 | 没找到会抛异常的点 | 和编辑页同一个写法（`replace` + `addToBackStack`）；`CameraFragment` 有无参构造函数，Fragment 重建时能用 |
| `fragment_camera.xml` 的加载 | 没找到 | 用到的 `PreviewView`、`FrameBox`、`StickerLayerView`、`ProcessingOverlay` 都在 APK 的 dex 里；覆盖层的控件 id 齐全（编辑页用的是同一份布局，编辑页正常） |
| `CameraViewModel` 的初始化 | 没找到 | `Preview.Builder`、`Recorder.Builder`、`VideoCapture.Builder` 的 `build()` 只是建对象，不做设备相关的事，1.7.0 源码里构造函数的校验只在指定了 MIME 类型时才会抛；`ProcessCameraProvider.getInstance` 的失败走 future，已经被 `runCatching` 接住 |
| 权限申请 | 没找到 | `RequestMultiplePermissions` 在 Fragment 构造时注册，回调在页面 STARTED 之后才送达；这次顺手把回调里取 View 改成了可空的写法 |
| 绑定相机：同步抛出的异常 | 接得住 | `bindToLifecycle` 在调用线程上同步执行，抛的是 `IllegalArgumentException` / `IllegalStateException` / `CameraException`，之前就在 try/catch 里；这次把 `bind()` 整个函数都包进去了 |
| 绑定相机：异步抛出的异常 | **接不住**（GL 线程上的现在接住了） | CameraX 自己线程上的异常应用代码碰不到；跑在我的 GL 线程上的，现在由未捕获异常处理器接住 |
| `OverlayEffect` 的创建 | 接得住 | 构造函数很轻，只是建 `SurfaceProcessorImpl` 并把 GL 初始化投递到线程上；创建时的同步异常在 try/catch 里，异步的 GL 初始化失败现在由线程的处理器兜底 |
| 绘制回调 | 之前没兜住，现在兜住了 | 跑在 GL 线程上；现在自己 try/catch |
| 开始录制：`prepareRecording`、`withAudioEnabled`、`start` | 按源码不会抛，但之前没兜住，现在兜住了 | `withAudioEnabled()` 会抛的两种情况是：没有录音权限（调用前已经判断过）、`Recorder` 不支持音频（`AudioSpec` 默认声道数是「未指定」，库内部没有任何地方把它设成「无」，所以不会成立）；`start()` 抛的「已有录制在进行」之前就在 try/catch 里 |
| `getResolutionInfo()`、`UseCaseGroup.Builder.build()`、`MediaStoreOutputOptions` | 不会抛 | 源码：没绑定返回 null；`build()` 只校验用例非空和效果目标不冲突；`MediaStoreOutputOptions.Builder` 不做限制性校验 |
| 退出 GL 线程太早，CameraX 投任务时抛 `RejectedExecutionException` | **排除**（我先前的推断是错的） | 1.7.0 的 `HandlerScheduledExecutorService.schedule()` 在投递失败时只返回一个失败的 future，不抛异常 |
| 效果 `close()` 之后 CameraX 的回调碰到已释放的 GL | 不会 | `SurfaceProcessorImpl` 的各个回调都有 `mIsReleased` 或空值保护，所以多条效果可以先后共用一条 GL 线程 |
| 依赖在运行期是否齐全 | **排除** | 解包最终 APK：相机页直接用到的类、`camera-effects` 的全部 28 个类、Guava、Media3 都在 dex 里；APK 里只有两个 native 库（`libimage_processing_util_jni.so`、`libsurface_util_jni.so`），都是 `camera-core` 1.7.0 自带的，arm64-v8a 的都在 |
| 依赖版本错配 | **排除** | Gradle 的实际解析结果：六个 CameraX artifact 都是 1.7.0，Guava 33.3.1-android、core 1.16.0、annotation 1.10.0、lifecycle 2.10.0，都是各依赖里要求的最高版本，没有降级 |
| Android 15、targetSdk 35 的强制 edge-to-edge | 不会导致退出 | 首页和编辑页在同一套设置下正常，相机页用的是同一个 Activity |
| Android 15、targetSdk 35 的后台限制 | 不会导致「一点就退出」 | 只影响切到后台之后的行为；v1 没有前台服务，录制中切后台预计会中断，这一条没有验证 |
| 前置镜像的 `setMirrorMode` | 不会抛 | 源码文档里没有会抛异常的约束 |

### 1.4 验证

| 命令（Git Bash，带 `JAVA_HOME=D:/android_install/jdk-21.0.2`） | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过，Kotlin 0 错误 0 警告 |
| `./gradlew :app:testDebugUnitTest` | 通过，36 个测试全过 |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:lintDebug` | 通过，0 错误 34 警告 |

- 最终包用干净构建：`./gradlew :app:clean :app:assembleDebug` → `D:\myApps\blockFace\app\build\outputs\apk\debug\app-debug.apk`，**13,500,494 字节（约 12.9 MB）**，SHA-256 `4b1cba6ab2b4a7240da18b5532a494980b214521811e0c6cade18057ade30f3c`。
- 字节数和前几版一样，已解包确认 dex 里有新代码（`overlay thread crashed`、`live_effect_running`、`crash.log` 等字符串都在）。装到手机上后可以用校验值核对是不是这一份。
- 警告比上一次（30 条）多的 4 条是「有新版本可用」和 KTX 写法建议；「有新版本可用」那类要联网查，条数会浮动（中间有一次运行是 27 条）。没有和崩溃相关的警告。
- **这些修复都没有在设备上运行过。** 单测只覆盖纯逻辑，这次改的是线程和生命周期，没有新增单测。

### 1.5 下次连上手机要先确认什么

先做第 0 节留下的清理：`adb shell settings put global stay_on_while_plugged_in 0`（原值是 0，现在是 2）。在 Git Bash 里执行带手机路径的命令要加 `MSYS_NO_PATHCONV=1`。

**装新包之前**，旧的那次崩溃可能还留在手机的 crash 缓冲区里（重启过就没有了）：

1. `adb logcat -d -b crash > 测试目录/old-crash.txt`。有 `FATAL EXCEPTION` 或 `Fatal signal` 的话，整段发给我：这能直接确定根因。
2. 旧包没有崩溃日志文件，所以只有这一处能拿到旧崩溃的堆栈。

**装新包之后**（先点一次「相机录制」把权限给了，再按场景试）：

1. `adb shell run-as com.blockface.app cat files/crash.log`：有内容就是新包上的崩溃堆栈。注意原生崩溃（`Fatal signal`）不会经过这里，那种只能看 `adb logcat -b crash`。
2. `adb logcat -s BLOCK_FACE`，进相机页应该依次出现：
   - `camera fragment attached` → `camera fragment view created` → `camera page created: fallback=false` → `camera provider ready` → `permission result: {…}`
   - `bind: front=false, withEffect=true` → `bound: front=false, liveEffect=true, fallback=false` → `first frame: …` → `live effect is running`
3. 如果日志停在某一行之后就没有了，把从 `camera fragment attached` 开始的完整日志发给我。出现 `overlay thread crashed`、`draw overlay failed`、`bind with effect failed` 都会回退到录后补画，应用不应该退出，日志里带着完整的堆栈；出现 `bind camera failed` 是相机完全绑不上，页面会提示「无法启动相机」。
4. `adb shell run-as com.blockface.app cat shared_prefs/camera.xml`：有 `live_effect_broken` 说明实时效果在这台机器上被判定为不可用，相机页会一直走录后补画。
5. 回退之后录一段，确认成片里有贴纸，有声音，位置和预览一致。

**哪些是确定的，哪些是推断的**

- 确定：GL 线程上的异常之前完全没人兜，会让进程退出；现在这条线程上的异常会触发回退而不是退出；绑定、开始录制、录制收尾时抛的异常现在都接得住。
- 推断：龙哥遇到的退出就是这条路径。如果实际上不是（比如是 CameraX 自己线程上的异常，或者原生崩溃），新包的表现会是：**第一次仍然退出一次，第二次进相机页开始走录后补画**，之后不再退出。
- 没把握：实时效果在这台手机上到底能不能用。如果它确实用不了，这台机器会一直走录后补画，录完要等一下处理。想让龙哥马上有一个肯定能用的相机页，可以把 `CameraViewModel.DEBUG_FORCE_FALLBACK` 改成 `true` 出一个包，那是一行开关；这次按「不为了绕开问题改设计」的要求没有这样做。

真机测试的三段（冒烟、导出、相机）都还没有做，第 0 节列的步骤和检查项不变。

## 2. 真机测试（vivo V2232A / Android 14，2026-12-22 22:49–23:05）

龙哥晚上连上的是**另一台手机**：vivo V2232A，Android 14（API 34），arm64，1080×2400 @480dpi。上午出问题的 V2458A（Android 15）这次没有连上，所以「点相机录制就退出」在这台机器上没有复现的机会。

装的包是带第 1 节修复的版本。测试中修了一个问题后重装，最终包见 2.5。测试中途手机从 adb 上掉线，后面的项目没有做完。截图都在测试目录里，文件名见各表。

### 2.1 冒烟：通过，修了 1 个问题

| 检查项 | 结果 | 截图 |
| --- | --- | --- |
| 启动不崩，首页正常，系统栏没有挡住按钮 | 通过 | `s1-01-home.png` |
| 导入横拍视频，自动播放，进度条在走 | 通过。连拍 12 张截图，画面里的时间码从 0.07 秒走到 4.97 秒，和真实时间一致，时间文本每秒更新 | `s1-06-burst-timeline.png` |
| 横拍画面方向正确，没有黑边 | 通过。TOP / LEFT 在正确的边上，四个角块位置对，画面铺满屏幕宽度 | `s1-03-editor-a.png` |
| 加内置贴纸 | 通过。居中、宽度占画面 30%，选中框和删除钮正常 | `s1-08-smile-added.png` |
| 单指拖动 | 通过。贴纸跟到目标位置，超出画面的部分被画面边界裁掉 | `s1-09-smile-dragged.png` |
| 删除 | 通过。点空白处取消选中，点贴纸重新选中，点删除钮删除 | `s1-10-12-deselect-select-delete.png` |
| 从相册选图 | 通过。字母 F 没有镜像，箭头朝上 | `s1-14-custom-sticker.png`、`s1-22-frame.png` |
| 返回再导入竖拍视频 | 通过。画面是竖的、9:16，方向正确，没有拉扁，没有黑边 | `s1-17-portrait-editor.png` |
| 旋转屏幕（手机方向）后播放不中断，贴纸还在 | **没测**：需要真的转动手机，自动化做不了 | — |
| 双指缩放、旋转 | **没测**，留给龙哥手动验证 | — |

### 2.2 修复的问题：切到后台再回来，画面变成全黑

- **现象**：视频暂停或播完时，应用切到后台再回来（去相册选图，或者按 HOME 再回来），画面框里是全黑的，贴纸还在；按一下播放才恢复。用户看不到视频，就没法摆贴纸。
- **根因**：`PlayerView` 默认用 `SurfaceView`。应用切到后台时表面会被销毁，播放器在暂停或播完的状态下不会往新表面上重绘。
- **修复**：`fragment_editor.xml` 里给 `PlayerView` 加了 `app:surface_type="texture_view"`（查过 Media3 1.11.1 的源码，属性名和取值是对的）。`TextureView` 在这个过程中不销毁，最后一帧会保留。
- **复测**：按 HOME 再回来、去相册选图再回来，画面都在（`s1-20-21-frame-compare.png`、`s1-22-frame.png`）。
- **没重测的**：换成 `TextureView` 之后，竖拍视频和「正在播放时切后台」这两种情况没有再测。

### 2.3 导出：横拍导出成功，成片内容没来得及核对

- 贴纸：F 贴纸在画面里，笑脸被拖到右下角、有一部分在画面外。
- 日志：`export start: input=1920x1080, frame=1920x1080, bitmap=1920x1080`，`export done: 1920x1080, frames=180`。frame 和 bitmap 相同，都是偶数；180 帧等于 6 秒 × 30 帧。
- 耗时约 1.3 秒。界面显示「已保存到 Movies/blockFace/blockFace_20261222_230422.mp4」，带「打开」和「关闭」（`s2-02-03-export-overlay.png`）。
- 手机上确实有成品：`/sdcard/Movies/blockFace/blockFace_20261222_230422.mp4`，815378 字节。
- **没做完**：把成片拉回本机的途中，手机从 adb 上掉线了，只收到 131072 字节。所以成片的画面、贴纸位置、声音都没有核对。
- **没测**：竖拍导出、4K 导出、导出中途取消、旋转过的贴纸的导出。「打开」按钮也没有点。
- 6 秒的视频 1.3 秒就导完了，来不及点取消；取消测试要换一段长一些的视频。

### 2.4 相机：没测

这台是 Android 14，`mirrorX` 预计是 false。相机页、实时效果、录后补画、回退路径、拒绝权限都没有测。第 1 节的修复在这台机器上也没有得到验证。

### 2.5 验证和包

| 命令（Git Bash，带 `JAVA_HOME=D:/android_install/jdk-21.0.2`） | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过 |
| `./gradlew :app:testDebugUnitTest` | 通过，36 个测试全过 |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:lintDebug` | 通过，0 错误 |

- 最终包用干净构建：`D:\myApps\blockFace\app\build\outputs\apk\debug\app-debug.apk`，**13,500,514 字节（约 12.9 MB）**，SHA-256 `f2848572ad3691a1f9839b80fb8ec3d09ce653b7f5a2e725b5ba1b7f2dc562b6`。
- 手机上现在装的是同一次改动的增量构建包，代码和这个干净构建的包相同。

### 2.6 测试素材的一处更正

第一版测试贴纸的白底其实是透明的（ffmpeg 的 `drawbox` 不改 alpha 通道），图片查看器用白背景显示，所以看不出来。应用导入和显示都是对的，是素材的问题。`gen.sh` 已改成直接用不透明的白色做底，新贴纸 `sticker_f_arrow.png` 已重新生成并推到手机上。

### 2.7 手机上留下的东西

- 这一台（V2232A）：
  - `/sdcard/Download/blockface_test/`：四个测试素材。
  - `/sdcard/Movies/blockFace/`：一个成片 `blockFace_20261222_230422.mp4`。
  - 应用已安装（`com.blockface.app`），并已授予它对测试视频和测试贴纸的访问权限。相机和麦克风权限还没有申请过。
  - `stay_on_while_plugged_in` 在这台手机上原本就是 2，不是这次设的，没有动。
- 测试中有一次点错了位置，打开了系统文件选择器的「预览」，它跳进了 vivo 自带的视频播放器，放的是 6 秒的测试视频。没有同意它的隐私确认，已经退出。
- 另一台（V2458A）：`stay_on_while_plugged_in` 还是 2，需要恢复成 0。

### 2.8 下次接着做

1. 确认 adb 里能看到设备，手机没有锁屏。
2. 导出：先拉回横拍成片核对画面、贴纸位置、声音；再做竖拍导出、4K 导出、导出中途取消（用长一点的视频）、「打开」按钮。
3. 相机：进相机页同意权限，看 logcat 里 `bound:` 和 `first frame:` 两行；后置录 3 秒；切前置再录 3 秒；把 `CameraViewModel.DEBUG_FORCE_FALLBACK` 改成 true 测回退路径；撤掉权限测拒绝权限的引导。
4. 留给龙哥手动：旋转屏幕后播放是否连续、贴纸是否还在；双指缩放和旋转的手感。
5. 上午那台 V2458A：先恢复 `stay_on_while_plugged_in`，再装这个新包，看「相机录制」还退不退出，取 `files/crash.log` 和 BLOCK_FACE 日志。

## 3. 真机测试续（vivo V2232A / Android 14，2026-12-22 23:11 – 23:59）

龙哥重新插线后接着测，期间龙哥声明不动手机，由我操作。**测到了「点相机录制就退出」的真正原因并修掉，另外修了两个真机上才看得出的问题。** 截图都在测试目录。

### 3.1 真正的崩溃原因（已修复）

装上带第 1 节修复的包后点「相机录制」，**在这台 Android 14 的手机上同样必现**，抓到了完整堆栈（`s3-crash-camera-first-entry.txt`）：

```
java.lang.RuntimeException: Cannot create an instance of class com.blockface.app.ui.camera.CameraViewModel
  at androidx.lifecycle.ViewModelProvider$AndroidViewModelFactory.create(...)
  at com.blockface.app.ui.camera.CameraFragment.getViewModel(CameraFragment.kt:40)
  at com.blockface.app.ui.camera.CameraFragment.onViewCreated(CameraFragment.kt:76)
Caused by: java.io.FileNotFoundException: /data/user/0/com.blockface.app/files/camera_layout.json: open failed: ENOENT (No such file or directory)
  at android.util.AtomicFile.openRead(AtomicFile.java:260)
  at android.util.AtomicFile.readFully(AtomicFile.java:291)
  at com.blockface.app.data.LayoutStore.load(LayoutStore.kt:18)
  at com.blockface.app.ui.camera.CameraViewModel.<init>(CameraViewModel.kt:208)
```

- **根因**：第一次进相机页时 `camera_layout.json` 还不存在，`AtomicFile.readFully()` 抛 `FileNotFoundException`，`LayoutStore.load()` 没有处理，ViewModel 构造失败，应用退出。文件只有在贴纸变化后才会写出来，而用户根本进不了页面，所以每次都崩。和 Android 版本无关。
- **我的错误**：阶段 2 的报告和 `AGENTS.md` 里，我把「`readFully()` 文件不存在时返回空内容」写成了「已核实」，实际是凭印象写的，没有对照源码验证。第 1 节的排查因此把「ViewModel 初始化」排除掉了，花时间去修一条理论上会崩、真机上并没有触发的路径（GL 线程未捕获异常）。那条兜底保留着，没有坏处，但它不是这个崩溃的原因。
- **修复**：`LayoutStore.load()` 接住 `IOException`，回到空布局（`data/LayoutStore.kt`）。
- **复测**：装上修复后的包，进相机页不再退出。

### 3.2 相机预览是屏幕中间一条横带（已修复）

- **现象**：进了相机页之后，预览是屏幕中间一条横向的宽带，上下都是黑的（`s3-03-camera-preview-small.png`）；录出来的视频也是横的 1080×608。
- **日志**：`preview: 1920x1080, cropRect=Rect(656, 0 - 1264, 1080), rotation=90, upright=1080x608`。
- **根因**：ViewPort 写的是 16:9 加 `ROTATION_0`。查 CameraX 1.7.0 源码里 `PreviewView.getViewPort()` 的构造方式：ViewPort 的宽高比是「屏幕上看到的」宽比高，旋转量是屏幕的旋转量。竖屏手机上应该是 9:16；16:9 的意思成了「竖向画面中间的一条横向宽带」。这是我在阶段 2 的设计错误。
- **修复**：改用 `previewView.viewPort`，它没布局好时按 9:16 占位（`ui/camera/CameraViewModel.kt`）。
- **复测**：`preview: 1920x1080, cropRect=Rect(0, 0 - 1920, 1080), rotation=90, upright=1080x1920`，预览变成竖向满屏（`s3-05-small.png`）。

### 3.3 导出

| 检查项 | 结果 |
| --- | --- |
| 横拍导出 | 通过。`export start: input=1920x1080, frame=1920x1080, bitmap=1920x1080`，`export done: 1920x1080, frames=180`。成片最后一帧和编辑页对比：F 贴纸和笑脸（贴边、一部分在画面外）的中心差都不超过 0.0006（占画面宽高的比例，约 1 像素以内）；大小差不超过 0.0012 |
| 竖拍导出 | 通过。`input=1080x1920, frame=1080x1920, bitmap=1080x1920`，输出是横向编码 1920x1080 加 90° 旋转元数据。转正后的最后一帧和编辑页一致：F 和笑脸的中心差不超过 0.0005。**校准 A 在这台机器上确认：贴纸画在转正后的帧上**（`s2-export-portrait-compare.png` 右图是未旋转的原始帧，贴纸跟着画面一起转） |
| 4K 导出 | 通过。`input=3840x2160, frame=1920x1080, bitmap=1920x1080`，`export done: 1920x1080, frames=120`。贴纸位置差不超过 0.0005 |
| 长视频导出（60 秒） | 通过。1800 帧，约 8 秒导完，成片 7.7 MB |
| frame 和 bitmap 相同、都是偶数 | 四次导出都满足 |
| 声音 | 四种成片的音量和原片完全一样（均值 −21.1 dB） |
| 导出中途取消 | 通过。60 秒视频导出 3 秒后点取消：日志只有 `export start`、没有 `export done`，相册里没有多出文件，`cache/export/` 是空的（`s2-36-progress-learn-small.png`、`s2-37-after-cancel-small.png`） |
| 「打开」按钮 | 通过。弹出系统的应用选择面板，里面有成片预览和「视频播放器」等选项。没有真的打开播放器 |
| 导出后临时目录 | 每次导出后 `cache/export/` 都是空的 |
| 旋转过的贴纸 | **没测**。双指旋转自动化做不了，需要预设布局的临时代码，这次没做，留给龙哥手动验证 |

手机上的导出成片（`/sdcard/Movies/blockFace/`）：
`blockFace_20261222_230422.mp4`（横拍）、`…_231507.mp4`（竖拍）、`…_232100.mp4`（4K）、`…_232414.mp4`、`…_232532.mp4`、`…_232631.mp4`（60 秒，三次完整导出）。

### 3.4 相机

这台是 Android 14，实时效果在这台机器上能正常工作，没有触发回退。

| 检查项 | 结果 |
| --- | --- |
| 进相机页、同意权限 | 通过。日志原样：`camera page created: fallback=false, api=34` → `camera provider ready` → `permission result: {android.permission.CAMERA=true, android.permission.RECORD_AUDIO=true}` → `bind: front=false, withEffect=true, viewPort=1063/1891, rotation=0` → `mirrorX=false (api=34, front=false)` → `bound: front=false, liveEffect=true, fallback=false, api=34` → `preview: 1920x1080, cropRect=Rect(0, 0 - 1920, 1080), rotation=90, upright=1080x1920` |
| 第一帧（后置） | `first frame: cropRect=Rect(0, 0 - 1920, 1080), rotationDegrees=90, size=1920x1080, isMirroring=false` |
| 后置录 3 秒 | 通过。`record start: live=true` → `live effect is running` → `recorded: 1920x1080, cropRect=Rect(0, 0 - 1920, 1080), rotation=90` → `saved`。成片 1080×1920、没有旋转元数据、AAC 立体声。成片里的笑脸和遮挡条位置、方向和预览一致（`s3-rear-preview-vs-recorded.png`）。后置对着桌面，画面是黑的 |
| 切前置 | 通过。`bind: front=true, withEffect=true` → `mirrorX=false (api=34, front=true)` → `bound: front=true, liveEffect=true` → `preview: … rotation=270` |
| 第一帧（前置） | `first frame: cropRect=Rect(0, 0 - 1920, 1080), rotationDegrees=270, size=1920x1080, isMirroring=false` |
| 前置录 3 秒 | 通过。成片 1080×1920，和预览逐项一致：场景方向相同，没有镜像，贴纸位置方向都对（`s3-front-preview-vs-recorded.png`） |
| `mirrorX` | 这台是 Android 14（≥ 33），取值 false，预览不镜像，成片也不镜像。**Android 12L 及以下前置预览镜像、贴纸层跟着翻转的分支在这台机器上测不了** |
| `ROTATION_SIGN` | 后置 90°、前置 270° 成片里贴纸都是正的，默认值 -1 是对的 |
| 贴纸布局持久化 | 通过。龙哥手动加的笑脸和遮挡条，重装应用后还在 |
| 连续录制 | 通过。今晚连续录了六段（后置、前置、回退、无声）外加一段中途取消，每段都存进了相册，没有崩 |
| 回退路径（录后补画） | 通过。`DEBUG_FORCE_FALLBACK` 改成 true 出包装上：`camera page created: fallback=true`，`bind: … withEffect=false`，`bound: … liveEffect=false, fallback=true`。录一段，停止后出现「正在处理录制的视频…」覆盖层（有进度和取消，`s3-23-processing-small.png`）。日志：`record start: live=false, file=/data/user/0/com.blockface.app/cache/record/blockFace_20261222_234809.mp4` → `recorded` → `export start: input=1080x1920, frame=1080x1920, bitmap=1080x1920` → `export done: 1920x1080, frames=143` → `saved`。成片是竖屏画面，贴纸位置和预览一致（`s3-fallback-preview-vs-recorded.png`）。`cache/record/` 和 `cache/export/` 事后都是空的 |
| 回退路径：处理中途取消 | 通过。录 8 秒，停止后立刻点取消：只有 `export start`、没有 `export done`，相册没有多出文件，两个临时目录都是空的。测完已把开关改回 false 并重新出包 |
| 拒绝相机权限 | 通过。两项权限都点「禁止」后：`permission result: {CAMERA=false, RECORD_AUDIO=false}`，画面中间出现「需要相机权限才能录制。请到系统设置里允许「相机」」和「去设置」，「开始录制」变灰（`s3-32-permission-denied.png`）。引导文字原来和贴纸叠在一起，已加了深色底（`fragment_camera.xml`） |
| 允许相机、拒绝麦克风 | 通过。`permission result: {CAMERA=true, RECORD_AUDIO=false}`，画面下方提示「没有麦克风权限，录出来的视频没有声音」，能录，成片只有视频流、没有音轨（`s3-33-mic-denied.png`） |
| 「去设置」按钮 | **没点**，它会跳到系统设置。留到龙哥手动验证 |
| 运行时自动回退（效果绑定失败或报错） | **没测**。这台机器上效果一直正常，触发不了；用调试开关验证的是回退路径本身能走通 |

手机上的相机成片（`/sdcard/Movies/blockFace/`）：
`blockFace_20261222_233007.mp4`（龙哥手动录，当时预览还是横带，成片是横的 1080×608）、`…_233808.mp4`（前置，带效果）、`…_234541.mp4`（后置，带效果）、`…_234809.mp4`（回退路径）、`…_235218.mp4` 和 `…_235233.mp4`（麦克风被拒，无声）。

### 3.5 验证和最终包

干净构建下四条命令全部通过：

| 命令 | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过，0 警告 |
| `./gradlew :app:testDebugUnitTest` | 通过，36 个测试全过 |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:lintDebug` | 通过，0 错误 27 警告 |

- 最终包：`D:\myApps\blockFace\app\build\outputs\apk\debug\app-debug.apk`，**13,500,530 字节（约 12.9 MB）**，SHA-256 `6997db0440437ffe146e33960ba33a492e811dae496cae7d75ff79a486b03213`。
- 已经装在这台手机上，并用校验值核对过。装上后进相机页复查过一次，带实时效果绑定正常。
- 手机上的两项权限已恢复成已授予。

### 3.6 这次改了什么

| 文件 | 改动 |
| --- | --- |
| `data/LayoutStore.kt` | 接住文件不存在时的异常，回到空布局（相机页崩溃的真正修复） |
| `ui/camera/CameraViewModel.kt` | ViewPort 改用 PreviewView 自己算的（竖屏 9:16），之前预览是一条横带 |
| `res/layout/fragment_editor.xml` | `PlayerView` 换成 `texture_view`（第 2 节：切后台回来画面变黑） |
| `res/layout/fragment_camera.xml` | 权限引导加深色底 |

### 3.7 仍然没测、需要龙哥手动做的

- **旋转屏幕**：播放中转动手机，播放应连续、贴纸还在。
- **双指缩放和旋转**：手感；以及旋转过的贴纸导出后角度对不对。
- **「去设置」按钮**：拒绝相机权限后点它，应跳到系统设置；开启权限回到应用后预览应恢复。
- **Android 12L 及以下**的前置预览镜像（贴纸层跟着左右翻转）。
- **上午那台 V2458A（Android 15）**：装最终包，确认点相机录制不再退出。它的 `stay_on_while_plugged_in` 还是我设的 2，要恢复成 0。

### 3.8 测试过程中手机上和电脑上的痕迹

- 这台 V2232A 上：`/sdcard/Download/blockface_test/`（5 个测试素材）和 `/sdcard/Movies/blockFace/`（12 个成片）都留着。应用已安装，两项权限已授予，相机贴纸布局里有两张贴纸。`stay_on_while_plugged_in` 原本就是 2，没有动。
- 测试中有一次点错了位置，打开了系统文件选择器的「预览」，跳进了 vivo 自带的视频播放器放测试视频，没有同意它的隐私确认，已退出。点「打开」时弹出的系统选择面板也已关闭。
- 拒绝权限的测试里，相机和麦克风的权限框各被我点过一次「禁止」。另外有一次我的点击落空了，误开了两段录制（就是麦克风被拒时的那两段）。最后用 `pm grant` 把两项权限都恢复成已授予。
- 电脑上的测试目录里：截图、生成的素材、拉回来的成片、`gen.sh`（生成素材）、`tools.sh` 和 `pull_chunked.sh`（测试工具）。
- 电脑上的 adb 服务被重启过几次（恢复掉线用），手机上没有因此改动任何设置。
