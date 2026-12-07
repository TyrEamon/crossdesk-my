# Android 指针与光标模型（虚拟鼠标、相对鼠标与本地定位箭头）

本文回答三件事：手机上那支箭头该由谁画、为什么现在一支也看不见、以及要让它像 UU 远程那样"指针常显、可预判落点"该怎么改。范围到 Android 客户端与主机光标上报的边界，不改既有视频/控制协议。

结论先行：**相对指针语义早就有了，缺的是"可见"**；"看不见"有多条互不相同的成因，必须先用诊断日志分清是哪一条，再动手。本版按架构评审指令修订：本轮只做 Android 端的诊断与最小联动修复，不扩桌面被控端、不改 JNI 与协议。

## 1. 现状：输入模型已经够用

**相对鼠标默认开启。** `MainActivity.java:615` `video.setRelative(sessionDefaults.getBoolean("relativeMouse",true));`，`MainActivity.java:642` 与设置页 `MainActivity.java:769-772` 是同一份偏好。相对模式下手指在画面上滑动即 `moveRelative(px-lastX, py-lastY)`（`RemoteVideoView.java:535-544`，调用点 `:559-563`），指针像触摸板一样移动，**无需按住任何键** —— 与 UU 同构，不是缺口。

**"必须按住键"只对鼠标条内部成立。** `RemoteMouseInput.drag(dx,dy)` 前置 `hasVirtualButton()`（`RemoteMouseInput.java:59-63`），而 `RemoteVideoView.moveMouseBar`（`:133-146`）本就不要求按键，两者是两条路径。

**原生触摸默认关闭。** `SessionControls.java:214` 读 `inputDefaults.getBoolean("nativeTouch", false)`。开与不开决定手指是"发指针"还是"发多点触摸"（`RemoteVideoView.java:155`，`NativeSession.java:401`）。

**指针位置的真相源有两条。** 鼠标条在屏上时用 `virtualX/virtualY`；否则用 `x/y`（`sendMouse` 维护，初始 0.5/0.5，`RemoteVideoView.java:71`）。

**`virtualX/virtualY` 的起点不再靠猜。** 旧实现把首次位置硬算成"条左侧 + 上移 16dp"（旧 `applyViewport`），既与主机指针无关，又把可达范围夹在按键停车区内。现改为 `seedVirtualPointer()`：以宿主指针 `x/y`（`RemoteVideoView.java:71`，会话初值 0.5/0.5）为种子，只做 0..1 归一化 —— 这是唯一诚实的起点。

**鼠标条几何（定稿）。** 120×132dp：上 84dp 按键区（左右各占半边 = 每键 60dp，滚轮 24dp 骑中缝覆盖 12dp，**每键仍留约 48dp 可按**），下 48dp 拖动条，滚轮 24×38dp 居中于按键区（`VirtualMouseBar.java:26-32`）。两个高度之和等于总高，分隔线画在按键区内部 1dp，不额外占位。收起仍是 48dp 触达 / 36dp 圆底。

**鼠标条默认是收起的。** `MainActivity.java:636` `getBoolean("mouseCollapsed", true)` → 首用即折叠。折叠不是"另建一个 View"，而是同一个 View 改 LayoutParams（`VirtualMouseBar.java:127-140`，顺带 `cancelInput()` 放掉按下的键）。折叠的语义按产品口径定为 **"不用鼠标了"**：不画本地箭头、徽标不再跟随指针、拖徽标只挪徽标（`RemoteVideoView.dragMouseGrip`），徽标只剩两个作用 —— 点开与记住位置。展开后一切恢复：箭头按 §4 的闸门显示，按键跟随指针（默认 true）。

## 2. 成因（分级：已证实 / 待日志确认）

### 2.1 主机 embedded：Android 有意不画（已证实的语义，不是缺陷）

`libs/wire/include/remote_cursor_presentation.h:61-96` `CursorPresentation::Resolve(...)`：主机不画光标时，1.5s 内有输入（`kInputActivityMs = 1500`，第 22 行）就 `fallback_engaged_ = true`（第 88 行）返回上一支可见形状；Windows 在 `system_suppressed` 且近期有输入时直接给箭头。

Android 用的是**同一套策略**，不是拿不到：`libs/controller/include/mobile_cursor_presentation.h:24-34` `Observe()` 会 `policy.Observe(state, Now())` 并按 `seq` 去重，`:58` `NoteInput()` 喂输入活动，`:59-61` `Shape()` 在非 embedded 时调用 `policy.Resolve(...)`：

```cpp
RemoteCursorShape Shape() { return embedded ? RemoteCursorShape::none : policy.Resolve(Now(), platform); }
```

`embedded` 时短路成 `none` 是**有意的抑制**——光标已经被烤进视频帧，再画一支会重影。所以"主机 embedded 时 Android 没有本地箭头"是设计，不是 bug。

