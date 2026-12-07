# Android 边缘工具栏 + 性能 HUD — 实现记录

> 目标：按 UU 远程 操作习惯改造 CrossDesk Android 控制端会话页 —— 右侧四个一级入口（操作 / 键盘 / 显示桌面 / 展开所有窗口）、左侧六行性能数据，全部摆在远程画面黑边（letterbox）里，不缩画面、不改协议。
> 依据：`Android侧边工具栏_源码调查报告.md`、`Android远程画面留白_源码调查报告.md`、`Android系统快捷键与动态留白_源码调查报告.md`，以及架构师批复（m00737 / m00741）。

## 1. 落地文件

新增（`apps/android/app/src/main/java/cn/crossdesk/mobile/`）：

| 文件 | 行数 | 职责 |
| --- | --- | --- |
| `SessionAction.java` | 71 | 四个一级入口的枚举；平台 → 键码映射；按平台/观看模式决定显示哪些入口 |
| `SessionEdgeToolbar.java` | 217 | 黑边里的工具栏：能放就贴边常驻，放不下就缩成贴边把手，点击临时展开 |
| `SessionStatsHud.java` | 168 | 六行性能读数；按**实测量文字宽度**降级（完整 / 精简 / 紧凑 / 隐藏），不截断数字 |

修改：

| 文件 | 改动 |
| --- | --- |
| `RemoteVideoView.java` | 新增 `Runnable viewportChanged`（在 `applyViewport` 唯一收口处触发）、`boolean videoRect(Rect)`、`boolean isZoomed()` |
| `RemoteKeyboard.java` | 新增 `boolean prepareExternalShortcut()`，供工具栏发组合键前复用"组词未选词"保护 |
| `MobileUi.java` | 新增三个线性图标 `stack` / `collapse` / `gauge` |
| `SessionControls.java` | 建两个 overlay 并接入几何/生命周期；`Actions` 增 3 个 default；操作面板增「性能监控」开关 |
| `MainActivity.java` | 实现 `linuxDesktop()`（读 `RemoteShortcuts.desktop()`）、HUD 开关持久化；接上 `video.viewportChanged` |
| `localization/catalog.json` + 12 locale | 新增「操作」「展开所有窗口」「性能监控」三个 key，由 `localization/generate.py` 重新生成 |

## 2. 关键设计决定

1. **几何唯一真源是 `RemoteVideoView.videoRect(Rect)`**，不是自己重算留白。`RemoteViewport` 的 `top()` 已经包含键盘抬升（`keyboardMouseOffset - keyboardLift()`）与缩放位移，自己算必然和 Surface 对不上。
2. **收起判据用 `isZoomed()`（`scale > 1.001f`），不用留白宽度**。放大后横向可平移，两侧留白之和会变负，用宽度判据会让工具栏闪烁。
3. **不 dock 时不留白就退化成把手**：26×48dp 贴在右边缘、竖向居中于画面，点击后临时展开成竖排 rail（4s 后或面板/键盘关闭后自动收起）。
4. **手势冲突自己兜**：`setSystemGestureExclusionRects`（API 29+），rail、每个按钮、把手各自上报自己的矩形；不依赖 `sessionGestureExclusion`（viewOnly/PiP 下它是 false）。
5. **键盘弹起时工具栏不上移就收起**：`positionEdgeUi()` 传给工具栏的高度是 `keyboard.getTop()`，所以 rail 要么落在键盘之上，要么退成把手，绝不会被键盘盖住。HUD 键盘态直接隐藏。
6. **HUD 分档靠测量，不靠固定 dp 分档**：`Paint.measureText`（10sp 等宽，与 `TextView` 同字号同字体）算三档最宽行，再选第一个放得下的；`measure()` 后如果仍超宽就整体隐藏——宁可不出，也不截断数字或伪造数据。三档：
   - 完整 6 行：fps / 码率 / RTT / 丢包 / 分辨率 / P2P-TURN
   - 精简 5 行：去掉分辨率
   - 紧凑 4 行：码率取整（`49 Mbps`）、延时去 ` RTT` 后缀
7. **跨平台键位只映射已验证的**：Windows 显示桌面 = `Win+D`、展开所有窗口 = `Win+Tab`（复用 `RemoteShortcuts` 已有预置语义）；macOS 只给 `Ctrl+↑`（Mission Control），不拿 F11 当显示桌面（媒体键优先）；Linux 仅在 `RemoteShortcuts.desktop()` 明确返回 `gnome` 时给 `Win+D` 与 `Super`（活动概览），KDE 与未知环境隐藏——绝不把 Windows 快捷键硬套。
8. **「性能监控」是操作面板里的开关**，默认开；状态存 `sessionDefaults` 的 `statsHud`。

## 3. 数据来源（全部现成，零协议改动）

`RemoteNetworkStatistics.Snapshot` 每秒由 `NativeSession.statisticsTick` 推送：`fps`（最近 1s 帧数）、`rtt`（3s 内指数平滑）、`report.traffic[0].inbound`（视频码率）、`report.traffic[0].loss`、`resolution()`、`report.mode`（0=P2P / 1=TURN / 2=未知）。

## 4. 布局判定

- 左侧留白 ≥ 44dp + 2×6dp → HUD 竖向居中于画面左侧（`x = 6dp`）。
- 否则看上下留白（竖屏），底部优先；都没有则隐藏。
- 工具栏：右侧留白 ≥ 60dp + 2dp 或底部留白 ≥ 按钮块高度时贴边常驻；放大（`isZoomed()`）或留白不足时退成把手。

## 5. 验证状态

