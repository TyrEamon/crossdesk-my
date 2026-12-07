# Android 边缘工具栏与性能 HUD —— 交接报告

写于 2026-12-07。给接手的 AI 看：这份报告只写**已经落地的事实**、**为什么这么定**、**还没验的**。凡是推测都会标明。

## 0. 一句话现状

在 CrossDesk Android 客户端给远程画面两侧黑边里加了两组常驻控件（右侧四项操作栏、左侧六行性能读数），不缩画面；代码已提交并推送到 `feat/android-edge-toolbar`，第一版 APK 已构建并装机，真机暴露出两个 bug 已修、一个新交互（鼠标条折叠）已加，**但修完的版本还没构建、没上机**。

## 1. 仓库与分支坐标

| 项 | 值 |
| --- | --- |
| 本地路径 | `D:\Desktop\DeepSeek工作区\crossdesk-my` |
| 远程 | `https://github.com/TyrEamon/crossdesk-my.git`（上游 CrossDesk 的 fork） |
| 工作分支 | `feat/android-edge-toolbar`，HEAD `9b260e702df859bcb58b85cce7bfadc4de4f8143` |
| 基线 | `dev` = `cc26eb5c342b8a4d912c7db38c05754019948581`（本地与远程一致，**没动过**，方便以后同步上游） |
| 构建入口 | `.github/workflows/build-android.yml`，只有 `workflow_dispatch` / `workflow_call` / `pull_request` |

提交历史（按时间）：

1. `dcbfb292e0c602695844e3d0fa35a78c3e8efd3f` —— 主体实现，27 个文件
2. `c00f7aa9dcf0032cd25a8d45866574bcbefd4c37` —— 真机验收清单
3. `741b92eab0910d6f194e7977f14907b6b7d83c37` —— 修组合键守卫 + 贴角
4. `9b260e702df859bcb58b85cce7bfadc4de4f8143` —— 虚拟鼠标条折叠

## 2. 文件清单

新增（`apps/android/app/src/main/java/cn/crossdesk/mobile/`）：

- `SessionAction.java` —— 四个入口的枚举、图标、平台到快捷键的映射
- `SessionEdgeToolbar.java` —— 右侧栏 + 折叠把手，自报手势排除矩形
- `SessionStatsHud.java` —— 六行性能读数，按实测字宽降档

修改：

- `MobileUi.java` —— `Icon.onDraw` 的 `switch(name)` 里加了 `stack` / `collapse` / `gauge` 三个图标
- `RemoteVideoView.java` —— 加 `Runnable viewportChanged`、`boolean videoRect(Rect out)`、`boolean isZoomed()`；`applyViewport(boolean)` 末尾回调 `viewportChanged`
- `RemoteKeyboard.java` —— 加 `boolean prepareExternalShortcut()`
- `RemoteKeyboardInput.java` —— **本文件没改**，但它是 bug 2 的根因所在（见 §5）
- `SessionControls.java` —— 两个 overlay 的持有与摆放、`positionEdgeUi()`、`edgeAction()`、操作面板第 16 项
- `MainActivity.java` —— 构造 `RemoteShortcuts`、接 `video.viewportChanged`
- `VirtualMouseBar.java` —— 折叠成药丸
- `LocalizationKeys.java` + `localization/catalog.json` + 12 个 `values-*/strings.xml` —— 三个新文案

## 3. 关键接口（接手时直接照这个用）

### SessionAction

```java
enum SessionAction {
    OPERATE("操作","sliders"), KEYBOARD("键盘","keyboard"),
    SHOW_DESKTOP("显示桌面","display"), SHOW_WINDOWS("展开所有窗口","stack");
    private static final int SUPER=91, CTRL=17, D=68, TAB=9, UP=38;
    static final class Chord { final int key; final int[] modifiers; }
    static List<SessionAction> visible(String platform,String linuxDesktop,boolean viewOnly)
    Chord chord(String platform,String linuxDesktop)
}
```

平台映射（**拒绝把 Windows 快捷键硬套到别的平台**）：

| 平台 | 显示桌面 | 展开所有窗口 |
| --- | --- | --- |
| windows | Win+D | Win+Tab |
| macos | 不提供（`null`） | Ctrl+↑（Mission Control） |
| linux 且桌面为 `gnome` | Super+D | Super（仅 Super 修饰） |
| 其它 linux 桌面 / 未知 | 不提供（`null`） | 不提供（`null`） |

`chord(...)` 返回 null 的项**不会出现在栏里**（`visible()` 过滤），所以不会留一个按了没反应的按钮。仅观看模式（`viewOnly`）下**只保留「操作」**：键盘与两个快捷键都不下发。

