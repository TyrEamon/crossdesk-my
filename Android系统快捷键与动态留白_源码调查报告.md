# CrossDesk Android 控制端 — 系统快捷键链路 / 平台兼容 / 动态留白布局调查报告

调查对象：`TyrEamon/crossdesk-my`，基线 `dev`（`cc26eb5c34`）。
范围：只读源码调查。**本阶段未修改任何代码。**
配套文档：`Android侧边工具栏_源码调查报告.md`、`Android远程画面留白_源码调查报告.md`。

本次回答五个问题：① 快捷键发送机制 ② 组合键释放机制 ③ 被控端跨平台兼容性
④ 四个固定入口如何复用现有能力 ⑤ 左侧性能数据从哪来、留白不够时怎么排。

---

## 1 结论先行

1. **不需要新增协议。** 客户端已有完整的"发组合键"通道：`Actions.chord(int,int[])` → `NativeSession.chord()` → JNI `nKey()`，一次调用在下行链路上是**原子有序**的（同一 RTC 任务内按下全部修饰键 → 按主键 → 抬起主键 → 逆序抬起修饰键），中途异常也会走 `finally` 释放。
2. **"显示桌面"在 Windows 上已经作为预置项存在**：`RemoteShortcuts.items()` 里 `preset("desktop","显示桌面",os,"system",68,91)` 即 Win+D（`RemoteShortcuts.java:55`）。可直接复用同一组常量，不必另造。
3. **"展开所有窗口"（Win+Tab）没有预置**，且**只有 Windows 有对应物**；macOS 对应 Mission Control（Ctrl+↑），Linux 视桌面环境而定。硬套 Win 键码到非 Windows 目标会变成"别的命令"（Cmd+D = Finder 复制、Super+D 视 DE 而定），所以必须按 `hostPlatform` 分派，无对应物的平台**隐藏按钮**而不是发一个近似键。
4. **左侧性能数据全部现成**：`RemoteNetworkStatistics.Snapshot` 已含 fps / 分辨率 / 画面延时 / RTT / 收发码率 / 丢包率 / 连接方式，且**由 1 Hz 定时器驱动**（`NativeSession.java:101-107`，`postDelayed(this,1000)`），无需新定时器、无新网络交互。
5. **留白够不够是可以算出来的**：横屏 16:9 远端在 2400×1080@3x 上左右各 240px（80dp），右侧放 64dp 栏**刚好**；左侧 HUD 只有 80dp 宽，必须用"短格式无标签"版式，并按留白宽度分 5 行 / 4 行 / 3 行三档降级。竖屏左右留白≈0，只能切底部横向条或收成手柄。

---

## 2 快捷键发送机制（从按钮到被控端操作系统）

### 2.1 调用链（全部为现有代码）

| 环节 | 位置 | 说明 |
|---|---|---|
| UI 入口（现有） | `RemoteKeyboard.java:134-137` `sendShortcut(Item)` | `if(!opened||switching||!item.platform.equals(hostPlatform)||!prepareShortcut())return;` 然后 `if(item.service) actions.secureAttention(); else actions.chord(item.key,item.modifiers);` |
| Actions 契约 | `SessionControls.java:16` | `void chord(int code,int[] modifiers); void shortcut(int code);` |
| 实现 | `MainActivity.java:629` | `public void chord(int code,int[] modifiers){sendKeyChord(code,modifiers);}` |
| 组装 | `MainActivity.java:1082-1088` | 见 2.2 |
| 会话层 | `NativeSession.java:410-422` | `chord(code,addedModifiers,releaseKey)`，见 2.3 |
| 线缆 | JNI `nKey(handle,code,down)` | `key_code` 为**Windows VK 码**作为跨平台规范 ID |
| 被控端 | `apps/desktop/src/platform/windows/input/keyboard/keyboard_capturer.cpp:568-583` | `SendKeyboardCommand(key_code,is_down,scan_code,extended)` → `BuildWindowsKeyboardInput` → `SendInputOnUserDesktop` |

