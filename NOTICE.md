# 注意与第三方许可声明（NOTICE）

## 项目代码与图标许可

- OhMyYSMLib V2 自研代码适用 [LICENSE](LICENSE)（Apache License 2.0）。
- `logo/Lib.png` 及分发包根目录中的 `oh-my-ysm-lib.png` 图标不属于 Apache License 2.0，单独适用 [LICENSE-ARTWORK.md](LICENSE-ARTWORK.md)，保留版权并授予有限展示与随项目分发许可。项目名称可自由使用；名称的使用不授予图标权利。

## `spm-core` 使用与授权说明

OhMyYSMLib V2 在构建期通过哈希锁定清单（`gradle/spm-core.lock.json`，随包位于 `META-INF/ysmlib/spm-core.lock.json`）内部集成并重定位打包了 Sparkle's Morpher 的 `spm-core` 运行时核心（除与 Rust JNI 导出名绑定的 `dev.spm.core.nativejni` 外，均迁入私有命名空间 `cc.sirrus.ysmlib.internal.spm`）。

- **上游项目**：Sparkle's Morpher / `spm-core`（锁定基线 `3ee35b7e`）
- **许可证**：MIT License，`Copyright (c) 2026 Marciken (Micaftic)`，完整许可文本见 `licenses/spm-core.txt`
- **演进关系说明**：`spm-core` 在设计上参考了 OhMyYSMLib V1 并由其作者独立重新实现；OhMyYSMLib V2 遵循 MIT 许可证将其作为内部核心引擎复用，同时保留并继续维护 OhMyYSMLib 自身的格式适配（CPM / MMD / VRM / FBX / glTF / BVH）、媒体管线与可选原生加速模块。
- **商标声明**："Sparkle's Morpher"、"SPM" 及其徽标归其版权持有人所有；MIT 许可仅授予著作权许可，不授予商标权。

## 其他随包第三方组件

本库通过依赖打包或源码集成方式包含以下第三方组件，各组件保留其原始许可证与版权声明（完整文本随包位于 `licenses/` 或模块资源目录）：

- **Apache Commons Compress / IO / Codec / Lang**（Apache-2.0）
- **Gson**（Apache-2.0）、**Aircompressor**（Apache-2.0）、**TwelveMonkeys**（BSD-3-Clause）、**Bouncy Castle**（MIT-like）、**XZ for Java**（Public Domain / 0BSD）
- **Chicory / ASM**（Apache-2.0 / BSD-3-Clause）
- **Concentus**（BSD-style Opus/SILK，`licenses/concentus/LICENSE`）
- **JOrbis**（LGPL-2.1，`licenses/jorbis-0.0.17/`，对应源码随包提供）
- **libavif / libaom / WASI**（`licenses/libavif-1.4.2/`、`licenses/libaom-3.13.1/`）
- **Bullet 3.25**（zlib，`licenses/bullet-3.25/LICENSE.txt`）
- **CustomPlayerModel**（`licenses/custom-player-model/LICENSE.txt`）
- **MMD Toon 资源**（MIT，`ysmlib/mmd/toon/LICENSE.txt`）

本清单是合规辅助材料，不替代各上游许可证正文。
