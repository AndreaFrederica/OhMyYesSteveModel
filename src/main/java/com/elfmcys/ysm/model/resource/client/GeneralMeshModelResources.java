package com.elfmcys.ysm.model.resource.client;

import cc.sirrus.ysmlib.v2.ScenePreparation;
import cc.sirrus.ysmlib.SceneDiskCache;
import cc.sirrus.ysmlib.scene.*;
import cc.sirrus.ysmlib.scene.io.ReadLimits;
import cc.sirrus.ysmlib.scene.mmd.MmdMaterials;
import cc.sirrus.ysmlib.scene.vrm.VrmDocument;
import cc.sirrus.ysmlib.scene.vrm.VrmMaterials;
import com.elfmcys.ysm.YesSteveModel;
import com.elfmcys.ysm.client.renderer.*;
import com.elfmcys.ysm.model.resource.client.render.*;
import com.elfmcys.ysm.util.RenderUtil;
import java.io.IOException;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;

/** One target payload: worker-prepared immutable assets and render-owner publication, shared through existing leases. */
public final class GeneralMeshModelResources implements RenderTargetResources, AutoCloseable {
    /** General scenes may contain several 4K source images; keep this larger budget explicit and bounded. */
    public static final ReadLimits DEFAULT_LIMITS = new ReadLimits(1024 * 1024 * 1024, 100_000_000, 4 * 1024 * 1024);
    private final ScenePackageAssets assets;
    private final ReadLimits limits;
    private final GeometryFrame variants;
    private final SceneAsset gltf;
    private final VrmDocument vrm;
    private final VrmMaterials.Frame vrmInitialMaterials;
    private final MmdMaterials mmd;
    private final MmdTextureBindings mmdTextures;
    private final Map<Integer,MmdMaterials> pmmMaterials;
    private final Map<Integer,MmdTextureBindings> pmmTextures;
    private final List<SceneAnimation> animations;
    private final SceneModelProfile profile;
    private PreparedSceneTextures preparedTextures;
    private GltfRenderResources gltfPrograms;
    private VrmRenderResources vrmPrograms;
    private MmdRenderResources mmdPrograms;
    private Map<Integer,MmdRenderResources> pmmPrograms=Map.of();
    private SceneTexturePublication.Binding<?, ?> binding;
    private Map<PreparedSceneTextures.Key,Integer> textureIds;
    private boolean closed;

    private GeneralMeshModelResources(ScenePackageAssets assets, ReadLimits limits, GeometryFrame variants,
                                      SceneAsset gltf, VrmDocument vrm, VrmMaterials.Frame vrmInitialMaterials,
                                      MmdMaterials mmd, MmdTextureBindings mmdTextures,
                                      Map<Integer,MmdMaterials> pmmMaterials, Map<Integer,MmdTextureBindings> pmmTextures,
                                      PreparedSceneTextures preparedTextures,List<SceneAnimation> animations, SceneModelProfile profile) {
        this.assets=assets;this.limits=limits;this.variants=variants;this.gltf=gltf;this.vrm=vrm;
        this.vrmInitialMaterials=vrmInitialMaterials;this.mmd=mmd;
        this.mmdTextures=mmdTextures;this.preparedTextures=preparedTextures;
        this.pmmMaterials=Map.copyOf(pmmMaterials);this.pmmTextures=Map.copyOf(pmmTextures);
        this.animations=List.copyOf(animations);
        this.profile = profile;
    }
    public SceneModelProfile profile() { return profile; }

    /** True only when the source supplied an explicit .omysm.json profile. */
    public boolean hasAuthoredProfile() {
        return assets.source().files().containsKey(SceneModelProfile.PACKAGE_PATH);
    }