### SessionEdgeToolbar

`extends FrameLayout`，`interface Listener{ void onEdgeAction(SessionAction a); boolean edgeBusy(); }`。

```java
void setPlatform(String os,String desktop)
void setViewOnly(boolean)
void setGeometry(int left,int top,int right,int bottom,int width,int height,boolean zoomed,boolean pip)
```

`width/height` 是 overlay 自己的尺寸（键盘弹起时传 `keyboard.getTop()` 当高度，栏就会往上收）。停靠规则：右侧黑边够宽 → 竖排贴右上；不然看底部黑边 → 横排贴底；放大或两边都没空间 → 折成 26×48dp 把手贴右边缘，点一下临时展开（`expanded`），`collapse()` 有 800ms 延迟且 `edgeBusy()` 时不收。

### SessionStatsHud

`extends LinearLayout`，`void setSnapshot(RemoteNetworkStatistics.Snapshot)`、`boolean place(int left,int top,int right,int bottom,int width,int height)`。

六行数据：`snapshot.fps` → `traffic[0].inbound`（码率）→ `latency(snapshot.rtt)` → `traffic[0].loss` → `snapshot.resolution()` → `report.mode`（0=P2P / 1=TURN / 其它=—）。

降档按 `TextPaint.measureText` 实测宽度，不按固定断点：

- `FULL` 六行
- `COMPACT` 去掉分辨率行
- `TIGHT` 只留 fps / 码率 / RTT / 丢包，且码率取整成 `49 Mbps`、延时去掉 `RTT` 后缀
- `HIDDEN` 都放不下就整个不显示

`measure()` 里还有一道兜底：测出来比可用宽度宽就强制 HIDDEN，宁可没有也不截断数字。

### SessionControls 的摆放收口

```java
private void positionEdgeUi(){
    if(edgeToolbar==null||statsHud==null)return;
    int width=getWidth(),height=getHeight();
    if(width<=0||height<=0)return;
    boolean known=gameVideo!=null&&gameVideo.videoRect(videoRect);
    if(!known){videoRect.set(0,0,width,height);
        edgeToolbar.setVisibility(GONE);statsHud.setVisibility(GONE);return;}
    boolean zoomed=gameVideo.isZoomed();
    int chromeHeight=keyboard.isOpen()?Math.max(0,keyboard.getTop()):height;
    edgeToolbar.setGeometry(videoRect.left,videoRect.top,videoRect.right,videoRect.bottom,width,chromeHeight,zoomed,pictureInPicture);
    if(!statsHudEnabled||pictureInPicture||keyboard.isOpen()){statsHud.setVisibility(GONE);return;}
    statsHud.place(videoRect.left,videoRect.top,videoRect.right,videoRect.bottom,width,height);
}
```

调用点：`onLayout`、`videoSize`、`constrainPanels`、`statistics()`、`setPictureInPicture`、`viewportChanged`。

## 4. 八条设计决定（含理由）

1. **不改画面尺寸，控件放黑边里**。远程桌面按比例 fit 后两侧或上下必然有留白；把常驻控件放进留白，用户看到的画面永远和「全屏看视频」一样大。代价是留白窄的设备上控件会自动隐藏或降档。
2. **视频矩形由 `RemoteVideoView` 给出，不做第二套几何计算**。`videoRect(Rect)` 直接读 `RemoteViewport` 的 fit 结果，缩放/平移/键盘顶起后都跟着走。
3. **`applyViewport` 只挂一个回调**。它是 fit / zoom / pan / reset / setKeyboardInset 的唯一收口，所以 `viewportChanged` 只需要一行，不用在每个入口重复通知。
4. **组合键走宿主平台映射，不做"通用 Windows 手势"**。macOS 上 Win+D 是错的；Linux 各桌面环境快捷键差异极大，只认已知的，未知就不出按钮。
5. **HUD 降档靠实测字宽**。系统字号、density、码率位数都会变，固定断点必然在某些机型上截断。
6. **工具栏与把手自报手势排除矩形**（API 29+ `setSystemGestureExclusionRects`）。不报的话贴着右边缘的按钮会被系统返回手势吃掉，且布局变化后要补报，所以 `addOnLayoutChangeListener` 里再报一次。
7. **性能监控开关放在已有的操作面板里**（第 16 项，图标 `gauge`），存 `sessionDefaults` 的 `statsHud` 键，不新开设置页。
8. **鼠标条折叠改自身 LayoutParams**，不另写坐标系统。`RemoteVideoView` 本来就按 `virtualMouse.getLayoutParams().height` 算贴边位置和吸附，改尺寸后自动跟着走。

