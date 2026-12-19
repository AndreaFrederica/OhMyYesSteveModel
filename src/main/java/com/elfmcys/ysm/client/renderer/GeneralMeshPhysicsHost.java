package com.elfmcys.ysm.client.renderer;

import cc.sirrus.ysmlib.scene.*;
import com.elfmcys.ysm.YesSteveModel;
import com.elfmcys.ysm.client.entity.CustomEntity;
import net.minecraft.util.math.*;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.material.Material;
import org.joml.Matrix4f;
import java.util.*;

/** Minecraft-only sampling. One bounded neighborhood per game tick; no file scanning or chunk loading. */
final class GeneralMeshPhysicsHost {
    private record Fluid(AxisAlignedBB box,Vec3 flow,float density) {}
    private final List<AxisAlignedBB> solids=new ArrayList<>();
    private final List<Fluid> fluids=new ArrayList<>();
    private int sampledTick=Integer.MIN_VALUE;
    private double sampledX,sampledY,sampledZ;
    private boolean warned;
    private final cc.sirrus.ysmlib.scene.physics.ScenePhysicsMotion motion=new cc.sirrus.ysmlib.scene.physics.ScenePhysicsMotion();

    cc.sirrus.ysmlib.scene.physics.PhysicsEnvironment sample(CustomEntity<?> owner,GeneralMeshInstance instance,float partialTicks,double seconds) {
        var entity=owner.getEntity();var level=entity.world;
        double x=entity.prevPosX+partialTicks*(entity.posX-entity.prevPosX),y=entity.prevPosY+partialTicks*(entity.posY-entity.prevPosY),z=entity.prevPosZ+partialTicks*(entity.posZ-entity.prevPosZ);
        float yaw = entity instanceof net.minecraft.entity.EntityLivingBase living
                ? living.prevRenderYawOffset + partialTicks * MathHelper.wrapDegrees(living.renderYawOffset - living.prevRenderYawOffset)
                : entity.prevRotationYaw + partialTicks * MathHelper.wrapDegrees(entity.rotationYaw - entity.prevRotationYaw);
        Matrix4f placement = new Matrix4f().rotateY((float)Math.toRadians(180-yaw)).translate(0,.01f,0);
        placement.scale(owner.getWidthScale(),owner.getHeightScale(),owner.getWidthScale()).rotateY((float)Math.PI)
            .mul(instance.placement()).mul(SceneEntityRenderer.sourceToMeters(instance.frame().thirdPerson().coordinates()));
        var profile=instance.profile();var options=profile.hostPhysics();
        if(sampledTick!=entity.ticksExisted||Math.abs(entity.posX-sampledX)+Math.abs(entity.posY-sampledY)+Math.abs(entity.posZ-sampledZ)>2) {
            sampledTick=entity.ticksExisted;sampledX=entity.posX;sampledY=entity.posY;sampledZ=entity.posZ;solids.clear();fluids.clear();
            double radius=Math.max(1,profile.placement().actualHeight()*Math.max(owner.getWidthScale(),owner.getHeightScale())+
                Math.abs(profile.placement().x())+Math.abs(profile.placement().y())+Math.abs(profile.placement().z()));
            if(radius>8){warn("model extent exceeds the eight-metre host contact sampling radius");radius=8;}
            var region=new AxisAlignedBB(x-radius,y-radius,z-radius,x+radius,y+radius,z+radius);
            if(options.worldCollision())for(var box:level.getCollisionBoxes(null,region)) {
                if(solids.size()==4096){warn("nearby block collision shape budget exceeded (4096)");break;}solids.add(box);
            }
            var cursor=new BlockPos.MutableBlockPos();
            for(int bx=MathHelper.floor(region.minX);bx<=MathHelper.floor(region.maxX);bx++)for(int by=Math.max(0,MathHelper.floor(region.minY));by<=Math.min(256-1,MathHelper.floor(region.maxY));by++)
                for(int bz=MathHelper.floor(region.minZ);bz<=MathHelper.floor(region.maxZ);bz++) {
                    cursor.setPos(bx,by,bz);if(!level.isBlockLoaded(cursor))continue;
                    var state = level.getBlockState(cursor);
                    if (!(state.getBlock() instanceof BlockLiquid liquid)) continue;
                    if (fluids.size() == 4096) { warn("nearby fluid sampling budget exceeded (4096)"); continue; }
                    double h = 1 - BlockLiquid.getLiquidHeightPercent(state.getValue(BlockLiquid.LEVEL));
                    var flow = liquid.modifyAcceleration(level, cursor, entity, Vec3d.ZERO);
                    // Vanilla applies flow as tick displacement/acceleration, not a physical velocity field.
                    // One block/s is an explicit visual advection policy; gameplay flow is untouched.
                    fluids.add(new Fluid(new AxisAlignedBB(bx,by,bz,bx+1,by+h,bz+1),new Vec3((float)flow.x,(float)flow.y,(float)flow.z),state.getMaterial()==Material.LAVA?1.5f:1));
                }
        }
        var boxes=solids.stream().map(box->relative(box,x,y,z)).toList();
        var water=fluids.stream().map(fluid->new ScenePhysicsInput.Fluid(relative(fluid.box,x,y,z),fluid.flow,fluid.density)).toList();
        return motion.update(new ScenePhysicsInput(seconds,x,y,z,new Matrix4(placement.get(new float[16])),new Vec3(0,-9.8f,0),boxes,water,options));
    }
    private static ScenePhysicsInput.Box relative(AxisAlignedBB box,double x,double y,double z) {
        return new ScenePhysicsInput.Box(new Vec3((float)(box.minX-x),(float)(box.minY-y),(float)(box.minZ-z)),
            new Vec3((float)(box.maxX-x),(float)(box.maxY-y),(float)(box.maxZ-z)));
    }
    private void warn(String message){if(!warned){warned=true;YesSteveModel.LOGGER.warn("General model host physics: {}",message);}}
}
