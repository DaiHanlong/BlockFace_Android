# blockFace — 相机页界面调整 — 交付报告

- 日期：2026-12-23
- 版本：第一轮是 `versionCode` 4、`versionName` 1.2.1；第二轮（见文末）是 5 / 1.2.2
- 结论：四条命令全部通过，117 个单测全过，lint 0 错误 32 警告（没有新增），包已出。三点改动都在 vivo V2232A（Android 14）真机上用截图和录屏验证过，手机上装的就是这次出的包。
- 录制逻辑、实时效果、回退、镜像处理、日志都没动，只改了界面和两条提示。
- **先看第 5 节**：第一轮报告了两件事——vivo 的 Toast 会截断文件名；保险标记在没录制时一直落着。两件都在第二轮处理了，做法和验证见文末「第二轮（1.2.2）」。

## 1. 三点各是怎么改的

### 1）底栏排成一行

**原因**（旧包 1.0.0 上量的，360dp 宽）：三个带文字的按钮宽 380 / 314 / 242 px。「切换摄像头」被挤到 81dp，文字折成三行，高 202 px，另外两个是 144 px，上下不齐。

**改法**（`res/layout/fragment_camera.xml`）：

- 整行 `match_parent` 居中。两头换成 Material 自带的「只有图标的描边按钮」（`?attr/materialIconButtonOutlinedStyle`，48dp），各自带 `contentDescription`（「添加贴纸」「切换摄像头」，用的是原来那两条文案）。中间的录制按钮宽写死 128dp，间距 16dp。
- 合计 48 + 16 + 128 + 16 + 48 = 256dp，加上两侧 12dp 外边距是 280dp，320dp 宽的屏幕也放得下。
- 宽高全是定值，录制时只换文字和颜色，这一行不会跳、不会变宽变窄。
- 新增图标 `res/drawable/ic_switch_camera.xml`：Material Icons 的 `cameraswitch`，路径数据取自官方包 `@material-design-icons/svg` 0.14.13（jsDelivr 上拿的）。

**改错过两次的坑**：图标一开始不在圆心上（偏右 2dp，截图目测不出来，是按像素量外接矩形才发现的）。根因是 `MaterialButton` 会把 inset（四边各 4dp）**加到内边距上**（1.14.0 源码 `MaterialButtonHelper.loadFromAttributes`），图标左边缘 = 内边距 + 4dp。24dp 的图标要配 `padding="8dp"` 才正好填满 48dp。第一次我判断成「按钮里多出了空白」，把内边距改成 12dp，结果偏得更厉害（4dp）；读了源码才改对。写进了 `AGENTS.md`。

### 2）录制时的红色提示

- 画面区顶部居中加一块胶囊（`record_hint`）：红点（10dp）加已录时长（`m:ss`），底是 60% 不透明的黑。它不是 `clickable`，触摸会落到下面的贴纸层。
- 红点用 `res/anim/record_blink.xml` 闪烁：500ms 淡到 0.2、再 500ms 淡回，不停重复。数字设了 `tnum`（等宽数字），秒数走动时胶囊不会左右抖（实测 `0:03` 和 `2:46` 的文字宽度只差 1px）。
- 已录秒数是 `CameraViewModel.recordedSeconds`。**收到 `VideoRecordEvent.Start` 才起算**，不是点按钮的时刻；每次睡到下一个整秒，计时不漂；`recording` 变回 false 就停。
- 录制中录制按钮换成红底白字（`@color/camera_record_red`，`#D32F2F`），录完还原成进页面时记下的底色和字色。

### 3）停止后的提示

| 情况 | 提示 | 改动 |
| --- | --- | --- |
| 录制成功结束，直接出成片 | `已停止录制，已保存到 Movies/blockFace/文件名` | 新文案 `camera_record_saved` |
| 录后补画，刚停止 | `已停止录制，正在处理` | 新文案 `camera_stopped_processing` |
| 录后补画，处理完成 | `已保存到 Movies/blockFace/文件名` | 没动 |
| 录制失败 | 原来的错误提示 | 没动 |

### 改动的文件

