# OMYSM 1.12 开发与实机回归

## 前置依赖

在独立的 OhMyYSMLib V2 工程执行 `gradlew build stageHostRuntime`。宿主只引用 `build/host-runtime` 中带 `mc1.12.2` 的单个前置 JAR。不要把它加入 `ysmImplementation`，也不要向本工程添加 SPM 模块。`ysm_runtime` 由 FML 独立发现，SPM 的版本、校验、打包与 JNI 桥接由 V2 负责。

本工程的 `local.properties` 示例（可用同名 `-P` 参数覆盖）：

```properties
omysmLibJar=D:/Projects/ysm/OhMyYSMLib/build/host-runtime/omysmlib-2.0.0-dev-mc1.12.2.jar
modularUiUfJar=D:/Projects/sfr/smoothfont-replacement/external/ModularUI/build/libs/modularui-3.4.0-dev.jar
```

`prepareNamedModularUi` 只处理开发环境的 UF dev JAR，不更改原文件。Gradle 启动任务将该副本放入对应实例的 `mods/`，不要再向开发 JVM 的 classpath 添加 UF，否则 Foundation 会将 ModernConfig 与 Minecraft 分配给不同的类加载器。正式部署需要另装对应的 Modular UI UF 发布包，不分发 named 开发副本。配置使用 UF 提供的 ModernConfig，不迁移旧配置。

设置页面使用 UF 3.4 的 `ModernConfigScreen` 和 `ConfigSchema`，与 UIE/NFR 共用 ModernConfig 组件，不需要安装 UIE/NFR。此处使用的是本地 UF `492b42aa` 对应版本，3.3 缺少共享导航和主题。设置跟随 UF 的 Sodium/Legacy 主题偏好，版本号不代表已公开发布。模型库等业务界面继续使用 UF XML。

## 模型库与图标

`ui/pages/catalog/index.xml` 组合 `ui/components/tool.xml`，`CatalogLayout` 按逻辑尺寸计算卡片、分页及预览区域。窄屏用“模型预览”切换，宽屏将预览放在右侧。分类和预览保留文字，侧栏、标识符、返回、翻页和纹理切换使用带悬停提示的图标。

`UiIcon` 给模型库和外观预览页共用。修改枚举顺序或图形后，在项目根目录用 Python 3.10+ 和 Pillow 执行 `python tools/draw_icons.py`，将生成的 `assets/ysm/texture/ui/actions.png` 与源码一起保留。图集每格 32 像素，中央 24 像素为绘制区，周围留白防止线性过滤串色。运行和 Gradle 构建不需要 Python。

## 验证

- `gradlew uiTest verifyStandaloneDependencies verifyBuiltinModelIndex`：运行独立宿主测试，检查最终主模组不含前置、UF 和测试驱动，并检查内置模型完整转换。
- `gradlew runWorldTest`：需要图形环境，自动启动 Cleanroom，进入独立平坦世界，从 XML 模型库进入设置，操作第一个开关，分别取消、应用和确认恢复，再返回模型库搜索 `misc/1_alex`、清除搜索、切换授权分类并翻到第二页、返回全部模型和打开模型包，再通过 UF 的指针处理入口点击不同于当前模型的卡片，验证会话、模型选择与实际渲染目标，退出页面后再次验证。仅在测试用客户端执行，不要同时运行其他编译任务或手动操作该窗口。驱动单独打包到 `build/world-test/game/mods`，不得放进日常游戏实例。
- `build/world-test/game/` 保留隔离存档、日志、`settings.png`、`effects.png`、`page-two.png`、`root.png`、`pack.png`、`selected.png`、`compact-detail.png`、`wide.png`、`third-person.png` 和 `selection.ok`。再次运行使用同一测试存档，重新选择不同模型。每次启动前清除上次的成功凭证，提前关闭窗口不算成功。截图仍需人工检查图像是否正确；哈希吻合不代表绘制结果无误。

这里只覆盖开发环境下的集成服务器。独立服务端、多客户端、Outlands 和发布包加载需分别验证。

### UF 深度上下文

1.12 需要包含 `GuiContext.draw3D` 的本地 UF 3.4.0 更新版，仅凭版本号不能区分旧构建。模型卡片、材质卡片和两个页面的独立预览经 `ModelViewport` 调用 UF；不再由宿主清理深度缓冲。相机左键旋转、右键平移、滚轮缩放、中键复位。外观页使用 `ui/pages/appearance`，动作名称按可用宽度截断，悬停查看完整名称。

`runWorldTest` 在真实 GUI 帧中运行 `DepthProbe`，检查共享深度、空裁剪、嵌套隔离、重复使用和异常恢复；还会验证四种手势的像素变化，操作外观页的动作、翻页、复位和返回。截图位于 `build/world-test/game/`，包括 `compact-detail.png`、`wide.png`、`appearance.png` 和 `appearance-wide.png`。

`LayerProbe` 在同一个 GUI 帧内验证 UF 颜色合成器，读回重叠不透明/半透明矩形、嵌套 50% 透明度、顺序滤镜、模糊边缘和模板裁剪，检查回调异常后的帧缓冲绑定。`build/world-test/game/layer-comparison.png` 是直接截取的六组 GPU 绘制结果。该测试只在隔离测试模组中运行，生产版本不读回像素。
