# OhMyYSMLib V2

Java 17 核心库，附独立的 Forge 1.12.2 加载入口（`ysm_runtime`）。用 JDK 25 运行 `./gradlew build stageHostRuntime`，离线可追加 `--offline -PspmMirror=../research/spm-pin`。镜像必须为锁定制品的 Maven 根目录，不能绕过哈希校验。

1.12 宿主通过 `local.properties` 的 `omysmLibJar` 指向 `build/host-runtime/omysmlib-2.0.0-dev-mc1.12.2.jar`。部署时该文件与主模组、Modular UI UF 分开安装，不使用 thin JAR，不另装 spm-core。JOML 为共享接口，由宿主环境提供。`distributionTest` 只使用前置成品、JOML 和测试运行器验证历史模型。

锁定清单取自 Sparkle-Morpher 3ee35b7e 的 gradle/spm-core-artifacts.json。V2 校验并内部打包上游模块，除 Rust JNI 导出名绑定的 `dev.spm.core.nativejni` 外均迁入私有命名空间。客户端只使用 `YsmRuntime` 和库自己的接口；`ModelLibrary.Session` 承载预算与取消，`Imported` 须关闭。

## 归属与迁移

- L0: 上游 parser、format-ysm、scene、render-cpu、native-jni。不要复制解析器。库内部管理 ImportResult 与 ModelSource。
- L1: shared/ 下候选贡献不可依赖宿主。首先验证 glTF sparse；上游采纳并升级锁定版本后删重复实现，保留测试。
- L2: formats/、physics/、media/ 独立维护 PMX/VMD、VRM、FBX、CPM 等。上游是否接收不能阻断交付。
- L3: 平台负责启动、分发与 GPU。V1 留在原仓作为行为参考。先比较几何、动作、资源和生命周期，再退出旧实现。

## 1.12 UI 宿主约定

宿主资源 assets/ysm/ui/ 按 app/、pages/{catalog,appearance,actions,settings}/、components/、theme/ 组织 Modular UI UF XML；Java client/ui/ 下用相同功能名组织路由、store、actions、配置绑定、预览视口。页面布局、可复用组件和状态绑定优先 XML；Java 负责游戏事件和自定义绘制。参考 SPM 的模型管理流程，不依赖其 Minecraft 前端。ModernConfig 放在宿主，不读取旧配置，须测试默认值、取消、保存重启与服务端隔离。按 Cleanroom / Outlands 分别验收资源重载、缩放、中文和模型切换。

## 已迁入的独有模块

正式 Lib V2 JAR 内含对应平台的四个本机组件（skinning、physics、FBX、MikkTSpace 切线）、哈希及来源归档。首次使用时，Lib 校验哈希并原子解包到 `ysmlib/natives/bundled/<平台>-<架构>/<哈希>/`，无需手工安装本机库。`hostRuntimeDistribution` 是可选的单平台 ZIP，只把 Lib V2 JAR 排进 `mods/`；宿主模组和 Modular UI UF 仍需安装。跨平台打包可通过 `-PomysmAcceleratorRoot` 和 `-PomysmAcceleratorPlatform` 指定已构建并附来源记录的目录。

`scene/contracts`、`scene/math`、`formats/mmd`、`formats/bvh`、`physics/wasm` 来自 OhMyYesSteveModel 的 d2536542747a1aa5c02594827f579171c525843c（Apache-2.0）。数学模块仅保留高级模型所需的变形参考实现、曲线/动作采样与预览时间线。MMD 的合成 Saba 对照数据附来源与哈希；toon 资源保留其 MIT 声明，Bullet 3.25 WASM 的许可证及修改记录随模块资源分发。尚未把 MMD 的每顶点混合蒙皮、物理与材质强行降级为单一 SPM 网格；跨引擎投影需对照测试。

## 图标、许可与第三方归属（含 `spm-core`）

- **代码许可**：本项目自研代码采用 [Apache License 2.0](LICENSE)。
- **图标许可**：`logo/Lib.png`（打包为 `oh-my-ysm-lib.png`，承袭自 OhMyYSMLib V1 1.20）不适用 Apache-2.0，单独适用 [LICENSE-ARTWORK.md](LICENSE-ARTWORK.md)。
- **`spm-core` 归属说明**：本库内部集成并重定位打包了 Sparkle's Morpher 的 `spm-core`（MIT License，`Copyright (c) 2026 Marciken (Micaftic)`，完整文本见 [licenses/spm-core.txt](src/main/resources/licenses/spm-core.txt)）。`spm-core` 本身参考了 OhMyYSMLib V1 并由上游独立重新实现；本库遵循其 MIT 许可证进行内部复用。完整第三方许可与来源说明见 [NOTICE.md](NOTICE.md)。
