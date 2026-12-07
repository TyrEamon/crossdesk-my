# Android 远程画面布局与"留白"调查报告（阶段一，只读）

- 仓库：`TyrEamon/crossdesk-my`，基线提交 `cc26eb5c34`，工作树干净
- 本阶段性质：**只读调查，未修改任何代码**
- 重点文件：`apps/android/app/src/main/java/cn/crossdesk/mobile/RemoteViewport.java`（229 行）、`RemoteVideoView.java`（1115 行）、`MainActivity.java`（1635 行）、`SessionControls.java`（652 行）
- 截图说明：**没有实机截图**。本机无 `adb`、未连真机（`java/adb/xmake` 均 MISSING），下文所有几何数字均为按源码公式计算，非实测像素。

---

## 0. 七个问题速览

| # | 问题 | 结论 | 依据 |
|---|---|---|---|
| 1 | 等比适应 / 拉伸 / 裁剪？ | **等比适应（contain）**，取 `min(w/vw, h/vh)`，居中，不拉伸、不裁剪 | `RemoteViewport.java:22-27` |
| 2 | 20:9 手机 + 16:9 远端，左右有黑边吗？ | **有**，横屏每侧 240 px（2400×1080 机型），竖屏变成上下各约 896 px | `:22-27` 计算 + §7 |
| 3 | 黑边在视频渲染区内部还是独立布局空间？ | **独立布局空间**：黑底是 `RemoteVideoView`（FrameLayout）自己的背景，`SurfaceView` 只有画面大小 | `RemoteVideoView.java:275-277, 373-379` |
| 4 | 能实时拿到显示矩形与四边留白吗？ | **能**，`RemoteViewport` 有 `left()/top()/width()/height()/scale()`；但它是 private 字段，需加 1 个访问器方法（或走 `getChildAt(0)` + 公开 View getter 的零改动路线） | `RemoteViewport.java:36-45`、`RemoteVideoView.java:61` |
| 5 | 缩放/平移/旋转/键盘/分辨率变化时怎么变？ | 1x 时留白固定；放大（1–10 倍）后画面撑满并盖住留白；键盘只抬升/裁短画面不改容器；旋转与分辨率变化会重新 fit | §5 |
| 6 | 能否在留白放原生 UI 且不影响触控映射？ | **能**。留白内触摸今天就是"死区"（`point()` 直接 `return false`），放按钮既不抢远端输入也不改坐标映射 | `RemoteVideoView.java:513, 170, 831` |
| 7 | 20:9 与 16:9 的实际可用留白宽度 | 横屏 **240 px / 侧 ≈ 80 dp**（density 3.0）；竖屏上下 **897 px ≈ 299 dp** | §7 完整算式 |

---

## 1. 三层布局结构与黑色底色的出处

### 1.1 层级（`MainActivity.java:190-193, 620, 651`）
```java
canvas   = new FrameLayout(this); canvas.setBackgroundColor(dark?Color.BLACK:BACKGROUND);   // :190
safeArea = new FrameLayout(this); canvas.addView(safeArea, MATCH_PARENT);                   // :191
root     = ui.pageColumn(...720/1200/0); safeArea.addView(root, MATCH_PARENT, TOP|CENTER_H); // :192-193
safeArea.addView(video, 0, new FrameLayout.LayoutParams(-1,-1));                            // :620
root.addView(controls, new LinearLayout.LayoutParams(-1,-1));                               // :651
```
作者在 `:618-619` 写了关键注释（原文）：
> `// Video, cursor and touch input must share the area inside system bars`
> `// and display cutouts; fitting to the outer canvas hides image edges.`

即 **`video` 的容器是 `safeArea`（已扣掉系统栏/刘海的内边距），不是整个 `canvas`**。