| 文件 | 内容 |
| --- | --- |
| `res/layout/fragment_camera.xml` | 底栏重排；加录制提示（`record_hint`、`record_dot`、`record_time`） |
| `ui/camera/CameraFragment.kt`（157 → 180 行） | 录制中换按钮的底色字色、显示提示、红点闪烁；收集 `recordedSeconds` |
| `ui/camera/CameraViewModel.kt`（688 → 718 行） | `recordedSeconds` 和它的计时器；两处提示文案 |
| `res/drawable/ic_switch_camera.xml`、`dot_record.xml`、`bg_record_hint.xml`、`res/anim/record_blink.xml` | 新增 |
| `res/values/strings.xml`、`colors.xml` | 两条文案、一个颜色 |
| `app/build.gradle.kts` | 版本号 |

## 2. 验证结果

| 命令（Git Bash，带 `JAVA_HOME=D:/android_install/jdk-21.0.2`） | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过，0 错误 0 警告 |
| `./gradlew :app:testDebugUnitTest` | 通过，117 个测试全过，0 失败。`clean` 之后带 `--no-build-cache` 又跑了一遍，同样全过 |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:lintDebug` | 通过，**0 错误 32 警告**（上一版 32，没有新增） |

lint 的 32 条构成和上一版相同：`UseKtx` 16、「有新版本可用」5、`ClickableViewAccessibility` 2，其余各 1。落在这次改到的文件里的有 7 条，都在没动过的代码上（`CameraFragment.kt` 的锁竖屏和 `Uri.parse`，`CameraViewModel.kt` 的 4 处 `SharedPreferences.edit` 和 1 处 `Canvas.withSave`），只是行号后移了。新布局和新资源没有警告。清单在测试目录的 `ui-30-lint-results-debug.txt`。

**包**

- 干净构建 `./gradlew :app:clean :app:assembleDebug --no-build-cache`：`clean` 之后 `compileDebugKotlin` 真实执行，没有一个任务来自 build cache。
- 路径：`app/build/outputs/apk/debug/app-debug.apk`
- 大小：**26,703,171 字节（约 25.4 MB）**，上一版 26,683,279，大了 19,892 字节。
- SHA-256：`5721e11512dbad862df790ffcc48dc627087456e21e822777e33a149d7eade02`
- `aapt2 dump badging`：`versionCode='4' versionName='1.2.1'`，权限和上一版一样（`CAMERA`、`RECORD_AUDIO`、`ACCESS_NETWORK_STATE`、`WAKE_LOCK`，没有 `INTERNET`），原生库只有 `arm64-v8a`。
- 手机上那份包的 SHA-256 也是这个值。

## 3. 真机上验到了哪一步

手机：vivo V2232A，Android 14，1080×2400，密度 480（宽 360dp）。测试目录：`C:\Users\NINGMEI\AppData\Roaming\orca\chat-scratch\e2f8e64bb79bcb5298d9b9a464350535\device-test\`，这次的文件都以 `ui-` 开头，改之前的对照图是 `00-before-1.0.0-camera-page.png`。

**任务要求的三张截图**（最终包，走的实时效果）

| 要求 | 截图 | 看到的 |
| --- | --- | --- |
| 进相机页、还没录制 | `ui-41-idle.png` | 底栏一行：「+」圆钮、「开始录制」、切换摄像头圆钮，左右对称，文字没被裁 |
| 点「开始录制」，等 3 秒 | `ui-43-recording.png` | 顶部红点加 `0:01`，录制按钮是红色的「停止录制」，切换钮变灰；底栏位置没变 |
| 点「停止录制」，1 秒内 | `ui-45-stopped.png` | 顶部弹出「已停止录制，已保存到 Movies/blockFace/blockFace_2⋯」（文件名被截，见第 5 节）；按钮和切换钮恢复，提示消失 |

**另外量的**

| 验证什么 | 怎么验的 | 结果 |
| --- | --- | --- |
| 底栏的尺寸和对称 | `uiautomator dump` 取外接矩形 | 三个按钮 48 / 128 / 48 dp，间距 16dp，整行 256dp 居中（左右各留 52dp）。两个圆钮中心到屏幕中线都是 312px |
| 图标在圆心上 | 按像素量图标和圆的外接矩形 | 两个图标的外接矩形和圆心重合（上下左右各留 36px） |
| 录制前后这一行不跳 | 三种状态下分别量录制按钮 | 待机 / 录制中 / 停止后的外接矩形完全相同（左 348、上 2106、右 731、下 2225） |
| **秒数每秒走一次** | 录屏 `ui-46-tick.mp4` 逐帧分析（`tick-1223.py`） | 6 次跳秒的间隔是 1.013 / 0.996 / 0.997 / 0.996 / 0.997 / 1.012 秒。另一次录了 166 秒，截图显示 `2:46`，和成片的 4992 帧 ÷ 30fps 对得上 |
| **红点在闪** | 同上 | 亮度在 211 和 40 之间来回（最暗 / 最亮 = 0.19，动画设的是 0.2），一个周期约 1.06 秒 |
| **提示不挡贴纸层的手势** | 先点笑脸贴纸选中（`ui-42-smiley-selected.png`，有白框和删除钮）→ 录制中点红色提示的位置 → `ui-44-passthrough.png` | 贴纸被取消选中，录制没受影响（`0:04`）。点击穿过了提示，落到了贴纸层上 |
| 亮背景下提示清楚 | 前置摄像头录了 6 秒，`ui-51-recording-front.png` | 浅色天花板上，深色胶囊里的红点和白字很清楚 |
| 两个图标按钮好用 | 点「+」、点切换 | 「+」弹出「选择贴纸」（`ui-47-add-sticker-picker.png`）；切换后日志是 `bound: front=true` → `bound: front=false`（`ui-48-front-camera.png`） |
| 走的是实时效果 | 日志 `ui-40-logcat-BLOCK_FACE.txt` | `fallback=false` → `liveEffect=true` → `record start: live=true` → `saved`，没有失败 |
| 录后补画时的停止提示 | 见下 | `ui-25-stopped-after-reconnect-b.png`：「已停止录制，正在处理」，同时出现「正在处理录制的视频…」 |

录后补画那条是在一个中间版本上验到的（当时只有两个圆钮的内边距和最终包不同，这条路径的代码一样）。它不是我有意触发的，是第 5 节那个存量问题造成的。

测试目录里还有 4 张截图是 adb 掉线时抓的，文件不完整，看不了，不是界面有问题：`ui-23-passthrough.png`、`ui-52-stopped-front.png`，以及 0 字节的 `ui-24-stopped.png`、`ui-24-stopped-b.png`。它们要证的东西都用后面的截图重新证过了。

## 4. 还没验的

- **320dp 宽的屏幕**：没有这样的设备。按实测尺寸算，整行连外边距 280dp，放得下，每边还多 20dp。
- **另一台测试机 vivo V2458A（Android 15）**：没连着，没验。
- **大字体**（系统字体放大后）：没验。录制按钮的内边距收到了 16dp，按 14sp 算放大到 1.5 倍文字还放得下，这是算的，没看过。
- **读屏软件**：只确认了 `uiautomator` 能读到两个圆钮的 `contentDescription`，没有真的开读屏软件听。
- **录制失败时的提示**：没改，也没法稳定触发，没验。
- **录后补画完成后的那条「已保存到 …」**：代码没动，日志里有 `saved`，但 Toast 没截到图。
- **录制中切到后台再回来、页面重建时计时对不对**：没验。代码上是按「开始时刻」重算的，不依赖页面。
- **后置摄像头的亮背景**：测试时后置镜头被遮着，预览是黑的。亮背景是用前置验的。

## 5. 需要龙哥知道的

### 5.1 和要求不完全一样：vivo 的 Toast 会截断文件名

> 第二轮已处理：按协调者的决定去掉了文件名，文案改成「已停止录制，已保存到 Movies/blockFace」。见文末「第二轮（1.2.2）」。下面是第一轮的记录。

「已停止录制，已保存到 Movies/blockFace/文件名」这句在 vivo 上显示成两行，第二行末尾被系统截掉：

```
已停止录制，已保存
到Movies/blockFace/blockFace_2⋯
```

vivo 的 Toast 最多两行，这句正好比两行多出一点（我按截图里的字宽估，多 4% 左右）。原来的「已保存到 Movies/blockFace/文件名」短 6 个字，刚好两行放得下。另一台 vivo 是同一套系统，多半也一样（推断，没在那台上看过）。

要求里的检查项是「能看到『已停止录制，已保存到…』的提示」，这个是满足的。但文件名确实没显示全，要不要改由龙哥定：

1. **保持现状**（我的建议）：「已停止录制，已保存」这几个字是完整的，被截的只是文件名里的时间数字，相册里最新一条就是它。
2. 文案改短，让它两行放得下。比如去掉文件夹：「已停止录制，已保存到 blockFace_….mp4」。
3. 不用 Toast，在页面顶部显示几秒钟。要多写一个会自己消失的提示条，而且和「处理完成」「录制失败」那两条 Toast 不是一种样子，我不建议。

### 5.2 测试时踩到的存量问题（第一轮没修，任务不让动这部分）

> 第二轮已修：绑定后 5 秒没在录制就清掉标记。见文末「第二轮（1.2.2）」。下面是第一轮的记录。

**停在相机页、还没录过的时候，保险标记 `live_effect_running` 一直落着。** 这个窗口里进程只要不是正常退出，下次启动就会永久改走录后补画。

- **实测**（现在这个包）：进相机页之前设置文件是空的；停在相机页 3 秒后是 `live_effect_running=true`；按返回退出后又变空。
- **原因**：标记在绑定相机时落下（`bind()` 里的 `armLiveEffect()`），要到「连续出了 10 帧」才清。但效果只作用于录制流，不录就不出帧。日志也对得上：09:21:50 绑定，09:22:00 开始录制之后才出现 `first frame` 和 `live effect is running`。今早另一台手机（Android 15）的日志 `logcat-live-1223.txt` 也是这样。
- **我踩到的经过**：09:07 我在应用停在相机页、那个页面还没录过的时候用 `adb install -r` 装了新包，进程被直接杀掉，标记留了下来。下次启动判定「上一次进程在实时效果运行期间没了」，置上了 `live_effect_broken`，于是那次录制走了录后补画。标记是我弄出来的，已经按 `AGENTS.md` 里的办法清掉了，现在设置文件是空的。
- **对实际使用的影响**：用户进了相机页没录就退到后台，进程被系统回收（或者手动「强行停止」），下次再进来就一直是录后补画：每次录完要多等一段处理时间，而且用户不知道原因。「从最近任务里划掉」按系统的实现是正常关闭页面，应该会清掉标记，这一点是推断，没在这台手机上验过。

建议（二选一，都要改 `CameraViewModel`，等龙哥定）：

- 标记带上落下的时刻，下次启动只在「落下后不久」（比如 1 分钟内）才认为是效果把进程带崩了。GL 初始化出问题都在绑定后的几秒内，隔了很久的进程消失和效果无关。
- 平时不在绑定时落标记，只在开始录制时落（现在 `startRecording()` 里已经有了）；绑定时另用一个「第一次绑定」的标记，等相机状态变成打开后再清。

**给以后测试的提醒**：`adb install -r` 之前先按返回退出相机页，或者在相机页里录过一次。已写进 `AGENTS.md`。

### 5.3 测试留在手机上的东西

- **四段视频**，都在 `Movies/blockFace/`，按任务要求没删：

  | 文件 | 时长 / 大小 | 说明 |
  | --- | --- | --- |
  | `blockFace_20261223_090125.mp4` | 5.1 秒 / 0.7 MB | 第一轮试录（中间版本），画面全黑 |
  | `blockFace_20261223_090821.mp4` | 2 分 46 秒 / 10.1 MB | **adb 中途掉线、停止的那一下没发出去**，多录了一段。走的录后补画，画面全黑。可以删 |
  | `blockFace_20261223_092200.mp4` | 7.0 秒 / 0.8 MB | 最终包的正式测试，画面全黑 |
  | `blockFace_20261223_092519.mp4` | 5.9 秒 / 14.8 MB | 最终包，前置摄像头，拍到的是房间 |

- **`stay_on_while_plugged_in`**：原值是 2（USB 供电时保持常亮）。执行 `svc power stayon usb` 后还是 2，现在还是 2，没有变化。
- **应用的相机页设置文件 `shared_prefs/camera.xml`**：测试中被我置上过 `live_effect_broken`（见 5.2），已删掉重建，现在是空的 `<map />`。相机页的贴纸布局没有改动（只选中过贴纸，没有拖动或增删）。
- **手机上的日志缓冲区被我清过几次**（`adb logcat -c`，为了每轮测试的日志干净）。
- `/sdcard/window_dump.xml`：`uiautomator dump` 的默认输出文件，留在手机上。录屏的两个临时文件已经删了。
- 应用现在停在首页。测试中切到过前置摄像头，「切回后置」的那一下因为 adb 掉线没有发出去；这个选择不保存，下次进相机页默认还是后置。
- 电脑上的 adb 服务重启过两次（`kill-server` / `start-server`，第二次是结束全部 `adb.exe` 再启动），因为测试中掉了两次设备。

---

## 第二轮（1.2.2）

- 日期：2026-12-23
- 版本：`versionCode` 5、`versionName` 1.2.2
- 结论：第一轮第 5 节的两件事都处理了。四条命令全部通过，lint 0 错误 32 警告（没有新增）；真机上任务书的四项都按预期，手机上装的就是这次出的包。
- 这一轮只改了 `CameraViewModel.kt` 里和提示、保险标记有关的几处（718 → 748 行，多出来的大半是注释）、一条文案和版本号。

### 1. 停止录制的提示：去掉文件名

- `camera_record_saved` 改成「已停止录制，已保存到 Movies/blockFace」。
- `finishLiveRecording()` 不再需要文件名，去掉了那个参数。录后补画完成后的「已保存到 Movies/blockFace/文件名」没动。

### 2. 保险标记：绑定后 5 秒没在录制就清掉

按任务书给的办法：

- **落标记的位置没变**：还是在 `bindToLifecycle()` 之前落下，绑定本身把进程带崩也能留下标记。
- **新增 `disarmLater()`**：绑定成功并且带上了效果之后，在主线程上（`viewModelScope`）排一个 5 秒后的任务（`LIVE_EFFECT_GRACE_MS`）。到点时没有录制在进行（`activeRecording == null`）就清掉标记。
- **取消这个任务的三处**：
  - 开始带效果录制时（`startRecording()`）。标记这时是为录制重新落下的，归录制收尾和「连续出 10 帧」去清。
  - `closeEffect()`。重新绑定、效果出错、页面销毁都会走到它。
  - 页面销毁时 `viewModelScope` 自己也会取消。
- **页面销毁时清标记**：`onCleared()` 本来就调 `closeEffect()`，它会清标记，所以没有另加语句，只补了一句注释。
- **现有的清除都没动**：连续出 10 帧、录制收尾、开始录制失败。

现在标记落着的窗口只剩两个：绑定后的头 5 秒；带效果录制的前 10 帧。

### 3. 验证结果

| 命令（Git Bash，带 `JAVA_HOME=D:/android_install/jdk-21.0.2`） | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过，0 错误 0 警告 |
| `./gradlew :app:testDebugUnitTest` | 通过，117 个测试全过。`clean` 之后带 `--no-build-cache` 又跑了一遍，同样全过 |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:lintDebug` | 通过，**0 错误 32 警告**（和上一版相同，没有新增） |

