# 构建指南

OMYSM 1.12 使用单独构建的 OhMyYSMLib V2。主 Mod 通过 `omysmLibJar` 引入 Lib；V2 按锁文件校验并打包 `spm-core`，不会查找或加载官方 YSM native 库。

## 开发环境运行

1. 构建并 staging Lib V2：

   ```powershell
   cd D:\Projects\ysm\OhMyYSMLib
   .\gradlew.bat stageHostRuntime
   ```

2. 在主 Mod 的 `local.properties` 中将 `omysmLibJar` 指向生成的 `build/host-runtime/omysmlib-2.0.0-dev-mc1.12.2.jar`。ModularUI UF 的开发 JAR 通过 `modularUiUfJar` 指定。
3. 在主 Mod 根目录运行客户端：

   ```powershell
   .\gradlew.bat runClient
   ```

## 构建 JAR

在主 Mod 根目录运行：

```powershell
.\gradlew.bat shadowJar
```

最终 Mod JAR 位于 `build/libs/`。Lib V2 的平台 sidecar 属于 OhMyYSMLib 自有加速器，与官方 YSM native 不同；跨平台 Lib 分发可通过 `omysmAcceleratorRoot` 和 `omysmAcceleratorPlatform` 指定已校验的加速器构建产物。
