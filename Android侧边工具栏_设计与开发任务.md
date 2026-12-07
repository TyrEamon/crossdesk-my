# CrossDesk Android：贴边快捷工具栏改造 v0.1

## 1. 背景与范围
- 仓库：https://github.com/TyrEamon/crossdesk-my ，基线分支 `dev`。本方案只面向 Android 原生客户端；暂不涉及 iOS、鸿蒙、Web、PC、服务器。
- 参考用户提供的 UU 远程截图：采用贴边纵向图标与文字入口。只借鉴交互，不复制品牌、图标资源或全部功能。
- 目标：键盘、操作模式、显示器及更多功能一步触达；可以收起工具栏，避免遮挡远程内容。默认右侧，可选左侧及旧悬浮球。
- 本次工作区中已创建目录，但容器不能解析 GitHub 域名，尚未完成 git clone。通过 GitHub 文件读取已检查 fork 的 README、Manifest、MainActivity、SessionControls。未改动仓库、未编译或实机验证。以下类名是建议，不代表已经存在。

## 2. 源码调查（已验证）
目录 `apps/android/app/src/main/java/cn/crossdesk/mobile/`。
- [MainActivity.java](https://github.com/TyrEamon/crossdesk-my/blob/dev/apps/android/app/src/main/java/cn/crossdesk/mobile/MainActivity.java)（读取 blob `18ed2784145d24f7b0b4afd7a3aab28dc294718f`）：`sessionScreen()` 创建 `RemoteVideoView`，将其加入 `safeArea`，创建 `SessionControls` 并注入 `Actions`；`controls.attachGamePad`、`attachMouseBar` 与 `video.videoBottomChanged` 负责叠加控件联动。`confirmDisconnect()` 已有断开确认，`end()` 负责释放会话与键鼠资源。
- [SessionControls.java](https://github.com/TyrEamon/crossdesk-my/blob/dev/apps/android/app/src/main/java/cn/crossdesk/mobile/SessionControls.java)（读取 blob `485406583726ef4083d473b5eda48c507867b83b`，653 行）：构造函数约 77–136 行，54dp `orb`/`orbFace`、拖动、3 秒空闲半缩回；`openMenu()` 约 281–352 行，带全屏 shield 的三/四列菜单，内部包含 controls、video、network 页面；310–326 行的功能可见性条件包含仅观看、原生触控、游戏模式、Windows 专属安全选项、隐私屏能力；`positionMenu()`、`layoutOrb()`、`constrainPanels()`、`onMeasure()`、`onLayout()` 是布局改造重点；`toggleKeyboard()`、`toggleMouse()`、`toggleNativeTouch()`、`toggleGame()`、`toggleViewOnly()` 已有行为，优先复用。`setPictureInPicture()` 已隐藏整层并关闭菜单/键盘。
- 现有 `RemoteKeyboard`、`RemoteVideoView`、`VirtualMouseBar`、`GamePadView`、`MobileUi`、`L10n` 需由执行方进一步读取，以确认完整接口、图层、触摸及本地化约定。
- [Android README](https://github.com/TyrEamon/crossdesk-my/blob/dev/apps/android/README.md) 说明 Android 8.0+、arm64、原生 Java/JNI/MiniRTC、输入方式、系统键盘、画中画、签名与测试。

## 3. 界面设计（建议值，真机验证后调整）
横屏默认右侧纵向工具栏，深色半透明底，轻量图标+短标签，宽 56–64dp，按钮至少 48×48dp，图标约 20–24dp，标签 10–12sp；使用现有 MobileUi 图标与 L10n，保持字号放大时可用。按顺序：
1. 操作：进入输入模式子面板，包含相对/绝对鼠标、虚拟鼠标、原生触控、游戏模式、仅观看；能力不支持时按原规则隐藏/禁用。
2. 键盘：单击直接调用现有键盘切换，不再打开控制菜单。
3. 显示器：直接调用已有显示器选择，允许单屏时按现有逻辑处理。
4. 更多：打开原 controls 菜单，保留全部功能，包括剪贴板、文件、画面、网络、隐私屏、音频、自动旋转、断开确认等。
5. 收起：缩成边缘手柄（明显、易点，触控区尽量 48dp，视觉宽度可更窄）；点击恢复。保持手动选择，不做频繁自动隐藏。面板开启期间允许通过现有返回逻辑关闭。

首版采用覆盖层，不改变远程画面的尺寸、比例、缩放或输入坐标系。仅工具栏与可见面板消费触摸；无面板时禁止全屏透明拦截层。工具栏覆盖到的区域通过收起恢复访问。虚拟鼠标、游戏控件、隐私提示、键盘不可被常驻工具栏遮挡；可按当前可用空间调整工具栏布局或临时缩为手柄。竖屏/窄窗口优先采用贴边紧凑布局，空间不足可切为底部横向工具栏，注意 IME 和虚拟鼠标避让。首版不新增 UU 截图的“显示桌面”“展开所有窗口”等尚未证实的远端能力。

## 4. 建议架构
- 保持 `SessionControls` 作为会话控制层和状态所有者，新增小型 `SessionEdgeToolbar`（建议类名），只负责展示、布局、点击回调、无会话或网络逻辑。
- 从 `openMenu()` 中抽取共享的 action 描述/可用性判断（例如 `SessionAction` 或小型枚举），复用当前回调及原有 `toggle...()`，不可维护两份不一致的权限判断。工具栏状态从现有控制状态派生；状态更新不要重建整个视频/会话视图。
- 旧悬浮球保留：新旧入口互斥。可以保存 UI 样式/左右侧偏好；首版展开/收起可仅按会话记忆，避免不必要的持久化修改。若设置改动过大，先以开发开关切换并在交付前说明。
- 将 `positionMenu()` 的锚点适配为活动入口，确保面板在安全区域内；现有 shield 仅在面板展开时生效。复用菜单关闭、按键释放、返回和 PiP 流程；避免任何控件触摸透传为远端点击。检查取消触摸、分屏、旋转、IME 与后台往返。
- 不修改 JNI/C++、MiniRTC、信令、鉴权、编码解码、输入映射或服务端协议。不调整现有应用身份/签名/服务端地址。保持 GPL 与第三方许可资料。

## 5. DeepSeek 执行指令
你是本项目的 Android 开发执行者，先读取上述源码和 README，并按以下流程完成：

第一阶段只做调查，不修改代码：记录当前 commit、工作区 git status、实际类及方法、完整现有功能和可见性条件、布局层级、键盘/PiP/游戏模式行为、编译环境。给架构师回报具体文件与行号、拟改文件及风险、最小改动方案。不要虚构文件或编译结果；不要覆盖现有未提交改动。

第二阶段（获得用户批准后）：以 dev 为基线，在独立分支 `feat/android-edge-toolbar` 实现上面的 v0.1。优先小步提交；不要推送或发布，除非用户明确批准。新增快捷入口但复用原有操作链路，保留原菜单与旧悬浮球作为回退。完成后给出 diff 统计、改动文件、编译日志、测试情况、未解决问题、测试 APK（如构建成功）和回退步骤。

## 6. 验收
- [ ] 键盘一击打开和收起，系统输入法/电脑键盘/组合键仍正常。
- [ ] 操作模式切换与原菜单同步；仅观看不提供输入入口；不支持的触控/隐私屏能力不会被绕过。
- [ ] 显示器、画面设置、剪贴板、文件、隐私屏、声音、网络状态、断开确认均保留。
- [ ] 常驻栏之外触摸正常传给远端；工具栏内的操作不引发远端误点击；长按拖拽、多指缩放、滚动均正常。
- [ ] 横竖屏、刘海/系统边缘手势、小窗口、IME 展开/收起、虚拟鼠标与游戏布局不冲突。
- [ ] 画中画和后台释放键鼠状态、隐藏工具栏，返回恢复同一会话；旧悬浮球回退正常。
- [ ] 不修改远程协议，不改变画面坐标与缩放；无崩溃、无明显持续重绘。
- [ ] Android README 的构建/测试步骤执行并记录实际结果：在 apps/android 下 `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug`（Windows 用 gradlew.bat），再根据 SDK/设备情况进行真机验证；如构建环境缺失，明确报告。自签 APK 可能无法覆盖官方签名 APK；不要为了安装而擅自卸载原应用、清除已保存的身份或密码。

设计状态：待用户确认和 DeepSeek 源码调查回报。