lint 落在相机页两个文件里的还是那 7 条，都在没动过的代码上。清单在测试目录的 `ui2-30-lint-results-debug.txt`。

**包**

- 干净构建 `./gradlew :app:clean :app:assembleDebug --no-build-cache`
- 路径：`app/build/outputs/apk/debug/app-debug.apk`
- 大小：**26,703,179 字节（约 25.4 MB）**，上一版 26,703,171。
- SHA-256：`9f9d8a6ac41e4c7bf2164294e2a5cec8819cbe7703920aa62489452a06d7b96c`
- `aapt2 dump badging`：`versionCode='5' versionName='1.2.2'`，权限和上一版一样，原生库只有 `arm64-v8a`。
- 手机上那份包的 SHA-256 也是这个值。

### 4. 真机上四项的结果

手机还是 vivo V2232A（Android 14）。装包前先 `am force-stop` 了旧包，装完读设置文件是空的 `<map />`，没有两个标记，才开始测。文件都在同一个测试目录，以 `ui2-` 开头。

| 项 | 做法 | 日志里的关键行（设备时间） | 设置文件 | 截图 |
| --- | --- | --- | --- | --- |
| 1. 停在相机页不录，等 6 秒 | 进相机页后不动 | `09:47:08.406 camera page created: fallback=false`<br>`09:47:08.650 bound: front=false, liveEffect=true, fallback=false` | 绑定后 6.3 秒是 `<map />`，**没有 `live_effect_running`** | `ui2-01-idle-6s.png` |
| 2. 同一种状态下强行停止，再进来 | `am force-stop`，重新启动，进相机页 | `09:47:14.808` 被强行停止（绑定后 6.16 秒）<br>`09:47:21.058 camera page created: fallback=false`<br>`09:47:21.238 bound: front=false, liveEffect=true, fallback=false` | `<map />` | `ui2-02-after-force-stop.png` |
| 3. 绑定后 1 秒内强行停止，再进来 | 手机侧：点「相机录制」，1.1 秒后 `am force-stop`；重新启动，进相机页 | `09:47:29.613 bound: … liveEffect=true`<br>`09:47:30.549` 被强行停止（**绑定后 0.94 秒**）<br>`09:47:40.159 the process died while the live effect was running; fall back to post-processing`<br>`09:47:40.167 camera page created: fallback=true`<br>`09:47:40.350 bound: … liveEffect=false, fallback=true` | `live_effect_broken=true` | `ui2-03-fallback-page.png` |
| 3（续）。清掉 `live_effect_broken` 后再进一次 | 退出相机页、`am force-stop`、删 `shared_prefs/camera.xml`（里面只有这一个键）、重新启动，进相机页 | `09:50:24.561 camera page created: fallback=false`<br>`09:50:24.810 bound: front=false, liveEffect=true, fallback=false` | `<map />` | `ui2-03b-back-to-live.png` |
| 4. 录 3 秒再停止，1 秒内截图 | 手机侧点开始，3 秒后点停止；电脑侧停止后约 0.4 秒截图 | `09:50:33.296 record start: live=true`<br>`09:50:33.542 first frame: …`<br>`09:50:33.855 live effect is running`<br>`09:50:36.575 recorded: 1920x1080, …`<br>`09:50:36.605 saved: content://media/external/video/media/1000068085` | `<map />` | `ui2-04-stopped.png`、`ui2-04-stopped-b.png` |