### 2.2 `sendKeyChord` 的两个关键判断

```java
// MainActivity.java:1082-1088
private void sendKeyChord(int code, int... modifiers) {
    if (!ready || session == null) return;
    // Capture ownership on the input thread before queuing the chord on RTC.
    int[] addedModifiers = Arrays.stream(RemoteShortcuts.normalize(modifiers))
            .filter(modifier -> !physicalKeyboard.isHeld(modifier)).toArray();
    session.chord(code, addedModifiers, !physicalKeyboard.isHeld(code));
}
```

- `normalize()`（`RemoteShortcuts.java:42`）把修饰键收敛到合法集合 `{17 Ctrl, 16 Shift, 18 Alt/Option, 91 Win/Cmd/Super}`（`:15-16`）并去重、排序固定。
- **已在物理键盘上按住的修饰键不会被重复按下**（`filter(!isHeld)`），因此"用户自己按住 Win 再点按钮"不会产生第二次 key-down。
- 第三个参数 `releaseKey = !isHeld(code)`：如果主键正被物理按住，则不替用户抬起。
- 另有一个便捷入口：`MainActivity.java:1089` `private void shortcut(int code){sendKeyChord(code, hostPlatform.equals("macos")?0x5B:0x11);}` —— 这是"复制/粘贴"这类 Ctrl/Cmd+字母 的通道，**不适合本需求**（它固定带一个修饰键，无法表达 Win+Tab 之外的 Ctrl+↑）。

### 2.3 `NativeSession.chord` 的原子性

```java
// NativeSession.java:410-422
void chord(int code, int[] addedModifiers, boolean releaseKey) {
    if (viewOnly || closed || !connected) return;
    execute(() -> {
        if (!connected) return;
        try {
            for (int modifier : addedModifiers) nKey(handle, modifier, true);
            nKey(handle, code, true);
        } finally {
            if (releaseKey) nKey(handle, code, false);
            for (int i = addedModifiers.length - 1; i >= 0; i--) nKey(handle, addedModifiers[i], false);
        }
    });
}
```

要点：

- 整串按键在**同一个 `execute()` 任务**里，不会与其它鼠标/键盘事件交错 → 不会被用户同时输入打散成"Win 按下→Tab 被别的键插队"。
- `finally` 保证异常也会补齐 up 事件，不制造远端卡键。
- `viewOnly` 直接 return（`:411`）→ **仅观看模式点这两个按钮没有任何效果**，UI 必须隐藏入口（`SessionControls.java:318-319` 已是同一套可见性处理方式）。
- 主键 `code` 只发一次 down/up，即"点按"语义，不是"长按"。

### 2.4 发送前的文本态保护

`RemoteKeyboard.java:124-127`：

```java
private boolean prepareShortcut(){
    if(computer)return true;
    if(editor.hasPendingComposition()){Toast.makeText(...,L10n.tr("请先选词或取消组词"),...).show();return false;}
    return editor.prepareShortcut();
}
```

当前有未上屏的组词时，发系统快捷键会先被打断并提示。新增的"显示桌面/展开所有窗口"若在键盘打开状态下可点，**必须走同一道闸**，否则会把半截组词发过去。

---

## 3 组合键释放机制

释放分三层，互不重叠：

1. **本次 chord 自己按下的修饰键**：`NativeSession.chord` 的 `finally` 逆序抬起（`:419`），只针对 `addedModifiers`，不动用户物理按住的键。
2. **物理键盘持有的键**：`RemotePhysicalKeyboard` 维护 `held` 集合（`isHeld` `:38`），`releaseAll()`（`:126-130`）→ `releaseUnowned()`（`:132-135`）**逆序**逐码发 key-up；`releaseDevice(int)`（`:118-122`）在输入设备拔出时按 device 清理。
3. **统一收口**：`MainActivity.releaseKeys()`（`:1458`）→ `physicalKeyboard.releaseAll()`；被 `onPause`（`:1606`）、断线清理（`:670`）、会话重建（`:1117`）、`applySystemBars`/权限切换（`:1359`、`:1476`、`:1489`）等调用。`Actions` 里也暴露了 `releasePhysicalKeys()`（`:625`），供菜单里的"释放全部按键"使用。

