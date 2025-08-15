package dmr.DragonMounts.common.capability;

import dmr.DragonMounts.common.handlers.DragonWhistleHandler.DragonInstance;
import dmr.DragonMounts.network.packets.DragonNBTSync;
import dmr.DragonMounts.server.entity.TameableDragonEntity;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.Getter;
import lombok.Setter;
import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.EffectCures;
import net.neoforged.neoforge.common.util.INBTSerializable;
import net.neoforged.neoforge.network.PacketDistributor;

public class DragonOwnerCapability implements INBTSerializable<CompoundTag> {

    @Setter
    @Getter
    private Player playerInstance;

    @Getter
    UUID ownerUuid;

    public Long lastCall;

    public int dragonsHatched;

    public ConcurrentHashMap<Integer, UUID> lastSummons = new ConcurrentHashMap<>();
    public ConcurrentHashMap<Integer, Integer> respawnDelays = new ConcurrentHashMap<>();
    public ConcurrentHashMap<Integer, CompoundTag> dragonNBTs = new ConcurrentHashMap<>();
    public ConcurrentHashMap<Integer, DragonInstance> dragonInstances = new ConcurrentHashMap<>();

    public boolean shouldDismount;

    // Client side synced configs
    public boolean cameraFlight = true;
    public boolean alternateDismount = true;

    public TameableDragonEntity createDragonEntity(Player player, Level world, int index) {
        setPlayerInstance(player);

        var instance = getDragonInstance(index);
        var nbt = dragonNBTs.get(index);
        var uuid = instance.getUUID();

        if (nbt != null) {
            Optional<EntityType<?>> type = EntityType.by(nbt);

            if (type.isPresent()) {
                Entity entity = type.get().create(world);
                if (entity instanceof TameableDragonEntity dragon) {
                    dragon.load(nbt);
                    dragon.setUUID(UUID.randomUUID());
                    dragon.setDragonUUID(uuid);

                    dragon.stopSitting();
                    dragon.setWanderTarget(Optional.empty());

                    setDragonToWhistle(dragon, index);

                    dragon.clearFire();
                    dragon.hurtTime = 0;
                    dragon.setHealth(Math.max(1, dragon.getHealth()));

                    // Cure the dragon of any effects to prevent for example poison or wither
                    dragon.removeEffectsCuredBy(EffectCures.PROTECTED_BY_TOTEM);

                    lastSummons.put(index, dragon.getUUID());

                    return dragon;
                }
            }
        }
        return null;
    }

    public DragonInstance getDragonInstance(int index) {
        return dragonInstances.get(index);
    }

    public void setDragonInstance(int index, DragonInstance instance) {
        dragonInstances.put(index, instance);
    }

    public void setDragonToWhistle(TameableDragonEntity dragon, int index) {
        dragon.setTame(true, true);
        dragon.setOwnerUUID(playerInstance.getGameProfile().getId());

        var wanderPos = dragon.getWanderTarget();
        var sit = dragon.isOrderedToSit();

        dragon.setWanderTarget(Optional.empty());
        dragon.setOrderedToSit(false);

        // noinspection removal
        var nbtData = dragon.serializeNBT(dragon.level.registryAccess());
        dragonNBTs.put(index, nbtData);

        if (!dragon.level.isClientSide && playerInstance instanceof ServerPlayer spPlayer) {
            PacketDistributor.sendToPlayer(spPlayer, new DragonNBTSync(index, nbtData));
        }

        var instance = new DragonInstance(dragon);
        dragonInstances.put(index, instance);

        dragon.setWanderTarget(wanderPos);
        dragon.setOrderedToSit(sit);

        lastSummons.put(index, dragon.getUUID());
    }

    public boolean isBoundToWhistle(TameableDragonEntity dragon) {
        if (dragon.getDragonUUID() != null) {
            return dragonInstances.values().stream()
                    .anyMatch(instance -> instance.getUUID().equals(dragon.getDragonUUID()));
        }

        return false;
    }

    @Override
    public CompoundTag serializeNBT(Provider provider) {
        CompoundTag tag = new CompoundTag();

        UUID owner = ownerUuid != null ? ownerUuid : (playerInstance != null ? playerInstance.getUUID() : null);
        if (owner != null) tag.putUUID("owner", owner);

        for (DyeColor color : DyeColor.values()) {
            int idx = color.getId();
            if (dragonNBTs.containsKey(idx)) {
                CompoundTag n = dragonNBTs.get(idx).copy();

                if (ownerUuid != null) {
                    tag.putUUID("ownerUuid", ownerUuid);
                } else if (playerInstance != null) {
                    tag.putUUID("ownerUuid", playerInstance.getUUID());
                }

                if (!n.contains("DragonUUID")) {
                    if (n.contains("dragonUUID")) {
                        try {
                            n.putUUID("DragonUUID", UUID.fromString(n.getString("dragonUUID")));
                        } catch (Exception ignored) {
                        }
                    }
                }

                tag.put("dragonNBT_" + idx, n);
            }
        }

        CompoundTag instancesTag = new CompoundTag();
        for (var e : dragonInstances.entrySet()) {
            CompoundTag it = e.getValue().writeNBT();
            if (owner != null && !it.contains("OwnerUUID")) it.putUUID("OwnerUUID", owner);
            instancesTag.put(e.getKey().toString(), it);
        }
        tag.put("dragonInstances", instancesTag);

        return tag;
    }

    @Override
    public void deserializeNBT(Provider provider, CompoundTag base) {
        UUID expected = ownerUuid != null ? ownerUuid : (playerInstance != null ? playerInstance.getUUID() : null);
        UUID payload = base.contains("owner") ? base.getUUID("owner") : null;

        if (expected != null && payload != null && !expected.equals(payload)) {
            return;
        }

        respawnDelays.clear();
        dragonNBTs.clear();
        dragonInstances.clear();

        for (DyeColor color : DyeColor.values()) {
            int idx = color.getId();
            String k = "dragonNBT_" + idx;
            if (base.contains(k)) {
                CompoundTag nbt = base.getCompound(k).copy();

                if (expected != null && !nbt.contains("OwnerUUID")) {
                    nbt.putUUID("OwnerUUID", expected);
                }

                if (expected != null && nbt.contains("OwnerUUID")) {
                    UUID inOwner = nbt.getUUID("OwnerUUID");
                    if (!expected.equals(inOwner)) {
                        continue;
                    }
                }

                dragonNBTs.put(idx, nbt);
            }
        }

        var instances = base.getCompound("dragonInstances");
        for (String jsKey : instances.getAllKeys()) {
            int key = Integer.parseInt(jsKey);
            CompoundTag it = instances.getCompound(jsKey);
            if (expected != null && it.contains("OwnerUUID")) {
                UUID inOwner = it.getUUID("OwnerUUID");
                if (!expected.equals(inOwner)) {
                    System.out.println(
                            "[DragonOwnerCap][WARN] DESER SKIP instance idx=" + key + " foreign owner=" + inOwner);
                    continue;
                }
            }
            var instance = new DragonInstance();
            instance.readNBT(it);
            dragonInstances.put(key, instance);
        }
    }

    public void bindIfNeeded(Player player) {
        if (player == null) return;
        if (playerInstance != player) this.playerInstance = player;
        if (ownerUuid == null) ownerUuid = player.getUUID();
    }
}