- **第 1 项是漏洞修好的直接证据**：不录的时候，5 秒后标记自己没了。
- **第 3 项说明保险还管用**：绑定后不到 1 秒进程没了，下次启动照样回退。
- **第 4 项的截图**里提示是两行：「已停止录制，已保存到Movies/」和「blockFace」，完整，没有省略号。
- 被强行停止的精确时刻取自系统的事件日志（`am_kill`），在 `ui2-43-logcat-events-blockface.txt`。同一份日志里也能看到第一轮那三次装包：`stop com.blockface.app due to installPackageLI`（08:55:24、09:04:59、09:07:23），印证了 5.2 的分析。

**另外补的一个冒烟测试**（任务书没要求）：绑定后 1.5 秒内就开始录制、录 6 秒再停，看「开始录制时取消那个 5 秒任务」这段新代码。`09:51:35.977 bound` → `09:51:37.442 record start: live=true` → `09:51:37.985 live effect is running` → `09:51:43.746 recorded` → `saved`，设置文件 `<map />`。截图 `ui2-05-smoke-after.png`，日志 `ui2-44-logcat-smoke.txt`。

取消本身在真机上观察不到差别：录制开始后约 0.3 秒就出满 10 帧，「连续出 10 帧」那一处就把标记清了。所以这里只证明了这条路径不会出错。