对本需求的推论：

- 工具栏按钮**只会释放它自己按下的键**，不引入卡键风险；用户按住 Win 再点"展开所有窗口"时，Win 由用户自己抬起。
- 建议在"操作"二级面板里保留一个 **「释放所有按键」** 项（直接调 `actions.chord` 之外的 `releasePhysicalKeys()`），作为极端情况（远端卡键）的人工逃生口；顺带把 `Actions.key(int)`（`:627`）暴露给"仅发一个键"的场合（如 Linux GNOME 的 Super 单键）。

---

## 4 被控端跨平台兼容性

### 4.1 线缆码是 Windows VK，被控端各自翻译

| 目标平台 | 翻译表 | 证据 |
|---|---|---|
| Windows | 直接用 VK → `SendInput` | `keyboard_capturer.cpp:568-573`、`windows_input_injector.cpp:96-115` |
| macOS | `vkCodeToCGKeyCode` | `apps/desktop/src/device_controller/keyboard_converter.h:15` |
| Linux X11 | `vkCodeToX11KeySym` | 同上 `:257`，`keyboard_capturer.cpp:34` |
| Linux Wayland | `ResolveLinuxEvdevKeycodeFromWindowsKey` + keysym 兜底 | `keyboard_capturer_wayland.cpp:581-604` |

关键映射实测（同一张表）：

| VK | 含义 | macOS CGKeyCode | X11 keysym |
|---|---|---|---|
| `0x5B` (91) | Left Win | `0x37` = kVK_Command（`:133`） | `0xFFEB` = XK_Super_L（`:373`） |
| `0x44` (68) | D | `0x02` = kVK_ANSI_D（`:20`） | `0x0044` = XK_D（`:262`） |
| `0x09` (9) | Tab | `0x30` = kVK_Tab（`:75`） | `0xFF09` = XK_Tab（`:317`） |
| `0x26` (38) | Up | `0x7E` = kVK_UpArrow（`:87`） | `0xFF52` = XK_Up（`:331`） |
| `0x7A` (122) | F11 | `0x67` = kVK_F11（`:67`） | `0xFFC8` = XK_F11（`:309`） |
| `0x11` (17) | Ctrl | `0x3B` = kVK_Control（`:124`） | 见 `:257` 表 |

即：**同一串 VK 到不同平台会变成不同物理键**。`0x5B+0x44` 在 Windows 是「显示桌面」，在 macOS 是 **Cmd+D（Finder 里=复制/浏览器里=加入书签）**，在 Linux 是 Super+D（GNOME 显示桌面 / 其它 DE 未知）。这就是"不能硬套"的技术根据。

### 4.2 各平台的正确映射（建议值）

| 入口 | Windows | macOS | Linux |
|---|---|---|---|
| 显示桌面 | `chord(0x44,{0x5B})` = Win+D ✔（已有预置 `RemoteShortcuts.java:55`） | `chord(0x7A,{})` = F11（系统默认"显示桌面"），**但媒体键优先时无效** → 作为可选/隐藏 | GNOME：`chord(0x44,{0x5B})` = Super+D；KDE/未知：**隐藏** |
| 展开所有窗口 | `chord(0x09,{0x5B})` = Win+Tab（任务视图） | `chord(0x26,{0x11})` = Ctrl+↑ = Mission Control ✔（见 4.3 证据） | GNOME：`key(0x5B)` = Super 单键呼出概览；KDE/未知：**隐藏** |

### 4.3 macOS 对 Ctrl+↑ 的专门适配（有利证据）

```cpp
// apps/desktop/src/platform/macos/input/keyboard/keyboard_capturer.cpp:530-535
// Physical arrow events carry both flags. macOS uses them to match the
// user's Mission Control and Spaces shortcuts in the normal event stream.
if (cg_key_code == kVK_LeftArrow || ... || cg_key_code == kVK_UpArrow) {
    flags |= kCGEventFlagMaskNumericPad | kCGEventFlagMaskSecondaryFn;
}
```