### 1.2 `RemoteVideoView` 内部（`RemoteVideoView.java:275-281`）
```java
setBackgroundColor(Color.BLACK);                                        // :275  ← 黑边就是这层背景
video = new SurfaceView(context); video.getHolder().addCallback(this);   // :276
addView(video, new LayoutParams(1, 1, Gravity.CENTER));                  // :277  初始 1x1，fit() 时才给真实尺寸
cursor = new Cursor(context);
// Keep input in container coordinates so transforms never move its hit area.
addView(cursor, new LayoutParams(MATCH_PARENT, MATCH_PARENT));           // :281  ← 已有的"叠加层"先例
```

`fit()`（`:373-381`）在每次尺寸/分辨率变化时把 SurfaceView 的**布局尺寸**设成画面尺寸：
```java
private void fit() {
    twoFingerTap.cancel();
    if (getWidth() == 0 || getHeight() == 0) return;
    RemoteViewport active = pictureInPicture ? pictureInPictureViewport : viewport;
    boolean resized = active.fit(getWidth(), getHeight(), frameWidth, frameHeight);
    video.setLayoutParams(new LayoutParams(active.baseWidth(), active.baseHeight(), Gravity.CENTER)); // :378
    applyViewport(resized);
    ...
}
```

### 1.3 由此得出的归属结论
- Surface 的物理尺寸 = `baseWidth × baseHeight`（画面等比缩放后的尺寸），由 `Gravity.CENTER` 摆在容器正中。
- 容器比 Surface 大的那部分 = **`RemoteVideoView` 这个 FrameLayout 的空白**，露出的是 `:275` 设的黑色背景。
- 所以黑边**不在视频帧内、不在 Surface 内、不参与解码与缩放变换**，是纯客户端布局空间。**这决定了可以在里面放任何原生 View。**

---

## 2. 等比适应的数学（`RemoteViewport.fit()` `:16-30` 全文）
```java
boolean fit(int width, int height, int videoWidth, int videoHeight) {
    if (width <= 0 || height <= 0 || videoWidth <= 0 || videoHeight <= 0) return false;
    boolean resized = containerWidth > 0 && !isFittedTo(width, height);
    if (resized) clearMouseBarAdjustment();
    containerWidth = width;  containerHeight = height;
    double fitScale = Math.min((double) width / videoWidth, (double) height / videoHeight);   // :22
    baseWidth  = Math.max(1, (int) (videoWidth  * fitScale));                                // :23
    baseHeight = Math.max(1, (int) (videoHeight * fitScale));                                // :24
    // Match the integer positioning of Gravity.CENTER, including odd margins.
    baseLeft = (width  - baseWidth)  / 2;                                                    // :26
    baseTop  = (height - baseHeight) / 2;                                                    // :27
    constrainOffset();
    return resized;
}
```
结论：
- `min()` → **contain（等比适应）**，长边贴边、短边留黑，**永不拉伸、永不裁剪**。
- `baseLeft/baseTop` 是整数除法，注释明说为了对齐 `Gravity.CENTER`（含奇数余量时 1px 偏差）→ 四边留白可能左右（或上下）相差 1 px。
- 初始 `frameWidth=16, frameHeight=9`（`RemoteVideoView.java:65`），真实分辨率由 `videoSize()` 写入：`frameWidth = width; frameHeight = height; fit();`（`:345-349`）。

---

## 3. 黑边的实时矩形与四边留白（第 4 问）

`RemoteViewport` 已提供全部需要的几何量（`:36-47`）：
```java
int   baseWidth()  { return baseWidth; }        // :36
int   baseHeight() { return baseHeight; }       // :37
float scale()      { return scale; }            // :38   1..10
float offsetX()    { return offsetX; }          // :39
float offsetY()    { return offsetY + keyboardMouseOffset - keyboardLift(); }  // :40
float width()      { return baseWidth * scale; }                               // :41
float height()     { return baseHeight * scale; }                              // :42
float left()       { return baseLeft + baseWidth * (1 - scale) / 2 + offsetX; } // :43
float top()        { return basePictureTop() + keyboardMouseOffset - keyboardLift(); } // :45
```

