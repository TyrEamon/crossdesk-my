# Android 侧边工具栏改造 · 源码调查报告（阶段一）

- 仓库：`https://github.com/TyrEamon/crossdesk-my`（`kunkundi/crossdesk` 的 fork，默认分支 `dev`）
- 本地工作副本：`D:\Desktop\DeepSeek工作区\crossdesk-my`
- 基线提交：`cc26eb5c34`（`[ui] use regular weight for selected display tabs`），工作树干净，无本地改动
- 上游对齐：`compare/dev...TyrEamon:dev` = `identical`，`ahead 0 / behind 0`
- 本阶段性质：**只读调查**。未修改、未提交、未推送任何文件；未编译。
- 调查方式：本地全量 clone（`--filter=blob:none`，`deps/submodules/minirtc` 子模块**未**初始化），逐文件 `read` 核对行号。

> 行号说明：所有 `文件:行` 均基于提交 `cc26eb5c` 的当前内容，可直接 `grep`/`read` 复核。

---

## 0. 结论摘要（先看这段）

1. 现有点击入口是**一个** 54dp 悬浮球（`SessionControls.java:112-127`），它只做两件事：拖动吸附 + 打开一个 3/4 列自适网格面板（`:309-336`）。所有 15 个功能都塞在这个网格里 —— 这正是"按键都在一个悬浮球里不好点"的结构原因。
2. 新增贴边纵向工具栏**可行且侵入面很小**：仓库里已有把独立 View 挂到 `safeArea` 屏幕边缘、再由 `SessionControls` 统一管理的**现成先例** —— 虚拟鼠标条 `SessionControls.attachMouseBar()`（`:198-204`）+ `VirtualMouseBar`（140×68dp）。
3. 首版工具栏的 5 个入口（操作 / 键盘 / 显示器 / 更多 / 收起）**全部能落到已有方法或 `Actions` 接口上**，不需要新增 `Actions` 方法，也不需要碰协议层：
   - 操作 → `openMenu("controls")`（`:281`，需从 `private` 放宽到包内）
   - 键盘 → `toggleKeyboard()`（`:543`，需从 `private` 放宽到包内）
   - 显示器 → `Actions.display()`（`:15`）
   - 更多 → `openMenu("controls")`（同一条）
   - 收起 → 工具栏自身 `setVisibility(GONE)`
4. 预计改动：**新增 1 个文件 ~200 行；修改 2 个文件 ~40-60 行**（`SessionControls.java`、`MainActivity.java`）。不动 `native/`、JNI、MiniRTC、协议头、Manifest。
5. 最大风险不是布局，是**触摸仲裁**：`SessionControls` 没有覆写 `onTouchEvent`，控件矩形外的触摸会自然下传给 `RemoteVideoView.touch()`（`RemoteVideoView.java:826-880`）变成远端点击 —— 反过来，任何"全屏透明可点层"都会吃掉远端操作。工具栏必须只在自身矩形内消费事件。
6. 悬而未决的三件事（需架构师拍板，见 §9）：工具栏挂 `safeArea`（真贴屏幕边）还是挂 `SessionControls` 内（跟着 720dp 居中列走）；面板展开时工具栏是否收起；默认开还是默认关。
7. 构建走 GitHub Actions **可行但有两个硬前提**：fork 的 Actions 目前**未启用**（见 §6.4），且本仓库工作流**没有 `push` 触发器**（`.github/workflows/build-android.yml:3-40`）—— 必须手动 `workflow_dispatch` 或在分支上开 PR 才会构建。

---

## 1. 悬浮球的创建、布局、拖动、展开与收起

### 1.1 身份与字段
- `SessionControls.java:11` 类文档原文：`Safe-area overlay: a draggable 54 dp orb, an adaptive menu and a docked keyboard.`
- `SessionControls.java:13` `final class SessionControls extends FrameLayout`（包私有）
- 关键字段 `:30-76`：`orb`/`orbFace`(`:32`)、`shield`、`menu`、`keyboard`(`RemoteKeyboard`)、`keyboardInsetChanged`、`mouseBar`、`menuScroll`、`menuColumns=3`(`:41`)、`orbDockedLeft`/`orbDragging`/`orbPressed`/`orbHovered`/`orbIdle`、`orbDragX`/`orbY`(`:74-75`)、`hideIdleOrb = () -> setOrbIdle(true)`(`:76`)

### 1.2 创建（构造函数 `:77-136`）
```
keyboard = new RemoteKeyboard(...)                 :80
addView(keyboard, (-1, 44dp, Gravity.BOTTOM))      :81
waiting  居中加载层                                 :83-84
privacyNotice 顶部横幅                              :85-111
orb 54dp 圆形，orbFace 白色 27dp 圆角 + brand 46dp   :112-125
drag(orb, orb, () -> menu == null ? openMenu("controls") : closeMenu())   :126
orbY = ui.dp(17)                                   :127
```
`orb` 的添加方式决定了它的层级：`addView(orb, 54dp)` 之后创建的面板/盾层都在它上面，但 `openMenu()` 末尾会 `orb.bringToFront()`（`:351`）把它顶回去。