注入方向键时会主动补 `NumericPad|SecondaryFn` 标志，目的就是让合成的 Ctrl+↑ 能被 macOS 当作 **Mission Control / Spaces 快捷键**识别。这条注释等于上游已经验证过该路径，所以 macOS 优先用 Ctrl+↑，F11 仅作备选。

F1–F12 另有 FN 释放模拟（`:542-546`），说明函数键在 Mac 键盘上存在"媒体优先"不确定性 —— 这也是把 F11 降级为可选的原因。

### 4.4 已知限制（需实机验证）

- **Windows `SendInput` 不能跨 UIPI**：目标进程以管理员权限运行时，普通权限的注入对它无效（这是系统限制，不是本项目缺陷）。若被控端在 UAC 安全桌面，输入走 `apps/desktop/src/gui/runtime/peer_data_callbacks.cpp:82` 的 secure-desktop 分支。
- **Win+Tab 语义偏差**：Windows 的 Win+Tab 是"任务视图"（含时间线/虚拟桌面），不是严格意义的"平铺所有窗口"。若产品文案必须精确，建议标签写「任务视图」或保留「展开所有窗口」但接受语义近似。
- **Wayland 合成器可能吞掉 Super+D**：X11 用 `XTestFakeKeyEvent`（`keyboard_capturer.cpp:535`）可靠；Wayland 只能走端口协议/keysym，全局快捷键是否生效取决于合成器策略。**GNOME/Wayland 下 Super+D 需实机验证**。
- **隐私屏/锁定状态**：隐私屏生效时被控端会拦输入（`privacy_input_guard.cpp`），此时点"显示桌面"无效果，属预期。

### 4.5 兜底策略（零代码扩展）

`RemoteShortcuts` 已支持用户自定义组合键（`custom()` `:66-77`，最多 16 个，可固定 8 个 `:14`）。因此平台映射失败时，用户可在现有「快捷键」面板里自建一条（如 KDE 的"显示桌面"实际快捷键），工具栏按钮的映射表做成**可被自定义项覆盖**即可，无需为每个 DE 写死。

---

## 5 四个固定入口如何复用现有能力

| 入口 | 复用点 | 需要的改动 |
|---|---|---|
| **操作** | `openMenu("controls")`（`SessionControls.java:281-352`）现有 15 项动作表 `:310-313` + 可见性 `:315-326` | 把动作表抽成 `SessionAction` 枚举（label/icon/run/visible），面板改为三组标题渲染；新增「性能监控」= 切换左侧 HUD（本地偏好，不进 Actions）；新增「释放所有按键」→ `Actions.releasePhysicalKeys()` |
| **键盘** | `SessionControls.java:543` `private void toggleKeyboard(){keyboard.bringToFront();keyboard.toggle();}` | 提升为包内可见（`void toggleKeyboardForToolbar()`），逻辑零改动 |
| **显示桌面** | `Actions.chord(int,int[])`（`MainActivity.java:629`）+ `RemoteKeyboard.prepareShortcut()` 闸门 | 新增平台映射常量表；`RemoteKeyboard.prepareShortcut()` 由 `private` 提为包内可见 |
| **展开所有窗口** | 同上 | 同上；无映射平台隐藏 |

**不需要**改：JNI、`nKey`/`nText` 签名、`RemoteAction` JSON、MiniRTC、视频解码、鉴权、`ApplicationInfo`/服务端地址。

**可见性规则（必须与旧菜单一致，不要出现第二套判断）**：

- `hostPlatform` 为空（`host_info` 未到，`MainActivity.java:1337` 才赋值）→ 两个系统快捷键按钮隐藏；
- `viewOnly`（`session.isViewOnly()`）→ 隐藏（`NativeSession.chord:411` 会直接丢弃）；
- 平台无对应映射 → 隐藏；
- 键盘按钮在 IME 打开时仍可见（它是开合开关）。