**未编译、未上机。** 本机没有 JDK / Android SDK（`java`、`javac`、`gradle`、`adb` 均缺失，`ANDROID_HOME` 空），APK 只能走 GitHub Actions。已做的人工核对：`git diff` 全量逐处复核；`RemoteViewport` / `RemoteNetworkStatistics` / `MobileUi` / `RemoteShortcuts` 的实际签名逐个比对（`isFittedTo(int,int)`、`bitrate(long)`、`loss(double)`、`latency(double)`、`resolution()`、`RemoteShortcuts(Context)`、`desktop()`）；`compileOptions` 为 `JavaVersion.VERSION_17`，`switch` 表达式与 `case ->` 可用；`minSdk = 26`，`setSystemGestureExclusionRects` 已按 API 29 分支保护。

下一步：push 后在 fork 上手动 dispatch `build-android.yml`（该 workflow 只有 `workflow_dispatch` / `workflow_call` / `pull_request`，没有 `push`，且 fork 需先在网页点一次启用 Actions），按编译日志修错后再装机看留白实际比例。

## 6. 真机验收清单（第一轮测试 APK）

装包后先看这两条，其余按需：

1. **HUD 左侧位置是否协调**：横屏 16:9 下六行数据应整块竖向居中在左黑边里，与画面左边缘留 6dp；若视觉上偏上/偏下或压到状态栏，记下机型、分辨率、density 与截图。若留白只有 60dp 左右导致分辨率那行被判为放不下（自动降级成 5 行），属预期行为，不算缺陷——需要在真机上确认降级是否足够自然。
2. **工具栏与 Android 返回手势是否冲突**：工具栏常驻时贴在右黑边，把手贴在屏幕右边缘。逐项验证：从屏幕右边缘向内滑能正常返回；工具栏按钮单击不误触返回；放大画面后把手临时展开时，横向滑动不误触发系统手势、也不误触发画面平移。

已知取舍（不是缺陷）：PiP 下两个 overlay 全隐藏；连接中（`waiting`）未 fit 时同样隐藏；工具栏常驻会占掉画面边缘 56dp 宽的手势区（已上报 gesture exclusion）。

## 7. 已知取舍

- PiP 下两个 overlay 全隐藏（`pictureInPicture` 时 `setVisibility(GONE)`）。
- 会话页 `waiting`（连接中）期间 `RemoteViewport` 未 fit，`videoRect` 返回 false → 两个 overlay 隐藏，不会误压在画面上。
- 工具栏贴边常驻时会吃掉画面边缘 56dp 宽的手势区（已上报手势排除），这是"不缩画面"的代价。
## 8. 第二轮修复（真机首轮反馈）

真机首轮（v1.7.8-20261207 第一版 APK）暴露两处问题，都已定位到根因：

1. **「显示桌面」「展开所有窗口」按了没反应**。不是宿主平台不支持，是 Android 侧守卫用错场景：`SessionControls.edgeAction` 发码前调 `keyboard.prepareExternalShortcut()`，而它直通 `RemoteKeyboardInput.prepareShortcut()` 的 `if (!accepting || !finishEdit()) return false;`——`accepting` 只在键盘面板输入框获得焦点时为 true，面板关着就恒为 false，组合键被静默吞掉。改为 `prepareExternalShortcut(){return !opened||prepareShortcut();}`：面板没开就没有组词要等，直接放行；面板开着才走完整守卫。另外发送前补 `closeMenu()`，让操作面板收起、用户能看见桌面反应。
2. **HUD 与工具栏都居中了，没贴角**。`SessionStatsHud.place()` 原本对左/上留白走「竖向居中」，竖屏还把文字压在画面顶边内侧；`SessionEdgeToolbar.place()` 对右侧停靠也走「画面垂直居中」。改为：HUD 一律贴屏幕左上角（左留白 → `x=pad,y=pad`；上留白 → 同样 `x=pad,y=pad`，落在画面之上；下留白 → 贴底），工具栏右侧停靠时 `y = video.top + EDGE_DP`，只有放大后的临时展开仍与把手对齐。
3. `PAD_DP` 6 → 4，把左留白里可用宽度从 68dp 提到 72dp，分辨率那行更容易保住（判定仍以 `TextPaint.measureText` 实测为准，不做固定分档）。

未改动的部分：`SessionAction` 的平台映射（Windows Win+D / Win+Tab；macOS 只给 Ctrl+↑ Mission Control；Linux 看桌面环境）。若宿主平台是 macOS/Linux 无法映射，这两个入口会自动不出现在栏里，不会留一个按了没反应的按钮。

**待复验**：重跑 Actions 后装包，先只验这两条——点「显示桌面」看宿主是否真的回到桌面、点「展开所有窗口」看是否进任务视图；横屏看六行是否在左上角、右侧四按钮是否从顶部开始排。
4. **虚拟鼠标条可折叠**（对照 UU 远程）：点拖动条（顶部那条短横）把 140×68dp 的三键条折成 56×30dp 的白色药丸，只留一个鼠标图标；点药丸展开回三键。药丸同样可拖。实现上没有新开一套放置逻辑——`setCollapsed` 直接改自身 LayoutParams 的宽高，再回调 `SessionControls.positionMouse()`，`RemoteVideoView` 那边本来就按 `virtualMouse.getLayoutParams().height` 算 `mouseBarMaxY` 和贴边位置，所以画面让位、指针吸附、越界回弹都自动跟着新尺寸走。注意：改 LayoutParams 必须改动父容器装进去的那个实例（`getLayoutParams()` 取到再改字段），换成 `LinearLayout.LayoutParams` 会被 `FrameLayout.onMeasure` 强转时炸掉。