### 1.3 布局与吸附
- `layoutOrb()` `:506-511`：`maxX = width - orbWidth`；未拖动时 `left = orbDockedLeft ? 0 : maxX`（左右贴边，不是任意位置）；`top` 夹在 `8dp .. height-orbHeight-8dp`。
- `finishOrbTouch()` `:530-539`：抬手按中心点判左右 `orbDockedLeft = orb.getLeft()+orb.getWidth()/2f < getWidth()/2f`，然后 `layoutOrb()` + `positionPrivacyNotice()`。

### 1.4 拖动（`drag(handle, target, tap)` `:544-609`）
- 阈值：`Math.max(ui.dp(10), ViewConfiguration.get(...).getScaledTouchSlop())`（`:547`）
- `ACTION_DOWN` 记 `originX/originY`、`orbPressed = true`（":578-583"）
- 拖动中 `orbDragX/orbY` 夹在 `bound(..., 8dp, height-orbHeight-8dp)`，并顺手 `closeMenu()`（`:559-565`）
- 抬手 `releaseTouch`→`recycleVelocity`→`resolveLatch`→`if(!moved) v.performClick(); resetOrbIdle(); finishOrbTouch()`（`:596`）
- 类注释说明：`@SuppressLint("ClickableViewAccessibility") // Tap dispatches performClick; dragging is an additional action.`（`:544`）

### 1.5 空闲半缩回（这是"悬浮球体验差"的第二个来源）
- `setOrbIdle()` `:513-520`：`orbFace.animate().translationX(idle ? (orbDockedLeft ? -half : half) : 0).alpha(idle ? 0.5f : 1f).setDuration(160)`
- `updateOrbIdleTimer()` `:521-529`：只有 `isAttachedToWindow() && hasWindowFocus() && !pictureInPicture && menu==null && !orbPressed && !orbHovered` 才 `postDelayed(hideIdleOrb, 3000)`
- 即：**3 秒不动就缩到屏幕外一半并变半透明**，每次想点都得先"请它出来"。

### 1.6 展开 `openMenu(String page)` `:281-352`（`private`）
| 步骤 | 行号 | 说明 |
|---|---|---|
| 前置 | `:282` | `cancelMouseInput(); closeMenu(); menuPage=page` |
| 全屏盾层 | `:284-295` | `shield` 半透明全屏，点击=closeMenu；`dispatchTouchEvent` 里对落在 `mouseBar` 矩形内的 `ACTION_DOWN` 返回 `false` 放行（`:285-293`）——唯一的"放行特例" |
| 面板容器 | `:296-298` | `ui.column()` + `ui.card(menu,18)` + 12dp padding + elevation 12 |
| 头部 | `:299-302` | 「● 已连接」/「画面设置」/「网络状态」+ 返回/关闭 |
| 滚动体 | `:304` | `ScrollView(weight=1)` + `body` |
| 动作表 | `:310-313` | `labels[15] / icons[15] / clicks[15]` |
| 可见性过滤 | `:315-326` | 见 §2.3 |
| 网格构建 | `:327-336` | 行 = `ui.row()`；单元 `52dp` 高、图标 `19dp`、caption 10sp（8-10sp 自动缩放，最多 2 行）、底色 `0xFFF0F0F2`、选中 `0xFFD5E7FF` |
| 状态回填 | `:334` | 记录 `privacyButton/privacyIcon/privacyCaption` |
| 附加块 | `:337-339` | 隐私反馈、传输状态、保存文件按钮 |
| 断开 | `:350` | 红色整宽「断开连接」 |
| 挂载 | `:351` | `addView(menu, (panelWidth(), panelHeight()))` + `orb.bringToFront()` |

### 1.7 收起 `closeMenu()` `:280`（单行）
`dismiss resolutionDialog` → `removeView(menu)` → `removeView(shield)` → 引用置空 → `orb.setContentDescription("展开远程控制菜单")` → `updateOrbIdleTimer()`。

### 1.8 面板几何
- `controlColumns()` `:491`：`height < 400dp && width >= 400dp ? 4 : 3`（横屏宽矮走 4 列）
- `panelWidth(int)` `:492`：4 列 = 380dp；否则 `clamp(280..340, width-160)`，最后 `min(width-16)`
- `panelHeight(int)` `:493-504`：先 `WRAP_CONTENT` 无约束测量拿内容高，再 `min(contentHeight, height-16)`，把 ScrollView 改回 `height=0, weight=1`
- `positionMenu()` `:505`：`x = orbDockedLeft ? orb.getRight()+12dp : orb.getLeft()-12dp-menuWidth`，`y` 夹在 `8dp..height-panelHeight-8dp`

> 对工具栏的意义：面板宽 280–380dp、高度可到 `height-16`，**右侧贴边工具栏一定会被面板覆盖**，所以两者必须互斥（见 §9 决策 2）。

### 1.9 生命周期钩子
- `onMeasure` `:617-632`（写回面板 LayoutParams；键盘展开时同步 `preferredHeight()/bottomInset()`）
- `onLayout` `:634-642`：`keyboardInsetChanged.accept(keyboard.isOpen() ? height-keyboard.getTop() : 0)` → `layoutOrb()` → `positionMenu()` → `positionMouse()` → `positionPrivacyNotice()`
- `constrainPanels()` `:610-616`：`cancelMouseInput()`、列数变了就重开面板、`layoutOrb()`、`requestLayout()`、`positionMouse()`
- `onSizeChanged` `:650` → `post(this::constrainPanels)`（旋转/分屏走这里）
- `onWindowFocusChanged` `:643-647`、`onAttachedToWindow` `:648`、`onDetachedFromWindow` `:649`