于是**可视画面矩形** = `(left(), top(), width(), height())`，四边留白：
```
左边留白   = left()
上边留白   = top()
右边留白   = getWidth()  - (left() + width())
下边留白   = getHeight() - (top()  + height())
```
（`getWidth()/getHeight()` 是 `RemoteVideoView` 这个容器的尺寸，即 `safeArea` 扣掉 insets 后的区域。）

### 3.1 拿不到的地方（必须知道）
- `RemoteVideoView.viewport` 是 **private 字段**（`:61`），`RemoteViewport.left()/top()` 是**包内可见方法**。同包新类能调 `RemoteViewport` 的方法，但拿不到 `viewport` 这个实例。
- 零改动替代路线：`RemoteVideoView` 是 `ViewGroup`，`getChildAt(0)` 就是 `SurfaceView`（`:277` 第一个加入），之后可用公开 getter 反算：
  ```
  visualLeft = video.getLeft() + video.getWidth() * (1 - video.getScaleX()) / 2 + video.getTranslationX()
  visualTop  = video.getTop()  + video.getHeight() * (1 - video.getScaleY()) / 2 + video.getTranslationY()
  visualW    = video.getWidth() * video.getScaleX()
  visualH    = video.getHeight() * video.getScaleY()
  ```
  依据：`applyViewport()` 里 `video.setScaleX/Y(active.scale())`、`video.setTranslationX/Y(active.offsetX()/offsetY())`（`:411-412`），`video` 的 layout 位置由 `Gravity.CENTER` 给出。**缺点：依赖子 View 顺序，脆弱。**
- 推荐（阶段二才做）：在 `RemoteVideoView` 加一个包内方法，例如
  ```java
  Rect visibleVideoRect() { ... }   // 用 viewport.left()/top()/width()/height() 四舍五入
  ```
  1 个方法、零逻辑改动，还能顺带把四边留白一起给出来。

### 3.2 何时会变（第 5 问的"实时"含义）
需要重新取值的时机（全部有对应入口）：
| 时机 | 触发点 |
|---|---|
| 旋转 / 分屏 / 折叠 | `RemoteVideoView.onSizeChanged` `:483-490` → `post(this::fit)` |
| 远端分辨率变化 | `videoSize()` `:345-349` → `fit()` |
| 画中画进出 | `setPictureInPicture()` `:226-231` → 换成 `pictureInPictureViewport` 后 `fit()` |
| 缩放 / 平移结束 | `applyViewport()` `:384-416` 每次都会重算 |
| 虚拟鼠标条 / 键盘 | `positionMouseBar()` `:92-105`、`setKeyboardInset()` `:351-356` |

---

## 4. 第 5 问：各种交互下留白怎么变

### 4.1 双指缩放（`zoomBy()` `:100-114`）
- 量程：`clamp(scale * factor, 1, MAXIMUM_SCALE)`，`MAXIMUM_SCALE = 10`（`:5`、`:103`）。
- 以焦点为锚缩放，随后 `constrainOffset()`（`:113`）。
- **对留白的影响**：`left()` 含 `baseWidth*(1-scale)/2`，`scale>1` 时这一项为负 → 画面向两侧扩张，**留白被吃掉**；`scale` 一旦使 `width() > 容器宽度`，`clipChildren`（FrameLayout 默认 true）会把溢出裁掉，视觉上画面贴满左右边缘。
- 回到 1x 时 `resetTransform()` 直接清零（`:106`、`:201`）→ 留白恢复原样。