## 5. 两个真机 bug 与根因（重要，别再踩）

### bug 1：显示桌面 / 展开所有窗口 按了没反应

`SessionControls.edgeAction` 发码前调 `keyboard.prepareExternalShortcut()`，直通：

```java
// RemoteKeyboardInput.java:69
boolean prepareShortcut() {
    if (!accepting || !finishEdit()) return false;
    ...
}
```

`accepting` 只在键盘面板的输入框获得焦点时（`start()`）为 true，面板关着时 `pause()` 会置 false。于是面板没开时这个方法**恒返回 false**，组合键被静默丢弃。两个按钮共用这条路径，所以同时失效——不是宿主不支持 Win+D。

修法：`boolean prepareExternalShortcut(){return !opened||prepareShortcut();}` —— 面板没开就没有组词要等，直接放行；面板开着才走完整守卫（组词未选词会弹 Toast）。

### bug 2：HUD 和工具栏都居中了，没贴角

`SessionStatsHud.place()` 对左/上留白走「在留白里竖向居中」，竖屏还把文字压到画面顶边内侧；`SessionEdgeToolbar.place()` 对右侧停靠也走「画面垂直居中」。改成 HUD 一律贴屏幕左上角（左留白 `x=pad,y=pad`；上留白同样，落在画面之上；下留白才贴底），工具栏右侧停靠 `y=video.top+EDGE_DP`，只有放大后的临时展开仍与把手对齐。同时 `PAD_DP` 6→4。

## 6. 构建与验证状态

- **本机没有 JDK / Android SDK**（`java`、`javac`、`gradle`、`adb` 全无，`ANDROID_HOME` 空），编译只能走 GitHub Actions。fork 上 Actions 已启用，左侧能看到 13 个 workflow，「Build Android」排第 2。
- 运行方式：Actions → Build Android → Run workflow → 分支选 `feat/android-edge-toolbar` → 输入 `patch` 留 `0`。
- 产物：`crossdesk-android-arm64-debug-<版本>-<日期>`（约 12.9MB，14 天）与 `-unsigned`（装不上手机）。只出 arm64。
- debug 包用 CI 每次重建的临时 debug key，**换构建要卸载重装**，连接记录和保存的密码会被清掉。
- `compileOptions` = Java 17，`minSdk` = 26（`setSystemGestureExclusionRects` 已按 API 29 分支保护）。
- **已验证**：第一版（`dcbfb292`）在 CI 上编译通过并产出 APK，说明对 `MobileUi` / `RemoteViewport` / `RemoteNetworkStatistics` / `RemoteShortcuts` 的签名假设全部成立；真机装机后 HUD 与工具栏能正常出现、竖屏会自动落到底部横排。
- **未验证**：`741b92ea`（组合键修复 + 贴角）与 `9b260e70`（鼠标条折叠）**都还没构建、没上机**。

## 7. 待办与待验（按优先级）

1. 重跑 Actions，装 `9b260e70` 的包，验三件事：① 点「显示桌面」宿主是否真回到桌面、点「展开所有窗口」是否进任务视图；② 横屏六行是否在左上角、右侧四按钮是否从顶部开始排；③ 鼠标条点折叠 / 点展开是否顺手，折叠后拖到边缘会不会被回弹卡住。
2. 若 Win+D / Win+Tab 在真机上仍不通：先看宿主日志确认按键是否到达（`BuildWindowsKeyboardInput` 对 `VK_LWIN` 保留 wVk=91，走 `SendInput`，路径本身是通的），再决定是否按用户提议把这两个入口换成面板里已有的「显示器」「画面设置」——那只是改 `SessionAction` 的映射表，不动布局。
3. 需要用户的机型 / 分辨率 / density（`adb shell wm size`、`wm density`）与截图，用来判断 HUD 六行在左留白里到底放得下几行、`PAD_DP` 与 `TEXT_SP` 是否还要调。
4. 真机确认工具栏与返回手势的冲突面（贴边 56dp 的按钮区已上报 gesture exclusion，但边缘滑动仍可能与画面平移抢事件）。
5. `dev` 保持未动；是否把这条分支 rebase 到上游最新再提 PR，等用户决定。

## 8. 已知取舍（不是缺陷）

- PiP 下两个 overlay 全隐藏。
- 连接中（`waiting`）未 fit 时 `videoRect` 返回 false，overlay 隐藏，不会压在画面上。
- 键盘弹起时 HUD 隐藏、工具栏按 `keyboard.getTop()` 上收，避免被输入法盖住。
- 工具栏常驻会吃掉画面边缘 56dp 宽的手势区。
- 鼠标条的展开/收起状态按设备持久化（`sessionDefaults` 键 `mouseCollapsed`，首次默认收起）；重连后沿用上次状态。
- 新文案走 `L10n.tr`，缺失 key 时回退成 key 原文本身（中文），不会崩。