---

## 2. 现有功能清单与调用链

### 2.1 动作表（`SessionControls.java:310-313` 原文）
| index | 标签 | 图标 | 点击 |
|---|---|---|---|
| 0 | 键盘 | `keyboard` | `closeMenu(); toggleKeyboard();` |
| 1 | 虚拟鼠标 / 收起鼠标 | `mouse` | `toggleMouse()` `:211` |
| 2 | 相对鼠标 / 绝对鼠标 | `mouse` | `actions.mouse()` |
| 3 | 显示器 | `display` | `actions.display()` |
| 4 | 画面设置 | `sliders` | `openMenu("video")` |
| 5 | 静音 / 声音 | `audio` | `actions.mute()` |
| 6 | 发送文件 | `folder` | `actions.sendFile()` |
| 7 | 网络状态 | `chart` | `openMenu("network")` |
| 8 | Ctrl+Alt+Del | `lock` | `actions.secureAttention()` |
| 9 | 剪贴板 | `clipboard` | `actions.clipboard()` |
| 10 | 隐私屏 | `eye` | `actions.togglePrivacy()` |
| 11 | 游戏模式 / 退出游戏模式 | `gamepad` | `toggleGame()` `:182` |
| 12 | 原生触控 | `mouse` | `toggleNativeTouch()` `:160` |
| 13 | 仅观看 | `monitor_eye` | `toggleViewOnly()` `:170` |
| 14 | 自动旋转屏幕 | `rotate` | `actions.setAutoRotate(!actions.autoRotate()); openMenu("controls");` |

### 2.2 三个子页
- `page="video"`（`:342-348`）：被控端分辨率按钮 + 画面质量（低/中/高）+ 采集帧率（30/60/120/144）+ 画面偏好
- `page="network"`（`:340-341` → `networkPage()` `:432-455`）：`renderNetwork()` `:463-490`，含 `CONNECTION_MODE`/`ENCRYPTION` 行与 SRTP 图标切换（`:487-489`）
- `page="controls"`：上面那张动作网格

### 2.3 可见性与选中态规则（`:315-326`，移植时必须逐条保留）
```
index 13（仅观看）       gameSession == null 时隐藏                    :317
仅观看模式               只保留 index 3,4,5,7,13,14                    :318-319
index 12（原生触控）      gameActive || session==null || !supportsNativeTouch 时隐藏  :320
index 2（相对鼠标）       nativeTouchEnabled() 时隐藏                  :321
游戏模式激活             index <= 2 全部隐藏                           :322
index 8                  需 secureAttentionVisible                    :323
index 10                 需 privacy.desktopAvailable                  :323
index 11、13             插到列表最前面（add(0, index)）               :324
```
选中态 `:329-333`：`index 12 && nativeTouchEnabled` / `index 13 && viewOnly` / `index 14 && autoRotate()` 时 `setSelected(true)` + 蓝底。

### 2.4 典型调用链（验收要看的四条）
1. **键盘**：工具栏/网格 → `toggleKeyboard()` `:543`（`keyboard.bringToFront(); keyboard.toggle();`）→ `RemoteKeyboard.toggle()` `:93` → `open()` `:94-97` / `close()` `:98-102` → `changed.run()` → `SessionControls.requestLayout()` + `positionMouse()`（`:80`）→ `onLayout` 的 `keyboardInsetChanged` → `MainActivity` 把 IME 高度传给 `video.setKeyboardInset()`（`RemoteVideoView.java:351-353`，底部让出 18dp 阻尼）。
2. **显示器**：`actions.display()` → `MainActivity` 的 `selectDisplay()`（`SessionControls.java:621-651` 匿名实现内）。
3. **隐私屏**：`actions.togglePrivacy()` → `session.togglePrivacy()`；回填走 `renderPrivacy()` `:354-378`，可用性来自 `MainActivity.java:1378-1379` 的 `privacy.canLock`/`desktopAvailable`。
4. **虚拟鼠标**：`actions.virtualMouse()` → `virtualMousePreference.toggle()` → `MainActivity` 调 `controls.setVirtualMouseVisible()`，真正定位在 `positionMouse()` `:214-228`。

---

## 3. `SessionControls.Actions` 接口与复用方式

`SessionControls.java:14-29`（15 个抽象方法 + 5 个 default）：
```
disconnect()  display()  clipboard()  key(int)  chord(int,int[])  shortcut(int)  text(String)
mute()  mouse()  virtualMouse()  autoRotate()  setAutoRotate(boolean)
videoSettings(int,int)  retryVideoSettings()  sendFile()  saveFile()  secureAttention()
default: layoutTextEnabled()  textEdit(int,String)  displayResolution(RemoteDisplayResolutions.Mode)
         releasePhysicalKeys()  togglePrivacy()
```
实现位置：`MainActivity.java:621-651` 的匿名类（唯一实现处）。

**结论**：工具栏 5 个入口所需能力全部已存在（`display()`, `openMenu("controls")`, `toggleKeyboard()`），因此 **`Actions` 接口零改动**。这是"最小侵入"的核心依据 —— 不需要新增接口方法、不需要改 `MainActivity` 的业务逻辑，只在构造处多传一个偏好/多调一次 `attachEdgeToolbar()`。

