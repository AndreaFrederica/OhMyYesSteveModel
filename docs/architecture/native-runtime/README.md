# Native and accelerator boundary

The OMYSM 1.12 host does not load or extract the official YSM native library. `ModelRuntimeBootstrap` initializes the Java-facing services from the separately installed OhMyYSMLib V2 dependency. The host build has no `ysm.native_path` input, native Gradle loader, or `System.load` entry point. The distributable check rejects official `ysm.dll`, `libysm.so`, and `libysm.dylib` names.

## OhMyYSMLib V2 accelerators

V2 owns its optional sidecars: skinning, Bullet physics, FBX parsing, and MikkTSpace tangents. They use the `ysmlib_*` names, are inventoried and digest-checked when packaged, and are extracted by V2's `NativeArtifacts` into its own cache. `spm-core`'s JNI boundary is shaded inside V2 while retaining the JNI export package. This is the library's accelerator lifecycle; it is not an official YSM runtime dependency.

Java implementations remain available where the service provides a fallback. Physics and format-specific accelerators can be initialized lazily. A missing accelerator must be handled according to that provider's contract rather than by loading an unrelated YSM library.

## Host rendering and memory

Minecraft, Forge, GL state and entity submission remain in the host. OMYSM's custom GL/native-render compatibility code is distinct from a platform YSM DLL. `NativeBuffer` is a host-owned NIO memory and file-view abstraction; it does not load a native model library. V2 model assets, imports, animation state and leases are owned through OhMyYSMLib APIs.

See [V2 packaging](../../../build.md), [model ownership](../model-management/ownership-and-lifecycle.md), and [asset conversion](../asset-pipeline/conversion-and-export.md) for their respective boundaries.