## 9. 容易踩的实现细节

- 改 View 的 LayoutParams 必须**取父容器装进去的那个实例改字段**再 `setLayoutParams`。新建 `LinearLayout.LayoutParams` 塞进 `FrameLayout` 会在 `onMeasure` 强转时抛 `ClassCastException`。
- `MobileUi` 的辅助方法签名（`dp`、`background`、`column`、`row`、`text`、`action`、`iconButton`、`icon`、`size`）与 `Icon` 支持的图标名要先读文件确认，新增图标就直接加 `switch` 分支。
- `SessionStatsHud` 的 `Mode` 常量是 `int`（`FULL=0/COMPACT=1/TIGHT=2/HIDDEN=3`），不是枚举。
- `RemoteViewport` 的 `isZoomed()` 判据是 `scale > 1.001f`，不是 `!= 1`。
- 新增本地化文案要同时改 `localization/catalog.json`、12 个 `strings.xml` 和 `LocalizationKeys.java`（有 `localization/generate.py` 可跑）。

## 10. 第二轮：鼠标布局修订与工具栏/HUD/面板收口

任务书是 `CrossDesk_Android_V2_整改任务_鼠标布局修订.md`（111 行），以手绘稿为准重做了这个控件，并把工具栏、HUD、操作面板三处一起收口。硬约束：不缩画面、不动协议/JNI/鉴权/解码、不删功能、不改 `dev`。

### 10.1 虚拟鼠标（`VirtualMouseBar`）

- 展开态是**一个**竖向圆角矩形：`WIDTH_DP=96`、`BODY_HEIGHT_DP=136`（≈7:10，`BODY_DP=96`），上方 48dp 是**外框外的收起按钮条**（`STRIP_DP=48`、`COLLAPSE_DP=48` 热区，内含 30dp 圆钮），主体总高 `HEIGHT_DP=180`。
- 上半部 `TOP_HALF_DP=62`（136 的 46%）：左右键各占半宽（`half(Gravity.LEFT/RIGHT)`，各 48dp），中间 1dp 竖向分隔线；**滚轮 26×48dp 居中跨分隔线**、位于上半部中央（`topMargin=(62-48)/2`），作为 `body` 的最后一个子 View 叠在左右键之上，因此左右键的热区天然避开滚轮。
- `TOP_HALF_DP` 下方一条 1dp 横向分隔线，下半部是**整块留白的 `dragHandle`**（只用于拖动整个控件，不加触控板、不发远端点击）。
- 收起态：根容器 `48×48dp`（热区），内部 36dp 圆底 + 20dp 鼠标图标；点一下 `setCollapsed(false)` 展开。
- **折叠状态持久化**：`SessionControls.attachMouseBar` 里 `bar.setCollapsed(actions.mouseCollapsed())`（默认 `true`），`bar.onCollapsedChanged=()->{actions.setMouseCollapsed(bar.collapsed());positionMouse();}`；键名 `mouseCollapsed`，存 `sessionDefaults`。
- 改尺寸必须**改父容器装进去的那个 LayoutParams 实例**再 `setLayoutParams`（`FrameLayout.LayoutParams`），新建 `LinearLayout.LayoutParams` 会在 `onMeasure` 强转时崩。
- `positionMouse()` 不再引用常量，改读 `mouseBar.getLayoutParams()` 的 `width/height` 算右/下边界，所以展开收起自动重定位；`RemoteVideoView` 的 `mouseBarMaxY()/layoutMouseBarButtons()/aimMouseBar()` 本来就是现算高度，无需改。
- 输入层一行没动：`virtualButton(left,down)`、`drag(dx,dy)`、`scroll(±1)`、`releaseAll()` 语义与按下/释放/长按/拖拽/中键全部保留；`cancelInput()` 仍在收起、禁用、断开、失焦（`onWindowFocusChanged` / `onDetachedFromWindow`）时调用。

### 10.2 右侧工具栏（`SessionEdgeToolbar`）