---

## 4. 新增独立侧边工具栏的可行性

### 4.1 已有先例：虚拟鼠标条
`attachMouseBar(FrameLayout safeArea, int controlsIndex, VirtualMouseBar bar)` `:198-204`：
```java
safeArea.addView(bar, controlsIndex,
    new FrameLayout.LayoutParams(ui.dp(VirtualMouseBar.WIDTH_DP), ui.dp(VirtualMouseBar.HEIGHT_DP),
                                 Gravity.TOP | Gravity.LEFT));
drag(bar.dragHandle, bar, null);   // 复用同一套拖动
```
`MainActivity.java:652-655` 里的调用链：
```java
controls.setVirtualMouseVisible(virtualMousePreference.visible());
controls.attachGamePad(session, video, sessionDefaults);
video.videoBottomChanged = controls::videoBottomChanged;
controls.attachMouseBar(safeArea, safeArea.indexOfChild(root), new VirtualMouseBar(ui, video.mouseInput));
```
→ **"外部 View 挂到 safeArea、由 SessionControls 管位置与显隐"这条路是作者自己走通的**，工具栏照抄即可。

### 4.2 视图层级（实测，`MainActivity.java:190-193, 615-620, 651`）
```
canvas : FrameLayout                       (:190)
└── safeArea : FrameLayout                 (:191)
    ├── video : RemoteVideoView  (index 0) (:615-620)
    ├── root  : ui.pageColumn(dark?0:720)  (:193, Gravity.TOP|CENTER_HORIZONTAL)
    │   └── controls : SessionControls (-1,-1) (:651)
    │       ├── keyboard : RemoteKeyboard (BOTTOM,44dp)
    │       ├── waiting
    │       ├── privacyNotice
    │       ├── orb (54dp)
    │       ├── gamePad : GamePadView (index 0, 全屏，游戏模式时)
    │       ├── menu (+ shield)
    │       └── VirtualMouseBar?  ← 不是这里
    └── VirtualMouseBar : LinearLayout (index=indexOfChild(root), 140×68dp, TOP|LEFT)  (:198-204)
```
两个要点：
1. `root` 是**居中且最大 720dp 宽**的列（`dark ? 0 : 720`）——平板上 `root` 两侧留白，而 `safeArea` 是真屏幕边缘。想让工具栏"贴屏幕边"，必须挂 `safeArea`。
2. `addView(bar, indexOfChild(root), ...)` 把鼠标条插在 `root` **之前**（z 更低），工具栏若同样插在之前会被 `root` 及其内部的 `video` 覆盖 **在平板侧边不会显示**？—— 不，`root` 居中窄，栏在留白区，视觉上不重叠；但**层级顺序决定触摸谁先收到**，工具栏必须插在 `root` 之后（`index+1` 或直接 `addView`），否则留白区也点不到。

### 4.3 触摸透传机制（决定方案能不能成立）
- `SessionControls` **没有覆写** `onTouchEvent`/`onInterceptTouchEvent` → 默认 `FrameLayout` 行为：子 View 未消费的事件不落到自己身上，会继续交给下面的兄弟（`video`）。
- `RemoteVideoView.touch(MotionEvent)` `:826-880` 是唯一的总入口：`isMouse()` 走硬件鼠标，原生触控分支 `:835-839`，否则单指 `gestures.onTouchEvent`（`:869-872`，仅观看模式不转发）/ 双指 `updateMultiFingerGesture`（`:866-868`）；`onTouchEvent` `:1095` 转调 `touch`。
- 唯一"故意穿透"的代码：`shield.dispatchTouchEvent` 里对 `mouseBar` 矩形放行（`SessionControls.java:285-293`）。
- **因此**：工具栏作为独立 View，只要自身 `clickable` 且按钮填满矩形，点击自然被消费，栏外空白区域（栏的 padding）也不该设 `clickable`，事件会穿透到远端；绝不能加全屏透明层。

### 4.4 结论
可行。推荐做法：**镜像 `attachMouseBar`**，新增 `attachEdgeToolbar(FrameLayout safeArea)`，但挂载索引用 `indexOfChild(root)+1`（压在上面），显隐/避让由 `SessionControls` 统一调度（`onLayout`/`constrainPanels`/`setPictureInPicture`/`openMenu`/`closeMenu`）。

---

## 5. 键盘 / 虚拟鼠标 / 游戏模式 / 画中画 / 横竖屏 / 触摸事件的关系

### 5.1 键盘（`RemoteKeyboard.java`，342 行）
- `final class RemoteKeyboard extends LinearLayout` `:20`；构造 `:46-71`（`setVisibility(GONE)`、`setClickable(true)`、`RemoteKeyboardInput editor`、`RemoteShortcutPanel shortcutPanel`、44dp header `:54-57`）
- `isOpen()` `:81`；`bottomInset()` `:84`（`opened && !computer ? imeHeight : 0`）；`preferredHeight()` `:92`（`44dp + (computer ? keyAreaHeight() : 0)`）
- `updateInsets(int height, boolean visible, int navigation)` `:143-156`：`imeHeight = SDK>=30 ? max(0,height) : 0`；只有 `visible && height > 80dp` 才记忆高度；IME 收起且原为可见时主动 `close()`
- 与 `SessionControls` 的耦合点：`:80-81` 固定 44dp 高、`Gravity.BOTTOM`；`:542` `keyboardInsets(...)`；`:540-543` `closeKeyboard/resetKeyboardContext/toggleKeyboard`；`:627-631` `onMeasure` 里同步 `preferredHeight/bottomInset`；`:636` `onLayout` 里回报 `keyboardInsetChanged`
- **对工具栏的影响**：键盘从底部升起、最高可到 `44dp + keyArea`；工具栏若也走底部（竖屏方案），底边必须让出 `keyboard.getTop()`。右侧纵向方案天然不受键盘影响，只需保证栏底不越过 `keyboard.getTop()`。