### 4.2 平移（`panBy()` `:116-128` + `constrainOffset()` `:208-224`）
```java
float maximumX = baseWidth * (scale - 1) / 2;
if (edgePanned && isZoomed()) maximumX += pointerInset;      // :209-210
float minimumY = -baseHeight * (scale - 1) / 2, maximumY = -minimumY;  // :211-212
```
→ **1x 时 `maximumX = 0`、`minY = maxY = 0`，横向不能平移**（左右留白在 1x 恒定不变）。
纵向例外：`edgePanned` 时允许"沿画面边缘继续外推"（`:185-189` 的 `pointerOverflow`，注释原文 "Continuing outward at the vertical image edge can also pan the image at 1x"），1x 下可上下移动画面，此时上下留白一边变宽、一边变窄。

### 4.3 键盘弹出（`setKeyboardInset()` `:130-141` + `keyboardLift()` `:56-65`）
- `keyboardInset` 只影响 `visibleHeight()`（`:47` = 容器高 − IME 高）与 `keyboardLift()`，**不重新 fit，Surface 尺寸不变**。
- `keyboardLift()`：只有当光标锚点（`keyboardAnchorY`）落到键盘下方时才把画面整体上抬，抬升量 `y - max(0, keyboardTop - keyboardMargin)`，`keyboardMargin = 18 * density`（`RemoteVideoView.java:352`）。
- 净效果：**横向留白不变；底部留白被 IME 占据（或画面被抬、顶部留白被吃掉）**。

### 4.4 横竖屏切换 / 远端分辨率变化
- 都会走 `fit()` → `baseWidth/baseHeight/baseLeft/baseTop` 全部重算 → 留白从"左右"变成"上下"（或反之）。
- 关键：`baseLeft/baseTop` 用整数除法，1 px 误差落在哪一边由奇偶决定，布局代码不要假设左右严格相等。

### 4.5 画中画
- 用独立的 `pictureInPictureViewport`（`:62`），`fit()` 用 PiP 窗口尺寸重算 → 留白按小窗比例重新出现。PiP 时 `RemoteVideoView` 不可交互（`onDown` 等均已屏蔽），放 UI 无意义。

---

## 5. 第 6 问：在留白放原生 UI 是否安全

### 5.1 今天的留白是"死区"（关键依据）
`point(MotionEvent, boolean)` 是坐标映射的唯一入口，第一行就把留白挡掉：
```java
float px=e.getX(), py=e.getY();
if (!touchpad && !viewport.contains(px,py)) return false;      // RemoteVideoView.java:513
...
float targetX = viewport.normalizedX(px);                      // :528
float targetY = viewport.normalizedY(py);                      // :529
```
原生触控（被控端支持时）同样先判包含：
```java
if (!viewport.contains(px, py) || contacts.size() >= 10 || !contacts.add(id)) continue;  // :170
```
`onDown` 亦然（`:287`）。且 `touch()` 在 DOWN 落在留白时会清掉 `lastTapTime`（`:829-833`）。

→ **在黑边里点一下，今天什么都不会发生**（既不点远端，也不触发手势）。所以在留白上加按钮：
- **不会"抢走"远端输入**（本来就没有输入）；
- **不会改变坐标映射**（`normalizedX/Y` 的 clamp 只影响画面内，见 `RemoteViewport.java:72-73`）；
- 反过来，这也意味着黑边今天是**纯浪费的触控面积**，改造成本低、收益明确。

### 5.2 四条硬约束
1. **只能在留白矩形内**。按钮一旦压到 `left()..left()+width()` 区间，就会挡住远端操作的落点（事件被按钮消费，远端收不到），必须用 `visibleVideoRect` 做边界约束或干脆按留白宽度设计栏宽。
2. **Z 序**：留白区域属于 `RemoteVideoView` 的绘制范围，新 UI 要么作为 `RemoteVideoView` 的子 View（与 `cursor` 同级，`:279-281` 有先例），要么挂到 `safeArea` 且在 `video` 之上（`video` 是 index 0，`:620`，后加的 View 天然在上）。两种都可行，前者跟随 `video` 的折叠/裁切更省心。
3. **缩放（scale>1）时画面会盖住留白**。此时若 UI 在画面下层就看不见，在上层就会挡住画面。两种处理：放大时隐藏 UI，或让 UI 始终在最上层但只占窄条（56–64dp）。
4. **容器 insets 会变**：`safeArea` 在 `dark && SDK>=30` 时被 `setPadding(bars.left, bars.top, bars.right, bars.bottom)`（`MainActivity.java:196-199`）。会话页 `immersive = true` 时系统栏被隐藏（`:209, 220-222`），insets 基本为 0，留白可以直接吃到屏幕边缘；分屏/非沉浸时则要扣掉状态栏与导航栏。刘海在横屏会以 `displayCutout` 形式留在 padding 里。