    /** CPU work only. Playback probing uses a private, immediately closed Lib session. */
    public static GeneralMeshModelResources prepare(ScenePackage source, ReadLimits limits, BooleanSupplier cancelled) throws IOException {
        return prepare(() -> source,limits,cancelled,null,event->{});
    }
    public static GeneralMeshModelResources prepare(SceneDiskCache.Build<ScenePackage> read, ReadLimits limits, BooleanSupplier cancelled,
            SceneDiskCache cache, java.util.function.Consumer<SceneDiskCache.Event> progress) throws IOException {
        return ScenePreparation.prepare(read, limits, cancelled, cache, event -> {
            progress.accept(event);
            if (!event.state().equals("checking")) YesSteveModel.LOGGER.info(
                    "General scene cache item={} stage={} state={} elapsedMs={} reason={}",
                    event.item(), event.stage(), event.state(), event.elapsedMillis(), event.reason());
        }, (assets, initial, variants, profile, gltf, mmd, images, session) -> {
            var source = assets.source();
            for (var diagnostic : initial.diagnostics()) {
                YesSteveModel.LOGGER.warn("MMD compatibility {} source={} location={} message={}",
                        diagnostic.severity(), source.model().path(), diagnostic.location(), diagnostic.message());
            }
            var vrm = assets.model() instanceof ScenePackageAssets.Vrm document ? document.value() : null;
            if (vrm != null && !assets.source().files().containsKey(SceneModelProfile.PACKAGE_PATH)) {
                profile = com.elfmcys.ysm.client.animation.VrmPlayerDefaults.configure(assets, profile);
            }
            var vrmInitialMaterials = initial.vrmMaterials();
            MmdTextureBindings mmdTextures = null;
            var pmmMaterials = new LinkedHashMap<Integer,MmdMaterials>();
            var pmmTextures = new LinkedHashMap<Integer,MmdTextureBindings>();
            var requests=new LinkedHashSet<PreparedSceneTextures.Key>();
            String owner=mmdOwner(assets);
            if(gltf!=null) {
                var used=new HashSet<Integer>();
                for(var draw:variants.draws()) for(var primitive:draw.geometry().primitives()) {
                    int index=primitive.material();
                    if(index>=0 && used.add(index)) requests.addAll(new GltfTextureBindings(owner,gltf,gltf.materials().get(index)).requests());
                }
            } else if (vrm != null) {
                var used=new HashSet<Integer>();
                for(var draw:variants.draws()) for(var primitive:draw.geometry().primitives()) {
                    int index=primitive.material();
                    if(index>=0 && used.add(index)) requests.addAll(new VrmTextureBindings(owner,vrm.scene(),vrmInitialMaterials.materials().get(index)).requests());
                }
            } else {
                if (assets.model() instanceof ScenePackageAssets.Pmm pmm) {
                    for (var model : pmm.value().models()) {
                        var child=pmm.models().get(model.index());
                        if (!(child instanceof ScenePackageAssets.Pmx) && !(child instanceof ScenePackageAssets.Pmd)) continue;
                        var materials=child instanceof ScenePackageAssets.Pmx pmx
                                ?cc.sirrus.ysmlib.YsmRuntime.scenes().materials(pmx.value())
                                :cc.sirrus.ysmlib.YsmRuntime.scenes().materials(((ScenePackageAssets.Pmd)child).value());
                        var childOwner=assets.dependencies().getOrDefault(
                                new ScenePackageAssets.Reference(source.model().path(),model.path()),model.path());
                        var bindings=new MmdTextureBindings(childOwner,materials);
                        pmmMaterials.put(model.index(),materials);pmmTextures.put(model.index(),bindings);requests.addAll(bindings.requests());
                    }
                    for (var accessory : pmm.value().accessories()) {
                        var child = assets.documents().get("@pmm/accessory/" + accessory.index());
                        if (!(child instanceof ScenePackageAssets.Pmx) && !(child instanceof ScenePackageAssets.Pmd)) continue;
                        var materials = child instanceof ScenePackageAssets.Pmx pmx
                                ? cc.sirrus.ysmlib.YsmRuntime.scenes().materials(pmx.value())
                                : cc.sirrus.ysmlib.YsmRuntime.scenes().materials(((ScenePackageAssets.Pmd) child).value());
                        int sourceId = Integer.MIN_VALUE + accessory.index();
                        var childOwner = assets.dependencies().getOrDefault(
                                new ScenePackageAssets.Reference(source.model().path(), accessory.path()), accessory.path());
                        var bindings = new MmdTextureBindings(childOwner, materials);
                        pmmMaterials.put(sourceId, materials); pmmTextures.put(sourceId, bindings);
                        requests.addAll(bindings.requests());
                    }
                    if (!pmmTextures.isEmpty()) mmdTextures=pmmTextures.values().iterator().next();
                } else {
                    mmdTextures=new MmdTextureBindings(owner,mmd);requests.addAll(mmdTextures.requests());
                }
            }
            long downsampled=images.images().values().stream()
                    .filter(image -> image.metadata().containsKey("downsampleFactor")).count();
            if (downsampled > 0) {
                YesSteveModel.LOGGER.info("Downsampled general scene textures source={} count={} details={}",
                        source.model().path(), downsampled,
                        images.images().values().stream().map(image -> image.metadata().get("downsampleFactor"))
                                .filter(Objects::nonNull).toList());
            }
            var prepared=PreparedSceneTextures.prepare(images,requests,limits,cancelled,session);
            active(cancelled);
            return new GeneralMeshModelResources(assets, limits, variants, gltf, vrm, vrmInitialMaterials,
                    mmd, mmdTextures, pmmMaterials, pmmTextures, prepared, initial.animations(), profile);
        });
    }
    public ScenePackageAssets assets() { return assets; }
    public ReadLimits limits() { return limits; }
    public SceneAsset gltf() { return gltf; }
    public VrmDocument vrm() { return vrm; }
    public VrmMaterials.Frame vrmInitialMaterials() { return vrmInitialMaterials; }
    public MmdMaterials mmd() { return mmd; }
    public List<SceneAnimation> animations() { return animations; }