### 5.2 虚拟鼠标条（`VirtualMouseBar.java`）
- `final class VirtualMouseBar extends LinearLayout` `:20`；`WIDTH_DP = 140, HEIGHT_DP = 68` `:21`；内含 `dragHandle`、`WheelKey`、`highlight()` `:124`、`cancelInput()` `:134`
- 定位在 `SessionControls.positionMouse()` `:214-228`：`gameVideo.positionMouseBar(mouseBar, getWidth()-dp(140+8), maxY)`，随后 `RemoteVideoView.positionMouseBar()` `:92-105` 会 `viewport.clearMouseBarAdjustment()/constrainOffset()` 再 `applyViewport()`
- 显隐：`VirtualMousePreference.shown(mouseVisible, gameActive, pictureInPicture, waiting可见)`
- **冲突点（重要）**：鼠标条贴右边缘 140dp 宽。工具栏贴右 56–64dp 就会与之**重叠**。最小修法：`positionMouse()` 里把 `maxX` 减掉工具栏宽度（`getWidth() - dp(140+8) - toolbarWidth - dp(8)`）。这是必须一起改的一行，否则两个控件互相压。

### 5.3 游戏模式
- `setGameActive(boolean)` `:188-197`：`GamePadView` 以 `index 0` 全屏加入；`gameActive=true` 时网格隐藏 `index<=2`（`:322`）
- `gameModeActive()` `:149` → `MainActivity.useLayoutText()` `:1411-1413` 也据此切输入模式
- **对工具栏**：游戏模式下建议整体隐藏（`GamePadView` 已覆盖全屏，工具栏会挡住虚拟摇杆）。

### 5.4 画中画 / 仅观看 / 后台
- `setPictureInPicture(boolean)` `:206-210`：`cancelMouseInput(); closeMenu(); closeKeyboard(); setVisibility(pictureInPicture ? GONE : VISIBLE)` —— 工具栏跟随 `GONE` 即可（因为是 `SessionControls` 的子/受管 View，天然继承）
- `toggleViewOnly()` `:170-181`：`releasePhysicalKeys()` → `closeMenu(); closeKeyboard()` → `session.setViewOnly` → `updateGestureExclusion()`。仅观看下工具栏的"键盘/操作"必须禁用或隐藏

### 5.5 横竖屏 / insets
- 列数 `controlColumns()` `:491` 随宽高切换 4/3
- `MainActivity.java:194-201`：`dark && SDK>=30` 才给 `safeArea` 加 padding；同时把 `ime.bottom - bars.bottom` 与 `bars.bottom` 传给 `controls.keyboardInsets`
- 旋转/分屏 → `onSizeChanged` `:650` → `constrainPanels()` `:610-616` → 重排
- 导航栏手势区：`RemoteVideoView.updateGestureExclusion()` `:229/:452-486`，`MainActivity.applySystemBars()` `:207-...` 调 `setSessionGestureExclusion`

### 5.6 键鼠事件仲裁（`MainActivity.java`）
- `onGenericMotionEvent` `:1383-1388`：`controls.acceptsTouchpadScroll() && video.forwardRawTouchpadScroll(event)` 才消费
- `acceptsRemoteKeys()` `:1390-1394`；`syncKeyboardCapture()` `:1396-1409`（SDK 36+ 键盘捕获，`controls.menuOpen()` 时**不**捕获）
- `dispatchKeyEvent` `:1415+`：BACK 等；`menuOpen()` 时交系统

---

## 6. 编译环境、依赖与 APK 构建

### 6.1 工程事实（`apps/android/`）
| 项 | 值 | 出处 |
|---|---|---|
| namespace / applicationId | `cn.crossdesk.mobile` | `app/build.gradle` |
| compileSdk | `36`（minorApiLevel 1，即 36.1） | 同上 |
| minSdk / targetSdk | 26 / 36 | 同上 |
| NDK | `28.2.13676358` | `ndkVersion` |
| ABI | 仅 `arm64-v8a` | `abiFilters` |
| Java | 17 | `compileOptions` |
| 版本号来源 | `gradle.properties` 的 `crossdeskVersionCode=7` / `crossdeskVersionName=1.7.8` | `build.gradle` |
| Gradle | 9.9.0-all + 固定 sha256 | `gradle/wrapper/gradle-wrapper.properties` |
| 根工程 | `CrossDeskAndroid`，仅 `:app`，`FAIL_ON_PROJECT_REPOS` | `settings.gradle` |
| 依赖 | `androidx.test:runner:1.7.0`、`androidx.test.ext:junit:1.3.0` | `app/build.gradle` |
| 测试源集 | `../test/android/java`、`../test/android/assets` | `sourceSets` |