### 5.3 与 `SessionControls` 现有避让逻辑的关系
- 隐私提示横幅已经按"最后一个可见控件底部"避让：`positionPrivacyNotice()` `SessionControls.java:255-274` + `aboveOverlappingControl(y, mouseBar/orb, gap)` `:267-274`。
- 如果把性能参数/按钮放留白，它们**不会**参与这套避让（不重叠画面），但**虚拟鼠标条**（右侧 140×68dp，`VirtualMouseBar.java:21`）会与右侧留白栏打架 → 见阶段一报告 R2，`positionMouse()`（`SessionControls.java:214-228`）必须一起改。

---

## 6. 第 7 问：20:9 手机 + 16:9 远端的实际留白数值

### 6.1 计算条件（必须先固定，否则数字没有意义）
1. 屏幕 **2400 × 1080 px**，density **3.0**（即 800 × 360 dp），20:9。
2. 远端显示器 **16:9**，例如 1920×1080（2560×1440、3840×2160 结果相同，见 6.4）。
3. 会话页处于沉浸模式，`safeArea` 无 insets → 容器 = 2400 × 1080 px。
4. 缩放 1x、无平移、键盘收起（`scale=1, offsetX=0, offsetY=0, keyboardInset=0`）。

### 6.2 横屏（主流使用姿态）
```
fitScale  = min(2400/1920, 1080/1080) = min(1.25, 1.0) = 1.0
baseWidth = 1920        baseHeight = 1080
baseLeft  = (2400-1920)/2 = 240      baseTop = (1080-1080)/2 = 0
```
| 边 | px | dp（density 3.0） |
|---|---|---|
| 左留白 | 240 | **80** |
| 右留白 | 240 | **80** |
| 上/下留白 | 0 | 0 |

→ **每侧 240 px = 80 dp 宽，高度 1080 px = 360 dp 的整条竖带**可用。放一条 56 dp 宽（168 px）的工具栏后，还剩 72 px（24 dp）与画面之间的间隙。

### 6.3 同一算式换常见机型（横屏，16:9 远端）
| 屏幕 px | 比例 | 每侧留白 px | dp @2.75 | dp @3.0 |
|---|---|---|---|---|
| 2340 × 1080 | 19.5:9 | 210 | 76.4 | 70 |
| 2400 × 1080 | 20:9 | 240 | 87.3 | 80 |
| 2560 × 1080 | 21.3:9 | 320 | 116.4 | 106.7 |

通用式（横屏，16:9 远端）：`每侧留白 px = (屏幕宽 - 屏幕高 × 16/9) / 2`，要求屏幕比 > 16:9。

### 6.4 远端分辨率的敏感性（为什么可以只写 16:9）
`fitScale` 取 `min`，只要远端宽高比 = 16:9，`baseWidth` 恒等于 `屏幕高 × 16/9`：
```
1920×1080 : min(2400/1920,1080/1080)=1.0   → 1920×1080
2560×1440 : min(0.9375, 0.75)     =0.75    → 1920×1080
3840×2160 : min(0.625, 0.5)       =0.5     → 1920×1080
```
→ 同上机型横屏，**任何 16:9 远端，每侧留白都是 240 px**。但只要远端比例变化（4:3、21:9、超宽屏），数字立刻不同：
| 远端比例 | 1920×1440 (4:3) | 2560×1080 (21:9) | 3440×1440 (21.5:9) |
|---|---|---|---|
| 横屏每侧留白 px | **480**（画面 1440×1080） | **0**（画面 2400×1012.5，变上下留白 67.5px） | **0**（上下留白 40.7px） |