**Windows 侧并非恒 embedded**：`ShouldCaptureCursor()`（`apps/desktop/src/platform/windows/session_device_manager.cpp:353-359`）只对**已连接的 Web 控制器**返回 true，并用于 `StartScreenCapturer()` 的 `show_cursor`（`:379`）与 `windows->SetCursorCapture(...)`（`:856`）。只连 Android 时 `render_mode` 应为 `separate`。

**待日志确认**：`rtc_bridge.cpp:78-81` 的 `PublishCursor()` 按 `shape + bitmap` 去重 → 形状不变而 `render_mode` 变化时**不会触发 Java 回调**，Java 侧看不到这种切换（现成的观测盲区，也是阶段 0 日志要把 shape/bitmap 一起打的原因）。

### 2.2 主机 hidden：游戏 raw input / 安全桌面

`apps/desktop/src/platform/windows/input/windows_cursor_state.h:23-29`：

```cpp
render_mode = embedded ? CursorRenderMode::embedded : showing ? CursorRenderMode::separate : hidden;
visible = render_mode == CursorRenderMode::separate;
shape = visible ? ShapeFromWindowsCursor(info.hCursor) : RemoteCursorShape::none;
```

游戏走 raw input 时 `CURSORINFO` 常报 `showing == false`（或 `CURSOR_SUPPRESSED`）→ `hidden` + `shape = none`。**这条与 embedded 无关，结果一模一样**，只能靠日志区分。

### 2.3 客户端自身：两处会吃掉箭头

- 闸门① `session.isViewOnly() || hardwarePointerDevice != NO_MOUSE`（`RemoteVideoView.java:1147` 起；状态在 `:81-82, 609`）：仅观看、或接了蓝牙/USB 鼠标就整块不画。
- `refreshCursorVisibility()` 在 **PiP、或"支持相对鼠标的游戏模式"** 下把整个 `Cursor` View 置 `GONE`（早于 `onDraw`）：这两种形态下无论主机报什么形状都看不到箭头。

以下两条不再作为成因（评审纠正）：

- **IME 错位**：`RemoteViewport.java:40`（`offsetY()`）、`:45`（`top()`）、`:73` 都含 `keyboardLift`，Surface 平移与坐标映射是**同一套**；`fitMouseBar` 用 `basePictureTop()` 只是为了算调整量（`:85-91`）。故不改公式；箭头与指针若仍有偏差，等真机证据。
- **`virtualX` 的 NaN**：不是"设计层面无解"，而是漏了初始化。已由 `seedVirtualPointer()` 在 `moveMouseBar`、`applyViewport` 两处收口。

## 3. 主机侧的真位图可以拿，但不在本轮

`supports_cursor_image` 协议早就有（`libs/wire/include/remote_action.h:219`），Android 已宣告 true（`apps/android/native/rtc_bridge.cpp:525`），主机已实现编码与投递（`gui_application.cpp:3855-3884`、`3997-4000`），Android 也能画位图（`RemoteVideoView.Cursor.onDraw` 的 `bitmap.draw(...)`、`RemoteCursorBitmap.java`）。

漏点：`gui_application.cpp:3874` 只在 `render_mode == separate` 时编码位图，而位图在 `cursor_state_provider.cpp:65` 已经采到 —— embedded 下白采。**放开这一个条件即可拿到真实形状（I 形、手形、缩放条）**，但要动桌面被控端，按指令**留到阶段 2 之后单独排期**。

## 4. 绘制闸门（本轮后的现状）

```java
String skip = null;
if (session.isViewOnly()) skip = "view-only";                     // ①
else if (hardwarePointerDevice != NO_MOUSE) skip = "hardware";     // ①
boolean bar = virtualMouse != null && Float.isFinite(virtualX) && Float.isFinite(virtualY);
boolean folded = bar && virtualMouse.collapsed();                  // ①' 收起=不用鼠标
if (skip == null) {
    if (folded) skip = "folded";
    else if (bar) { if (shape == 1 && !mouseInput.hasVirtualButton()) skip = "host-none"; }  // ②
    else if (nativeTouch && !gameMode) skip = "native-touch";                            // ③
    else if (shape == 1) skip = "host-none";                                             // ③
}
```

| 闸门 | 语义 |
| --- | --- |
| ① 仅观看 / 已接实体鼠标 | 由系统光标或观看模式负责，客户端不画 |
| ①' 已收起 | 收起代表"不用鼠标"：不画任何本地箭头，徽标是唯一留下的可见物 |
| ② 条展开、主机 `shape == 1` | 只在**按住虚拟键**期间补画本地箭头：那一刻手指正压在点击落点上 |
| ③ 无条 | 原生触摸时手指即指针；否则 `shape == 1`（`RemoteCursorShape::none`，`libs/wire/include/remote_cursor_shape.h:17-19`）才让位 |