- `rebuild()` 顺序仍是 操作 → 键盘 → 显示桌面 → 展开所有窗口（`SessionAction` 枚举声明序）。
- 停靠时**按可用高度等距分布**：`applySpacing(gap,horizontal)` 给每个按钮设 `topMargin/leftMargin=gap`，尾隙放进 `rail` 的 padding，`gap=max(EDGE_DP,(band-count*each)/(count+1))`；横屏 `band=video.height()`，竖屏（底部横排）`band=containerWidth`。
- 间距只在**真的变化时**才 `setPadding`/`setLayoutParams`：`place()` 是在 `onLayout` 里跑的，无条件设参数会 requestLayout 自激成死循环。
- 右侧停靠 `x=containerWidth-railWidth-EDGE_DP`、`y=clamp(video.top,…)`；底部横排 `x=0`、`y=containerHeight-railHeight-EDGE_DP`；空间不足/放大（`zoomed`）退 26×48dp 贴边手柄，临时展开时手柄与栏同高。
- 不再对整条 `rail` 上报 gesture exclusion（等距拉满后它会占满整条右边），只上报单个按钮与手柄。
- 背影全透明，只有线性图标 + 10sp 浅灰字（`LABEL_COLOR=0xFFC7CCD4`），无全高背景板；单按钮 `minWidth/minHeight=56dp`，栏宽 `RAIL_DP=60`。
- `actionRect(SessionAction,Rect)`：返回某个可见按钮在本 overlay 坐标系里的真实矩形，供面板锚定；`touchHit(x,y)`：判断触点是否落在按钮或手柄上，供菜单 shield 放行。
- `setModeEnabled(boolean)`：经典模式把整条栏 `GONE` 并把临时展开复位。

### 10.3 HUD（`SessionStatsHud`）

- 贴屏幕**左上角**：`setX(pad)`；`y=pad`（左留白/上留白）或 `y=height-measuredHeight-pad`（下留白）。
- 同一坐标系里**宽高都校验**：`available` 与 `band` 分别由选中留白算出，`measure(AT_MOST available, AT_MOST band)` 后若 `measuredWidth>available` 或 `measuredHeight+2*pad>band` 就整块隐藏，绝不压画面。
- 六行不变（FPS / 视频入向码率 / RTT / 视频丢包 / 串流分辨率 / P2P-TURN）；宽度不够仍按 `FULL→COMPACT→TIGHT→HIDDEN` 降档，丢行不截断；分辨率原样 `width × height`，未知 `—`（`RemoteNetworkStatistics.resolution()`）。

### 10.4 操作面板（`SessionControls`）

- 入口模式：`edgeToolbarEnabled`（`sessionDefaults` 键 `edgeToolbar`，默认 `true`）。面板「侧边工具栏」一项可切换；`applyEntryMode()` 只让一个入口在屏上，`syncEntryMode()` 在 rail 无法显示（无 `videoRect`、PiP）时把品牌悬浮球放回来兜底。
- `positionMenu()`：rail 模式下按 `edgeToolbar.actionRect(OPERATE,…)` 定位，依次尝试「按钮内侧 → 按钮上方 → 按钮右侧」，夹在 8dp 边距内；经典模式仍用 `orb` 的左右侧。
- 面板打开时 `edgeToolbar.bringToFront()`，并用 shield 的 `dispatchTouchEvent` 对 `touchHit` 放行，所以不挡右侧栏、再点「操作」可关闭；外部点击仍走 shield 关闭。
- **第一排图标被裁切的修法**：`panelHeight()` 里给自然高度加 `ui.dp(3)` 余量（截图里 ScrollView 视口比内容少约一行图标的零头，滚动位置落到最底导致首行上沿被切），并在 `addView` 后 `menuScroll.post(… scrollTo(0,0))`，每次开页都从第一行开始。

### 10.5 两个快捷键

链路核对完毕，未改宿主注入层：`SessionControls.edgeAction()` →（`chord==null` 直接 return，仅观看/平台不支持即无按钮）→ `keyboard.prepareExternalShortcut()`（面板没开时恒 `true`）→ `closeMenu()` → `actions.chord(key,mods)` → `MainActivity.sendKeyChord(code,mods)`（用 `physicalKeyboard` 计算真正要补的修饰键）→ `NativeSession.chord(code,addedModifiers,releaseKey)`（先按修饰键、再按主键，`finally` 里逆序释放）。

### 10.6 验证状态（**不要当成已通过**）

- 本机仍无 JDK / Android SDK / `adb`，`ANDROID_HOME` 为空 → **本轮改动没有本地编译，也没有上机**。
- 已做的是静态核对：所有新方法在同一包内可见性正确、`labels/icons/clicks` 三个数组等长（17 项）、扩展 `Actions` 的两个默认方法在 `MainActivity` 的匿名实现里都有覆写、`LayoutParams` 强转类型与父容器一致。
- 未验证：竖向鼠标的实际手感与比例、等距分布在各分辨率下的观感、HUD 在顶部留白里的高度判定、面板首行是否还裁切、模式切换后的菜单文案与可访问性状态。