→ 如果被控端是 21:9 超宽屏，左右不会留白，反而出**上下**留白（约 34 px/侧 ≈ 11 dp），布局必须按实际矩形算，不能写死"左右各 80dp"。

### 6.5 竖屏姿态（很多人躺床上用）
```
fitScale  = min(1080/1920, 2400/1080) = min(0.5625, 2.222) = 0.5625
baseWidth = 1080        baseHeight = (int)(1080*0.5625) = 607
baseTop   = (2400-607)/2 = 896
```
| 边 | px | dp @3.0 |
|---|---|---|
| 上留白 | 896 | **298.7** |
| 下留白 | 897（余 1px 给整数除法的奇偶） | **299** |
| 左/右留白 | 0 | 0 |

→ 竖屏下是**上下两条近 300 dp 的宽带**，天然适合放"性能参数面板 + 底部功能条"，也正是 UU 参考图那种"留白里塞东西"的形态（UU 那张图是横屏，量的是左右两侧）。

### 6.6 数字的边界
- 以上全部按 `density=3.0` 计。你的实际机型请给我 `屏幕分辨率 + density`（设置→关于手机→分辨率；或 `adb shell wm size` / `wm density`），我可以给到精确 px/dp。
- 沉浸模式下 insets 为 0；**分屏/自由窗口**下容器宽高变小，`fit()` 会重算，此时留白 = 新容器宽高代入同一公式。
- 刘海（displayCutout）在横屏会以 padding 形式占用一侧，实测会把该侧留白压缩数十 px。

---

## 7. 与 UU 参考图的对应

你给的图（911×456 的示意）里：左侧黑条放 `144 fps / 48.9 Mbps / 8 ms RTT / 0.0% loss / 4K auto` 与三个状态胶囊，右侧黑条放「操作 / 键盘 / 显示器 / 更多」竖排。按 §6.2 的几何，这就是**左右各 240 px（80 dp）的留白条**——一位数 Mbps 与 ms 级别的参数放在 80 dp 宽里偏挤，所以 UU 那张图应该是更宽的比例（≈ 21:9 或平板）。若要在 20:9 手机上复刻，建议参数面板用 2 行短标签（`144fps` / `49Mbps`）而不是整句，或把参数放在**竖屏的上/下 300 dp 宽带**里。

---

## 8. 已确认 / 未确认

**已确认（源码逐行核对）**
- 等比 contain、居中、整数除法对齐（`RemoteViewport.java:16-30`）
- 黑底来自 `RemoteVideoView` 自身背景，Surface 只有画面尺寸（`RemoteVideoView.java:275-277, 373-379`）
- 几何量可实时读取，含 scale/offset/keyboard 修正（`RemoteViewport.java:36-47`）
- 留白内触摸被丢弃（`RemoteVideoView.java:513, 170, 831`）
- 1x 时横向不可平移（`RemoteViewport.java:208-224`）
- 键盘不改 Surface 尺寸，只改 `visibleHeight`/`keyboardLift`（`:47, 56-65, 130-141`）
- 尺寸/分辨率/PiP 变化都会重新 `fit()`（`:378, 345-349, 226-231, 483-490`）

**未确认（不得当结论）**
- 未在真机跑过，实际像素未验证；`density` 与机型分辨率未知。
- 未验证刘海机型横屏时 `displayCutout` 对 `safeArea` padding 的实际数值。
- 未确认被控端常见分辨率分布（是否真有 21:9 超宽），这会影响"左右留白"是否成立。
- 未查看 `Cursor` 的完整绘制实现（只确认它用容器坐标 + viewport 偏移，`:1007-1008, 1102-1103`）。