---

## 6 左侧性能 HUD：数据来源与节流

### 6.1 现成数据（无新协议）

`RemoteNetworkStatistics`（`RemoteNetworkStatistics.java`）：

| 展示项 | 字段 | 格式化 |
|---|---|---|
| 帧率 | `Snapshot.fps`（最近 1 秒解码帧数，`:57-59`） | `fps+" FPS"`（`SessionControls.java:479`） |
| 码率 | `report.traffic[0].inbound`（视频入向，bps） | `bitrate()`（`:62`）→ `48.9 Mbps` / `812 Kbps` |
| 画面延时 | `Snapshot.latency`（每帧延时均值） | `latency()`（`:64`）→ `8 ms` / `<1 ms` |
| RTT | `Snapshot.rtt`（3 秒内有效，滑动平均 0.25，`:45-46`） | `latency()` |
| 丢包 | `traffic[i].loss`（比例） | `loss()`（`:63`）→ `0.0%` |
| 分辨率 | `Snapshot.resolution()`（`:30`） | `1920 × 1080` |
| 连接方式 | `Snapshot.mode()`（`:29`） | `P2P 直连` / `TURN 中继` |
| 编码/解码器 | `remoteEncoder` / `localDecoder` | 原样 |

### 6.2 驱动节流

`NativeSession.java:101-107`：

```java
private final Runnable statisticsTick=new Runnable(){public void run(){
    if(closed)return;
    privacyScreen.tick(android.os.SystemClock.elapsedRealtime());
    listener.privacyChanged();
    listener.statistics(networkStatistics.snapshot(RemoteNetworkStatistics.now()));
    if(!closed)main.postDelayed(this,1000);
}};
```

- **1 Hz**，与 UI 刷新同频，HUD 直接挂 `SessionControls.statistics(Snapshot)`（`:241`，现已转发 `renderNetwork()`）即可，不要自建定时器。
- 数据未到达时 `report==null`、`fps=0`、`rtt=NaN`，格式化函数已统一输出 `—`（`:63-64`），HUD 必须原样复用这些格式化函数，避免出现 `NaN` 字样。
- 切换显示器会 `video.resetViewport()` 并 `controls.resetVideoStatistics()`（`MainActivity.java:1099`、`SessionControls.java:240`），HUD 会自动归零，无需额外处理。

### 6.3 版式约束（由留白宽度反推）

左侧可用宽度 = 画面左边黑边宽度。以 2400×1080@3x 为例为 **240px = 80dp**，减去左右各 8dp 内边距 → **64dp 文本宽度**。
10sp + `tnum` 下实测估算：`48.9 Mbps` ≈ 54dp、`1920 × 1080` ≈ 62dp、`8 ms RTT` ≈ 46dp、`144 fps` ≈ 40dp。

因此 HUD 采用**无标签短格式、左对齐、单列**（与概念稿一致），并按宽度分档：

| 左侧留白 | 版式 |
|---|---|
| ≥ 76dp | 5 行：`fps` / `Mbps` / `ms RTT` / `loss%` / 分辨率 |
| 60–76dp | 4 行：去掉分辨率 |
| 45–60dp | 3 行：`fps` / `Mbps` / `ms` |
| < 45dp | 隐藏 HUD（不留半截文本） |

底部另加一条 `P2P/TURN` 状态点（可选，2 字符宽）用于一眼判断是否走中继。

---

## 7 动态留白布局：横屏 / 竖屏 / 留白不足

### 7.1 可测量的留白

第二份报告已确认：`RemoteViewport.fit()`（`RemoteViewport.java:16-30`）等比 contain 居中，黑边 = 容器背景（`RemoteVideoView.java:275`）。需要 1 个只读访问器 `Rect visibleVideoRect()`（`RemoteVideoView.java`，`viewport` 现为 private `:61`），并在 `fit()`、`zoomBy()`、`constrainOffset()`、`setKeyboardInset()`、`onSizeChanged()` 之后回调一次"几何变化"（现有先例：`videoBottomChanged` `:48`/`:414` 供虚拟鼠标条用）。

