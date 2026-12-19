# V2 JNI and host memory

OMYSM's JNI accelerators belong to OhMyYSMLib V2. The host consumes V2 services and does not declare a JNI loader or bind the official YSM native ABI. V2 packages its own `ysmlib_*` accelerator artifacts with provenance and digests; see [Native and accelerator boundary](README.md).

## Ownership rules

- `ByteData` and other immutable V2 values define their own copy and view contracts. A read-only NIO view does not transfer ownership.
- For any V2 call accepting a view, retain the owning value until the synchronous call returns. Copy bytes when data must outlive that call.
- Close V2 `ImportResult`, `ModelAsset.Lease`, sessions and provider resources at their documented owner boundary. Do not retain a view after its owner closes.
- Host `UniBuffer`/`NativeBuffer` instances are host memory owners, separate from V2's `ByteData` and JNI allocations. Close them through the host API; never infer ownership from a raw address or a direct `ByteBuffer` alone.
- A V2 accelerator's handles and buffers are owned by that provider and must not cross into host catalog/session ownership.

V2 owns the native call and accelerator resource lifecycle. The host owns Forge packet buffers, catalog publication, Minecraft textures, GL objects, and the lifetime of values it passes to V2.