### 6.2 `preBuild` 三个必需任务（缺一即失败）
1. `buildMiniRtc`：`Exec commandLine 'python3','scripts/build_native.py'`，注入 `ANDROID_HOME`
2. `generateNotices`：`python3 scripts/generate_notices.py` → `build/generated/notices`
3. `generateCursorResources`：`python3 ../../scripts/generate_mobile_cursors.py android <out>` → `build/generated/cursors/res`

### 6.3 本机环境实测（构建阻断点，全部为真实检测结果）
```
java / gradle / adb / xmake        : MISSING
ANDROID_HOME / ANDROID_SDK_ROOT / JAVA_HOME : 空
%LOCALAPPDATA%\Android\Sdk         : 不存在
python                             : 仅 3.8（README 要求 3.9+；build.gradle 调的是 'python3'，Windows 无此名）
apps/android/scripts/build_native.py:33-35 : 无 $ANDROID_HOME/ndk/28.2.13676358 时 SystemExit
```
→ 本机直接 `gradlew assembleDebug` 必失败，需要在真机环境补 JDK17 + SDK 36.1 + BuildTools 36.0.0 + NDK 28.2 + Xmake 3.1.1（约 4–6 GB）。**因此改走 GitHub Actions（用户于 m00628 指定）。**

### 6.4 GitHub Actions 现状（实测）
- 工作流文件：`.github/workflows/build-android.yml`（324 行），`name: Build Android`，`runs-on: ubuntu-24.04`，`timeout-minutes: 120`，`permissions: contents: read`
- **触发器只有三个**（`:3-40`）：`workflow_dispatch`（输入 `patch`，默认 `"0"`）、`workflow_call`（输入 `source_tag`）、`pull_request`（路径过滤含 `apps/android/**`、`libs/wire/**`、`deps/submodules/minirtc`）
- **没有 `push`** → 推分支不会自动构建；必须手动 dispatch（可选任意分支）或开 PR 触发
- fork 现状：`GET /repos/TyrEamon/crossdesk-my/actions/workflows` 返回**空列表** → **该 fork 的 Actions 未启用**（`/actions/permissions` 需 admin 权限，401）。用户需在网页 Actions 页点一次 "I understand my workflows, go ahead and enable them"
- 子模块：`.gitmodules` 只有一条 `deps/submodules/minirtc → https://github.com/kunkundi/minirtc.git`；本地 clone 未 init（目录空）。CI 里 `checksout` 用 `submodules: recursive` 自动拉上游公开仓库，**不受 fork 影响**
- 版本解析：`apps/android/scripts/release_version.py:11-45`。无 tag 时 `versionName = crossdeskVersionName`（1.7.8），`patch!=0` 追加 `-<patch>`；`artifact_version = v<versionName>-<Asia/Shanghai 当天>`。`patch=0` → `v1.7.8-YYYYMMDD`，与 `verify_apk.py` 的 `package_version` 推导（`:261-262`）自洽
- 产物（`:311-324`）：`crossdesk-android-arm64-debug-<version>`（保留 14 天）、`crossdesk-android-arm64-unsigned-<version>`；debug 用 **CI 临时 debug key**（步骤摘要原文："ephemeral CI debug key; it is for testing and may require uninstalling an existing build"）
- 校验环节：`:app:assembleDebug` + `:app:assembleRelease`（`:228-248`，遇 Gradle 429 自动重试 3 次）→ `test/verify_apk.py` + `apksigner verify`（`:257-268`）→ 打包改名（`:278-309`）

### 6.5 构建路线（三条，按代价排序）
1. **fork 上手动 dispatch（推荐）**：启用 Actions → Actions → Build Android → Run workflow → 分支选 `dev` 或 `feat/...` → `patch=0`。零本地依赖、免费额度足够；首次要装 SDK/NDK/Xmake 并编译 MiniRTC，**估计 30–60 分钟**（超时上限 120），缓存命中后估计 10–20 分钟（缓存键见 `:114`、`:147-157`）。
2. **开 PR 到 `dev`**：走 `pull_request` 触发器，`paths` 命中 `apps/android/**` 即自动构建，同样产出两个 artifact。
3. **本地自建**：补 JDK17 + SDK 36.1 + BT 36.0.0 + NDK 28.2 + Xmake 3.1.1 + Python 3.13，约 4–6 GB 下载；`scripts/build_native.py` 里 `'python3'` 需在 PATH 里有 `python3`（Windows 可装 Python Launcher 或用 WSL）。

### 6.6 输出与签名注意
- debug APK 路径：`apps/android/app/build/outputs/apk/debug/app-debug.apk`（`README.md:104`）
- release 默认未签名（`README.md:110`），需 `apksigner sign --ks`
- **签名不同 = 无法覆盖安装官方版**，必须先卸载官方版；卸载会清掉本地保存的连接记录与密码（`README.md:153`）。→ 建议阶段二加一步：用固定 keystore（base64 secret）签 debug/自签 release，避免每轮 CI 生成新临时密钥导致反复卸载

---

## 7. 拟改 / 新增文件与最小侵入方案