形状/位图链路：`NativeSession.onNativeCursor(...)`（`:344-355`）→ `MainActivity.java:1335` → `RemoteVideoView.java:207` → `Cursor.setAppearance`。`shape == 1` 时 `glyph.setLevel(0)` 用箭头兜底（level 1 是空槽）。

诊断：`Cursor.trace()` 仅 debug 包、500ms 节流，打 `skip/bar/shape/bitmap/shown/hardware/virtual/absolute/viewport/draw` 到 `CrossDeskCursor`。

## 5. 指针可达范围与按键避让（方案 D，本轮核心）

旧实现把**指针**夹在按键停车区里（`mouseBarFollowsPointer ? barMaxX : …` 与 `tipMaxY`），于是远端窗口右上角的按钮永远点不到。现在：

- 指针范围 = 整个画面：`maxPointerX = getWidth()`、`maxPointerY = active.visibleHeight()`。**不为容纳按钮而缩小逻辑坐标范围。**
- 按键围绕箭头翻转：`mouseBarPlacement(tipX, tipY, barWidth, barHeight, lift, gap, viewWidth, maxX, maxY)`（`RemoteVideoView.java`）—— 右侧放不下就翻到箭头左侧，下方放不下就翻到上方；都放不下才夹紧。
- 箭头本身不动：主体让位于指针，而不是指针为主体挪窝。
- 收起后徽标停在原位（`layoutMouseBarButtons` 的 `folded` 分支），不跟随指针，也不再充当"看不见的光标"。

`MOUSE_BAR_FOLLOWS_POINTER` 在新版工具栏下默认 **true**（`MainActivity.java:616`、`:778`）；已存的 `false` 不被覆盖（`MainActivity.java:745` 只在 `preferences.contains(key)` 时复制设备配置）。`mouseCollapsed` 默认仍为 **true**（保留收起机制）。

## 6. 未采用 / 暂缓

- **B（主机 embedded 也发位图 + 透传 `render_mode`/`hidden_reason`）**：会同时扩桌面被控端、native 桥与 Java 接口，本轮暂缓（见 §3）。
- **C（条内触摸板）**：与现状撞三处 —— `SessionControls.drag()` 的 4dp 阈值 + tap→折叠（`:645-705`）、`dragMouseGrip` 的双语义（`RemoteVideoView.java`）、`releaseAll` 的按键残留（`RemoteMouseInput.java:109-119`）；且 `RemoteMouseInput.click` 在 `hasVirtualButton()` 时静默丢点击。按指令不做，用户已定"短点收起、拖动跟随"。
- **`mouseCollapsed` 默认改 false**：不改。收起是现有产品机制。
- **IME 坐标公式**：不改（§2.3）。
- **`pointerRelative` / `supports_relative_mouse`**：不启用。相对移动是"客户端本地累加 + 绝对包"（`moveRelative → mouseInput.move → session.pointer`），与主机能力无关。

## 7. 后续排期（有证据再动）

| 阶段 | 内容 | 前置 |
| --- | --- | --- |
| 2 | 主机 embedded 也编码位图（`gui_application.cpp:3874`）；`shape == 1` 且有位图时优先位图 | 阶段 0 日志证明成因是 2.1 |
| 2' | `render_mode`/`hidden_reason` 透传到 Java | 同上，且需要改 JNI 签名 |
| 3 | 虚拟鼠标条板面手势（阈值、双指、`performClick` 兜底） | 需要先解 `dragMouseGrip` 双语义 |

回归点：双箭头错位（位置节流 16ms + 300ms 回声抑制，`gui_application.cpp:3823-3826`）、蓝牙鼠标掉线导致 `hardwarePointerDevice` 抖动（`:583-600`）引起箭头闪现、旋转后 clamp 贴边、`virtualX` 重建跳点（View 字段，Activity 重建后由 `seedVirtualPointer()` 以宿主指针重新播种）。

## 8. 未决风险

- `rtc_bridge.cpp:78-81` 的去重让"只有 `render_mode` 变化"的情况在 Java 侧不可观测；阶段 0 的日志只能看到 shape/bitmap 的变化时刻。
- 快速移动时本地箭头即时、视频帧有延迟，双箭头可见；能否接受需真机确认。
- 游戏 raw input 下即使放开客户端闸门，画面里也没有真光标可对齐，箭头只是"我推定落点"的提示，文案要说清。
- 边缘工具栏不参与按键车的 `maxX` 上限（`SessionControls.positionMouseBar` 传 `getWidth()-barW-8dp`），条可能停在工具栏命中区之下；属既有行为，未在本轮处理。