派生量：

- 横屏：`sideLeft = rect.left`，`sideRight = 容器宽 - rect.right`
- 竖屏：`sideTop = rect.top`，`sideBottom = 容器高 - rect.bottom`
- 工具栏只在 `side >= 56dp` 时作为**常驻栏**；否则进入手柄态（见 7.4）

### 7.2 横屏（主场景）

- 右侧栏：宽 `min(64dp, sideRight)`，高 = 4 × 56dp + 间隙，垂直居中；透明背景、浅灰线性图标 22dp + 10–12sp 标签。
- 左侧 HUD：宽 `min(96dp, sideLeft)`，顶部对齐画面顶边 + 12dp，按 6.3 分档。
- **不改变 `fit()` 的任何输入**：栏与 HUD 都加在 `safeArea` 上，不参与 `RemoteViewport` 计算；`RemoteVideoView` 的 `LayoutParams` 仍由 `fit()` 决定 → 画面比例与输入坐标系零影响。

### 7.3 竖屏（次场景）

左右留白 ≈ 0（1080×2400@3x：画面 1080×607，上下各 896px ≈ 299dp），右侧栏会压住画面 → 切换为**底部横向条**：

- 位置：`bottom = min(键盘顶边, 虚拟鼠标条顶边) - 8dp`；键盘打开时用 `keyboard.bottomInset()`（`RemoteKeyboard.java:84`）与 `video.keyboardInset` 已算好的 let 让位；
- 与虚拟鼠标条（140×68dp，`VirtualMouseBar.java:21`，位置由 `SessionControls.positionMouse()` `:214-228` 计算）**互斥避让**：二者同屏时横向条移到鼠标条上方；
- 4 个入口横排，每个 ≥48dp 触控。

### 7.4 留白不足时的"可收起备用入口"

判定：`side < 56dp`（或竖屏且底部让位后不足 48dp）。

- 收成 **24dp 宽贴边手柄**（触控热区仍 ≥48dp，向外扩展），点一下临时展开为**覆盖层**（浮在画面上，不改画面尺寸），3 秒无操作自动收回（可复用 `setOrbIdle` 的 idle 计时思路 `:513-529`）；
- 或直接退回现有悬浮球（`SessionControls.java:112-127`），保留为兼容选项。

**不允许**为了腾位置去缩小 `fit()` 的可用区域 —— 这条在实现里体现为：工具栏永不参与 `RemoteVideoView.onMeasure/LayoutParams`，只做 overlay。

### 7.5 触摸归属（防误点）

`RemoteVideoView.touch()`（`:826-880`）是所有远端触摸的唯一入口，`point()`（`:513`）对留白内坐标直接返回 false（死区）。所以：

- 工具栏/HUD 作为 `safeArea` 的独立子 View，自己消费 `onTouchEvent` 即可，**不会**把点击传到远端；
- 反向风险是"栏外触摸被吃掉"：只让按钮可见区域消费事件，容器不设全屏透明拦截层；
- 展开的"操作"面板走现有 `openMenu` 的 shield 机制（`:284-295`），点击面板外区域关闭，与现状一致。

---

## 8 需改 / 新增文件（据本次调查更新）

**新增**

- `apps/android/app/src/main/java/cn/crossdesk/mobile/SessionEdgeToolbar.java` — 右侧/底部四入口栏 + 手柄态
- `apps/android/app/src/main/java/cn/crossdesk/mobile/SessionStatsHud.java` — 左侧性能 HUD（订阅 `statistics(Snapshot)`）
- `apps/android/app/src/main/java/cn/crossdesk/mobile/SessionAction.java` — 动作枚举 + 平台快捷键映射表

**修改**