### 7.1 文件级计划
| 文件 | 类型 | 具体位置 | 理由 |
|---|---|---|---|
| `apps/android/app/src/main/java/cn/crossdesk/mobile/SessionEdgeToolbar.java` | **新增**（~200 行） | — | 纯展示 + 回调；只做 5 个按钮、垂直排布、贴边、长按可拖；不含任何会话/网络逻辑 |
| `SessionControls.java` | 修改 | 字段区 `:30-76` 加 `edgeToolbar`；构造 `:77-136` 末尾 `attachEdgeToolbar` 入口；`onLayout` `:634-642` 加 `layoutEdgeToolbar()`；`constrainPanels` `:610-616` 重排；`setPictureInPicture` `:206-210` 联动隐藏；`openMenu`/`closeMenu` `:280-281` 互斥；`positionMouse` `:214-228` 让出栏宽；`openMenu` `:281`、`toggleKeyboard` `:543`、`drag` `:544` 去掉 `private` | 5 处小改，逻辑仍集中在原有调度点 |
| `MainActivity.java` | 修改 | `:621-651` 构造处传偏好；`:652-655` 加 `controls.attachEdgeToolbar(safeArea)`；新增偏好读取/写入（2-3 个 key） | 复用现有装配段，不加新界面分支 |
| `LocalizationKeys.java` + `res/values*/strings.xml` | 视文案而定 | 新增 `"操作"`/`"收起"`/`"更多"` 三条；`"显示器"`(`:158`)、`"键盘"`(`:299`)、`"更多操作"`(`:404`) 可复用 | `L10n.tr()` 查不到 key 会**原样返回 key**（`L10n.java`），12 个 locale 目录各 445 条，新增一条 = 12 处 strings.xml + 1 行映射 |
| **不改** | — | `apps/android/native/**`、`mobile_controller_protocol.h`、`MiniRTC` 子模块、`AndroidManifest.xml`（除非新增主题资源） | 任务书红线 |

### 7.2 推荐 API 形状（供架构师评审，非最终）
```java
// SessionEdgeToolbar.java —— 新文件
final class SessionEdgeToolbar extends LinearLayout {
    interface Listener {
        void onControls();   // -> SessionControls.openMenu("controls")
        void onKeyboard();   // -> SessionControls.toggleKeyboard()
        void onDisplay();    // -> Actions.display()
        void onMore();       // -> SessionControls.openMenu("controls")
        void onCollapse();   // -> setVisibility(GONE) / 交回悬浮球
    }
    SessionEdgeToolbar(MobileUi ui, Listener listener, boolean dockRight) { ... }
    void refresh(boolean viewOnly, boolean gameActive, boolean pictureInPicture) { ... }
}
```
```java
// SessionControls.java —— 只加"调度"，不加业务
void attachEdgeToolbar(FrameLayout safeArea) {
    edgeToolbar = new SessionEdgeToolbar(ui, new Listener() {
        public void onControls() { openMenu("controls"); }        // :281 改包内可见
        public void onKeyboard() { toggleKeyboard(); }            // :543 改包内可见
        public void onDisplay()  { ... actions.display() 走既有实现 }
        public void onMore()     { openMenu("controls"); }
        public void onCollapse() { edgeToolbar.setVisibility(GONE); }  // 或回退到悬浮球
    }, dockRight);
    safeArea.addView(edgeToolbar, new FrameLayout.LayoutParams(dp(60), WRAP_CONTENT, TOP|RIGHT));
}
```
> `actions` 目前是 `SessionControls` 构造参数（`new SessionControls(this,ui,video::setKeyboardInset,actions)`），工具栏在 `SessionControls` 内部，可直接持有同一个 `actions` 引用 —— 无需把 `Actions` 暴露给 `MainActivity` 之外。

### 7.3 尺寸与视觉（对齐任务书 §3 与 UU 参考图）
- 栏宽 56–64dp；按钮≥48×48dp；图标 20–24dp（`ui.size(22,22)`）；标签 10–12sp，`setMaxLines(1)` + 自动缩放
- 底色复用 `ui.background(0xCC1B1B1E /* 深色半透明 */, 14)`；选中态可借 `0xFFD5E7FF` 反白
- 图标只能从 `MobileUi.Icon` 已有名字里选：`settings/envelope/history/back/rotate/refresh/close/arrow/keyboard_hide/gamepad/keyboard/display/monitor_eye/sliders/audio/mouse/folder/chart/lock/key/unlock/clipboard/eye/eye_off`
  - 操作 → `sliders`；键盘 → `keyboard`；显示器 → `display`；更多 → `arrow` 或自绘三点；收起 → `keyboard_hide`
  - **注意 `switch(name)` 无 `default` 分支**（`MobileUi.java:104`），写错名字会画出空图标而不是报错

---

## 8. 风险清单（按严重度）

