# Oh My Yes Steve Model (1.12.2 Cleanroom)

<div align="center" style="display:flex; justify-content:center; gap:20px;">
  <img src="logo/main.png" alt="Oh My Yes Steve Model 图标" width="256" height="256">
  <img src="logo/Lib.png" alt="Oh My Yes Steve Model Lib 图标" width="256" height="256">
</div>

> 您可以根据[主许可证](./LICENSE)自由处理项目的资源，除了两个图标：它们使用[受限许可证](./LICENSE-ARTWORK.md)。如果您需要修改图标，请不要派生，而是直接替换它们；许可证赋予您分发的权利，但不允许修改。

---

本分支为 **Oh My Yes Steve Model** 的 **Minecraft 1.12.2 (Cleanroom / Java 25)** 移植版本，通过独立的 **OhMyYSMLib V2** 替代官方 YSM native 运行时，为 1.12.2 带来 YSM（V1/V2/V3）、CPM（Legacy/Remake）、MMD（PMX/PMD/VMD/VPD/PMM）、VRM/VRMA、FBX、glTF/GLB、BVH、Blockbench（`.bbmodel`）、Figura（含 Lua 脚本）、V3D 与 Bedrock 模型支持，并保留自研 native/GPU 加速能力（`ysmlib_skinning`、`ysmlib_physics`、`ysmlib_fbx`、`ysmlib_tangents`）与 ModularUI UF 现代界面。

## ⚠️ 警告

当前公开版本还未完成，不保证稳定性、数据安全、跨平台行为、API、代码结构或后续版本兼容性。请勿用于生产环境或重要存档，测试前务必备份游戏目录、世界和模型。

所有公开格式、Schema、内部协议和缓存布局均尚未冻结，在正式发布前大概率会有 break change，并且不做向后兼容。

## 许可证

- 除另有声明的内容外，本仓库的原创代码按 [Apache License 2.0](LICENSE) 开源。
- 图标美术资产（`logo/main.png` / `logo/Lib.png`）受 [LICENSE-ARTWORK.md](LICENSE-ARTWORK.md) 约束，不属于 Apache-2.0。
- Asset Container Spec、Model Schema、规范性 Proto 快照及一致性要求是独立于 YSM 和 Minecraft 的标准，按 [CC0 1.0 Universal](LICENSES/CC0-1.0.txt) 发布。
- 内置模型资产不属于 Apache-2.0；每个资产目录中的 `ysm.json` 是其许可证的权威清单。
- 项目包含直接拷贝或修改的第三方代码以及随包依赖，详见 [NOTICE.md](NOTICE.md)。

Apache-2.0 不覆盖上述图标、独立标准、内置资产或第三方作品；对应文件中的单独声明优先。