- `SessionControls.java` — 抽出动作表；`toggleKeyboard()` 提为包内可见；`statistics()` 转发 HUD；`setHostPlatform()` 通知工具栏；挂载工具栏（z 序在 `root` 与 `VirtualMouseBar` 之间）
- `MainActivity.java` — `safeArea` 上挂 toolbar/HUD；`viewportChanged` 回调接线；可见性联动 `viewOnly`
- `RemoteVideoView.java` — 新增 `Rect visibleVideoRect()` + 几何变化回调
- `RemoteKeyboard.java` — `prepareShortcut()` 提为包内可见
- `res/values*/strings.xml` × 12 + `LocalizationKeys.java` — 新增「操作」「显示桌面」「展开所有窗口」「性能监控」「释放所有按键」等

**不改**：JNI、`nKey/nText` 签名、`RemoteAction` JSON、MiniRTC、解码、鉴权、服务端地址、`RemoteShortcuts` 的存储结构（只读复用其常量与自定义项）。

---

## 9 风险（新增，接续前两份报告的 R1–R11）

- **R12 Win+Tab 语义**：Windows 的 Win+Tab 是任务视图（含时间线），不是"平铺所有窗口"。文案或行为需二选一确认。
- **R13 Wayland 全局快捷键**：合成器可能吞掉 Super+D/Super，需 GNOME-Wayland 实机验证；失败则隐藏按钮，引导用户用自定义快捷键。
- **R14 macOS F11**：媒体键优先时 F11 不触发"显示桌面"；`keyboard_capturer.cpp:542-546` 的 FN 释放逻辑只覆盖释放边，不能保证按下边被识别为函数键。故 macOS 首选 Ctrl+↑（Mission Control），F11 仅备选。
- **R15 键盘态交互**：HUD 与工具栏都要避让 IME（`RemoteKeyboard.bottomInset()`）与虚拟鼠标条，同时在"操作"面板展开时要隐藏或置灰，避免三层浮层叠加。
- **R16 HUD 遮挡**：HUD 只画在留白内；留白不足按 6.3 降级，绝不覆盖画面像素。
- **R17 视觉一致性**：图标需在 `MobileUi.Icon`（`MobileUi.java:100-104`，`switch` 无 `default`，未知名会画出空图标）里新增 `desktop`/`windows_stack`/`more` 等名字，或在本类内自绘 Path，避免改 `MobileUi` 影响首页。
- **R18 文案成本**：每个新文案 = 12 个 `strings.xml` 各一条 + `LocalizationKeys.java` 一行映射（hash 命名 `text_<16hex>`），无生成脚本。

---

## 11 精简 HUD 与「放大即收起」的几何验证（按最新意见补充）

### 11.1 六行 HUD 全部有真实数据源

| 显示（短格式） | 取值 | 代码 |
|---|---|---|
| `144 fps` | `Snapshot.fps` | `RemoteNetworkStatistics.java:57-59` |
| `48.9 Mbps` | `report.traffic[0].inbound` → `bitrate()` | `:62` |
| `8 ms RTT` | `Snapshot.rtt` → `latency()` | `:64`、`:45-46` |
| `0.0% loss` | `report.traffic[0].loss` → `loss()` | `:63` |
| `1920 × 1080` | `Snapshot.resolution()` | `:30` |
| `P2P` | `Snapshot.mode()` 的短形（P2P / TURN） | `:29` |

- 刷新节奏沿用 `NativeSession.java:101-107` 的 1 Hz tick，HUD 不自建定时器。
- **无背景卡片、无阴影是成立的**：HUD 只画在留白内，而留白背景是 `RemoteVideoView` 的纯黑（`RemoteVideoView.java:275` `setBackgroundColor(Color.BLACK)`），浅灰 `#9AA0A6` 级文字对比度足够，不需要 scrim。一旦画面放大到没有留白（见 11.2），HUD 必须隐藏——否则浅灰字会落在花花绿绿的远 desktop 上不可读。
- 宽度极限：80dp 留白减 8dp×2 内边距 = 64dp 文本宽；10sp+`tnum` 下 `1920 × 1080`≈62dp 是**刚好**，`48.9 Mbps`≈54dp。2340×1080@2.75x 时留白 76dp → 文本 60dp，分辨率行会挤掉 → 按第 6.3 节分档降级（≥76dp 五行、60–76dp 去分辨率、45–60dp 三行、<45dp 隐藏）。
- 概念稿里"实际串流分辨率/连接方式"两项已并入上表末两行，无需新协议。