**日志文件**：`ui2-41-logcat-items-1-3.txt`（前三项，从手机整体导出）、`ui2-42-logcat-part-b.txt`（第 3 项收尾和第 4 项）、`ui2-43-logcat-events-blockface.txt`（进程的启动和被杀）、`ui2-44-logcat-smoke.txt`。脚本是 `r2-test-1223.sh` 和 `r2-test-1223-b.sh`。

**测试中 adb 又掉了一次**：第 3 项删完 `live_effect_broken` 之后，后半段是恢复后补跑的。当时应用已被强行停止、设置文件已删，掉线没有影响结果。

### 5. 留在手机上的

- **两段视频**，都在 `Movies/blockFace/`，没删：`blockFace_20261223_095033.mp4`（2.9 秒，0.5 MB，第 4 项）和 `blockFace_20261223_095137.mp4`（5.9 秒，0.7 MB，冒烟测试）。两段都是后置摄像头录的，录完紧接着的截图里预览是黑的。
- **`stay_on_while_plugged_in`**：一直是 2，这一轮只读了，没有改。
- **设置文件 `shared_prefs/camera.xml` 最后的状态**：`<map />`，两个标记都没有。中途被置上过一次 `live_effect_broken`（第 3 项，本来就要的），已删掉。没有用 `pm clear`，贴纸布局 `camera_layout.json` 还在。
- 应用的前台停在首页。手机上的日志缓冲区又被清过几次（`adb logcat -c`）。电脑上的 adb 服务重启过一次。

### 6. 还没验的

- 另一台测试机 vivo V2458A（Android 15）没连着，没验。
- 进相机页 5 秒内退到后台、进程在后台被系统回收：按代码这时还会回退（窗口本来就留了 5 秒），没有在真机上造这个场景。