    private static String mmdOwner(ScenePackageAssets assets) {
        if (assets.model() instanceof ScenePackageAssets.Pmm pmm) {
            for (var model : pmm.value().models()) {
                var child = pmm.models().get(model.index());
                if (child instanceof ScenePackageAssets.Pmx || child instanceof ScenePackageAssets.Pmd) {
                    return assets.dependencies().getOrDefault(
                            new ScenePackageAssets.Reference(assets.source().model().path(), model.path()),
                            model.path());
                }
            }
        }
        return assets.source().model().path();
    }

    public void publish(BooleanSupplier cancelled) throws Exception {
        publish(MinecraftSceneTextureHost.INSTANCE,
                Integer::intValue,cancelled);
    }
    /** Same transaction with an explicit host for graphics verification and alternate host adapters. */
    public <I> void publish(SceneTexturePublication.Host<I> host, ToIntFunction<I> ids, BooleanSupplier cancelled) throws Exception {
        long started=System.nanoTime();
        RenderUtil.assertOnMinecraftThread();
        if(closed || binding!=null) throw new IllegalStateException("Scene target is no longer publishable");
        active(cancelled);
        GltfRenderResources newGltf=null;VrmRenderResources newVrm=null;MmdRenderResources newMmd=null;
        Map<Integer,MmdRenderResources> newPmm=new LinkedHashMap<>();
        SceneTexturePublication.Binding<PreparedSceneTextures.Key, I> newBinding=null;
        try {
            if(gltf!=null) newGltf=new GltfRenderResources(assets.source().model().path(),gltf,variants);
            else if(vrm!=null) newVrm=new VrmRenderResources(assets.source().model().path(),vrm.scene(),variants,vrmInitialMaterials);
            else if (!pmmMaterials.isEmpty()) {
                for (var entry:pmmMaterials.entrySet())
                    newPmm.put(entry.getKey(),new MmdRenderResources(entry.getValue(),pmmTextures.get(entry.getKey())));
            } else newMmd=new MmdRenderResources(mmd,mmdTextures);
            active(cancelled);
            newBinding=SceneTexturePublication.publish(preparedTextures,host,cancelled);
            var resolved=new LinkedHashMap<PreparedSceneTextures.Key,Integer>();
            for(var entry:newBinding.mappings().entrySet()) {
                int id=ids.applyAsInt(entry.getValue());
                if(id==0 || !org.lwjgl.opengl.GL11C.glIsTexture(id)) throw new IllegalStateException("Scene host returned an unpublished texture");
                resolved.put(entry.getKey(),id);
            }
            active(cancelled);
            gltfPrograms=newGltf;vrmPrograms=newVrm;mmdPrograms=newMmd;pmmPrograms=Map.copyOf(newPmm);
            if (mmdPrograms==null && !pmmPrograms.isEmpty()) mmdPrograms=pmmPrograms.values().iterator().next();
            textureIds=Map.copyOf(resolved);binding=newBinding;
            preparedTextures=null;
            YesSteveModel.LOGGER.info("General scene GPU publication source={} elapsedMs={} textures={}",assets.source().model().path(),(System.nanoTime()-started)/1_000_000,textureIds.size());
        } catch(Exception|Error failure) {
            var failedResources=new ArrayList<AutoCloseable>();failedResources.add(newBinding);failedResources.add(newMmd);failedResources.addAll(newPmm.values());failedResources.add(newVrm);failedResources.add(newGltf);
            for(AutoCloseable resource:failedResources) if(resource!=null) {
                try { resource.close(); } catch(Exception cleanup) { failure.addSuppressed(cleanup); }
            }
            throw failure;
        }
    }
    public GltfRenderResources gltfPrograms() { requirePublished();return gltfPrograms; }
    public VrmRenderResources vrmPrograms() { requirePublished();return vrmPrograms; }
    public MmdRenderResources mmdPrograms() { requirePublished();return mmdPrograms; }
    public MmdMaterials mmdMaterials(int sourceModel) { return pmmMaterials.getOrDefault(sourceModel,mmd); }
    public MmdRenderResources mmdPrograms(int sourceModel) { requirePublished();return pmmPrograms.getOrDefault(sourceModel,mmdPrograms); }
    public Set<Integer> pmmSourceModels() { return pmmMaterials.keySet(); }
    public int textureId(PreparedSceneTextures.Key key) {
        requirePublished();var id=textureIds.get(key);
        if(id==null) throw new IllegalArgumentException("Texture is outside this scene target publication: "+key);return id;
    }
    public void requirePublished() {
        RenderUtil.assertOnMinecraftThread();
        if(closed || binding==null) throw new IllegalStateException("Scene target is not published or has been closed");
    }
    @Override public void close() {
        if (closed) return;
        // A cancelled worker owns only the prepared CPU payload, before any GL publication.
        if (binding != null || gltfPrograms != null || vrmPrograms != null || mmdPrograms != null)
            RenderUtil.assertOnMinecraftThread();
        closed = true;
        preparedTextures = null;
        RuntimeException failure=null;
        var resources=new LinkedHashSet<AutoCloseable>();resources.add(binding);resources.add(mmdPrograms);resources.addAll(pmmPrograms.values());resources.add(vrmPrograms);resources.add(gltfPrograms);
        for(AutoCloseable resource:resources) if(resource!=null) {
            try { resource.close(); } catch(Exception error) {
                if(failure==null) failure=new IllegalStateException("Cannot release scene target publication",error);else failure.addSuppressed(error);
            }
        }
        binding=null;mmdPrograms=null;pmmPrograms=Map.of();vrmPrograms=null;gltfPrograms=null;textureIds=null;
        if(failure!=null) throw failure;
    }
    private static void active(BooleanSupplier cancelled) {
        if(cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Scene target preparation/publication cancelled");
    }
}