### 11.2 放大画面的留白是算出来的 0，判据要用 `isZoomed()`

几何（`RemoteViewport.java`）：

```
baseLeft = (W - baseWidth) / 2                    // :26，W=容器宽
left()   = baseLeft + baseWidth*(1-scale)/2 + offsetX   // :43
width()  = baseWidth * scale                       // :41
单侧留白 = left()（左） 或 W - left() - width()（右）
```

以 2400×1080、远端 16:9 为例：`baseWidth=1920`、`baseLeft=240px`（80dp）。`offsetX=0` 时：

```
单侧留白 = 240 - 1920*(s-1)/2
s=1.00 → 240px = 80dp   （常驻栏可用）
s=1.075 → 168px = 56dp  （正好等于常驻阈值，再大就放不下）
s=1.25 → 0px            （留白彻底消失）
```

结论：**"放大即收起"不是风格选择，是几何必然**。且放大后两侧留白之和 = `W - baseWidth*s < 0`，随平移在左右之间摆动——若用"留白宽度"当判据，栏会在拖动画面时反复显隐。正确判据是 `viewport.isZoomed()`（`RemoteViewport.java:46`，`scale > 1.001f`）：一旦放大就收起为把手，回到 1x（`resetTransform()` `:201`，`finishGesture()` `:191-199` 里 `scale>1 && !isZoomed()` 的吸附分支）自动恢复。

### 11.3 贴边把手与系统返回手势

- 形态：右侧贴边、约 28dp 宽 × 48dp 高（触控热区 ≥48dp）、垂直居中、`alpha≈0.35`；点击临时展开 overlay（浮在画面上，不改画面尺寸），点外部或 3 秒无操作收回。
- 冲突点：Android 手势导航的"返回"热区就在左右边缘，贴边把手会被系统抢走首次滑动/点击。
- 现有先例可直接照抄：`RemoteVideoView.updateGestureExclusion(WindowInsets)`（`RemoteVideoView.java:462-481`，API 29+）用 `insets.getInsets(Type.systemGestures())` 的左右宽度生成 `Rect` 并 `setSystemGestureExclusionRects`，边距为 0 时兜底按 24dp 处理（`:473-476`）。
- 注意两点：① 排除额度按"每条边"计且有线（系统会裁剪），视频已经占满了左右整条边，所以把手应放在**距屏幕边缘 ≤8dp** 的位置，让它落进同一条已排除的带里；② `sessionGestureExclusion` 在 `viewOnly`/PiP 时是关闭的（`:467`），把手作为独立 View 应自己调一次，不依赖该开关。

### 11.4 唯一新增的几何回调

`RemoteVideoView` 目前只有 `videoBottomChanged`（`:48`/`:414`，给虚拟鼠标条用）。工具栏与 HUD 需要更完整的几何事件，建议新增一个 `Runnable viewportChanged`，在这些位置各触发一次：`fit()`、`zoomBy()`、`panBy()`、`reset()`/`resetTransform()`、`setKeyboardInset()`、`finishGesture()`、`onSizeChanged()`。这样"1 Hz 只刷数字、几何变化即时重排"两条通道互不干扰。

---

## 12 待拍板（不阻塞调查）

1. 「展开所有窗口」是否接受 Windows 任务视图（Win+Tab）的语义近似，或改文案为「任务视图」。
2. macOS/Linux 是否首版就出这两个按钮（有映射才显示），还是首版仅 Windows 显示、其它平台隐藏。
3. 左侧 HUD 是否做成可关闭（默认开），以及关掉后左侧是否彻底留空。
4. 工具栏常驻阈值 56dp 是否合适（若手机为 2340×1080@2.75x，单侧留白 ≈ 76dp，仍可常驻）。