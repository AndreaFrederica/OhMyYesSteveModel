# 因果缺口与差异

本页维护 NR 子系统尚未闭合的 allocator 与 cache identity；产品判断仍以[产品决策树](../../product-decisions/README.md)为 Root Authority。

## Q-02

**V2 accelerator 退出期的现实前提未闭合。** `NativeArtifacts` 负责 V2 accelerator 的提取和生命周期；当前没有官方 YSM native loader。仍需确认各 `ysmlib_*` sidecar 在短命 worker、TLS 析构和进程退出期间的关闭顺序，不能把 V2 accelerator 的 native 资源误当作官方 YSM runtime。

- 待补事实：V2 sidecar 是否仍有必须规避的加载线程退出或 TLS 析构失败；需要给出触发条件，或明确接受的长期保留边界。
- 当前判断：**Uncertain**，不能标成 Historical，更不能仅凭“看起来多余”删除。
- 支点与成本：若前提被证实消失，可收敛 V2 sidecar 的关闭协调；JNI 注册、调用期 owner 保活和跨线程对象关闭仍然必须存在。测试成本集中于加载线程退出、短命 worker、TLS 析构和进程退出，错误判断可能造成 accelerator 崩溃。

## Q-03

**Baked cache 的 option 身份依赖隐含调用前提。** [派生 cache](../../architecture/model-management/storage-and-cache.md)要求精确实际输入、选项和 ABI/profile 隔离。`BakedModelCache.bakeHash` 当前直接覆盖 container、resource name、texture hash，路径/profile 再区分平台、SIMD、bake version 与 cache ABI；`originVersion`、`forceCulling`、`forceTranslucent`、`hasPbr` 没有逐一进入 hash。当前生产调用有常量或容器派生来源，因此未证明日常路径存在错误复用。

- 待明确的接口前提：这些 option 是否永久被限定为 container/resource/profile 的函数，还是调用者可独立改变它们。
- 可选支点：收窄入口并固定推导，可减少外部自由组合；若需独立选项，则显式加入 cache identity 并承担缓存失效迁移。只改文档宣称“已覆盖”不解决前提缺口。
- 最小验证：保持其余输入不变，逐一改变实际可变 option，核对产物是否变化、key/profile 是否随之变化；现有名称含 `AndOptions` 的测试并未证明全部 option 维度。

## 跨子系统缺口

- 当帧 native fork/join 是否符合主循环约束见 [AN Q-01](../java-animation-and-integration/open-questions.md#q-01)。
- Legacy 图片策略与 raw 转换共同受用途策略约束，效果和成本见 [AP Q-04](../java-assets-and-presentation/open-questions.md#q-04)。
- 完整平台、codec、SIMD、GPU/driver 和真实导入语料仍未验证；这些缺口不能由静态索引或单元测试存在补成通过。