| # | 风险 | 触发条件 | 缓解 |
|---|---|---|---|
| R1 | **触摸误吃 / 误透**：栏内点不到，或栏外点被吃掉/双发 | 栏设成 `clickable`、加了全屏透明层、或按钮间空隙过大 | 只在按钮上 `setOnClickListener`；栏容器不设 clickable；栏外空白不扩边；对照 `RemoteVideoView.touch()` `:826-880` 验证远端点击仍到达 |
| R2 | **与虚拟鼠标条重叠**（140×68dp 都在右边缘） | 工具栏贴右 | `positionMouse()` `:214-228` 的 `maxX` 减去栏宽；或首版默认贴左 |
| R3 | **面板展开时被 shield 挡住 / 点击丢失** | `openMenu()` 建了全屏 shield（`:284-295`），只给 `mouseBar` 放行 | 面板展开即隐藏工具栏（`openMenu`/`closeMenu` 互斥）；不要去扩展 shield 的放行白名单 |
| R4 | **键盘 / IME 高度冲突** | 竖屏底部方案、或栏底越过 `keyboard.getTop()` | 栏高夹在 `safeArea` 高度内；竖屏可切底部横条并让出 `keyboard.bottomInset()` |
| R5 | **状态不同步**（"点了没反应"） | 仅观看/游戏/原生触控状态变化后未 `refresh()` | 在 `toggleViewOnly` `:170`、`setGameActive` `:188`、`refreshTouchCapability` `:164` 之后统一调 `edgeToolbar.refresh(...)` |
| R6 | **与 3 秒半缩回冲突** | 悬浮球与常驻栏并存时视觉混乱 | 二者互斥（开栏则球隐藏/或球只做菜单开关）；`updateOrbIdleTimer()` `:521` 里把 `edgeToolbar` 可见作为"不进入 idle"的条件之一 |
| R7 | **PiP / 后台残留** | PiP 只 `setVisibility(GONE)`（`:209`） | 工具栏若挂 `safeArea` 必须自己跟着 `GONE`，不能只靠父容器 |
| R8 | **上游 rebase 冲突** | `SessionControls.java` 上游活跃（`cc26eb5c` 就是 UI 提交） | 新增文件承载 90% 代码；对上游文件只做"加几行调用"，不重排既有代码 |
| R9 | **本地无法自验** | 无 JDK/SDK/NDK/Xmake | 走 Actions（§6.5）；真机行为（触摸/IME/触感）必须在 `assembleDebug` 产物上人工验证 |
| R10 | **字号放大/无障碍** | `MobileUi` 字号硬编码 | 标签 `setMaxLines(1)` + `setAutoSizeTextTypeUniformWithConfiguration(8,12,1,SP)`，参照 `:331` 的写法 |
| R11 | **新增文案成本** | `L10n.tr()` 缺 key 时返回 key 本身 | 优先复用 `显示器/键盘/更多操作`；确需新词再补 12 个 locale（或先只补 `values` 与 `values-b+zh+Hans`，其余留英文回退） |

---

## 9. 待架构师拍板的三个决策（不拍板无法定实现）

1. **工具栏挂载位置**：推荐挂 `safeArea`（真屏幕边，镜像 `attachMouseBar` `:198-204`），副作用是平板/宽屏上会脱离居中的 720dp 控制列，需要自己处理 insets（`MainActivity.java:194-201` 目前只给 `safeArea` 加 padding，天然可用）。备选：挂 `SessionControls` 内，跟着 720dp 列走，代码更少但**不是真贴边**。
2. **面板展开时工具栏的处置**：推荐**收起/隐藏**（与任务书"新旧入口互斥"一致，避开 R3）。备选：保留并置灰，但要扩 shield 放行逻辑（风险更高）。
3. **默认开关**：推荐首版"侧栏默认开、悬浮球保留但只在菜单关闭时半缩回"；`SharedPreferences` 只加 2 个 key（`edgeToolbarEnabled`、`edgeToolbarDock`），避免污染现有配置。

---

## 10. 验收自测清单（阶段二用，来自任务书 §6）

| # | 用例 | 验证方式 |
|---|---|---|
| 1 | 工具栏 5 个入口各点一次，与悬浮球菜单同名项行为一致 | 真机对比操作 |
| 2 | 键盘按钮一击开合，IME 高度变化后画面不被遮挡 | 真机 + `getTop()` 日志 |
| 3 | 仅观看模式下无键盘/操作入口 | 真机 |
| 4 | 显示器切换 / 画面设置 / 剪贴板 / 文件 / 隐私屏 / 声音 / 网络 / 断开全部可达 | 真机逐项 |
| 5 | 栏外触摸仍传给远端，栏内不误点 | 连接真机远程后点击边缘 |
| 6 | 长按拖拽、双指缩放、滚动与远端手势不误触发 | 真机 |
| 7 | 横竖屏切换、刘海屏、分屏、IME 升降、虚拟鼠标开关、游戏模式、PiP 均不重叠 | 真机矩阵 |
| 8 | 构建通过：`./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug` | CI（`build-android.yml` 已含 assembleDebug/Release，需另加 androidTest/lint） |
| 9 | 自签 APK 不覆盖官方包；如需卸载，先确认连接记录与密码的影响 | 安装前告知 |

---

## 11. 本报告的"已核实 / 未核实"边界

**已核实（本地文件或 GitHub API 实测）**：全部行号引用的代码、`actions` 接口签名、视图层级、Actions 工作流步骤、fork 状态（`identical`、Actions 未启用）、本机工具链缺失、`L10n` 行为、12 个 locale 目录与 445 条字符串。

**未核实（不得当作结论）**：
- 未编译、未运行、未在真机验证任何触摸/布局行为；§8、§10 的具体表现为**基于代码的推断**。
- 未查看 `GamePadView.java`、`RemoteShortcutPanel.java`、`HomeLayout.java` 的内部实现细节。
- 未确认 `privacy.desktopAvailable` 与 `secureAttentionVisible` 在真机上的实际取值。
- CI 首次构建耗时、artifact 体积为**估计值**，未实跑。