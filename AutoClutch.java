package com.example.autoclutch;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BoatItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

public class AutoClutch implements ClientModInitializer {

    private static final double MIN_FALL = 3.5;
    private static final double PLACE_HEIGHT = 2.8;
    private static final int BOAT_MOUNT_TICKS = 40;
    private static final double BOAT_INTERACT_DISTANCE_SQUARED = 16.0;

    private KeyMapping toggleKey;
    private boolean enabled = true;
    private KeyMapping boatKey;
    private boolean boatEnabled = true;
    private KeyMapping bridgeKey;
    private boolean bridgeEnabled = false;
    private int floorY = 0;

    private boolean placed = false;
    private int boatTicks = 0;
    private int boatMountDelay = 0;
    private int ticksSincePlace = 0;
    private int oldSlot = 0;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Toggle Water Clutch", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_K, KeyMapping.Category.MISC));

        boatKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Toggle Boat Clutch", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_B, KeyMapping.Category.MISC));

        bridgeKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Toggle Fruit Bridge", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_G, KeyMapping.Category.MISC));

        ClientTickEvents.START_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft client) {
        LocalPlayer player = client.player;

        if (player == null || client.level == null || client.gameMode == null) {
            placed = false;
            boatTicks = 0;
            return;
        }

        while (toggleKey.consumeClick()) {
            enabled = !enabled;
            player.displayClientMessage(
                    Component.literal("Water Clutch: " + (enabled ? "ON" : "OFF")), true);
        }

        while (boatKey.consumeClick()) {
            boatEnabled = !boatEnabled;
            player.displayClientMessage(
                    Component.literal("Boat Clutch: " + (boatEnabled ? "ON" : "OFF")), true);
        }

        while (bridgeKey.consumeClick()) {
            bridgeEnabled = !bridgeEnabled;
            floorY = BlockPos.containing(player.getX(), player.getY() - 0.5, player.getZ()).getY();
            player.displayClientMessage(
                    Component.literal("Fruit Bridge: " + (bridgeEnabled ? "ON" : "OFF")), true);
        }

        if (bridgeEnabled) bridge(client, player);

        // Mount the newly placed boat using an empty hand. A boat item in the
        // active hand can interfere with the entity interaction on some clients.
        if (boatTicks > 0) {
            if (player.isPassenger()) {
                player.getInventory().setSelectedSlot(oldSlot);
                boatTicks = 0;
                boatMountDelay = 0;
                return;
            }

            if (boatMountDelay > 0) {
                boatMountDelay--;
                return;
            }

            Entity closestBoat = null;
            double closestDistance = Double.MAX_VALUE;

            for (Entity entity : client.level.getEntitiesOfClass(
                    Entity.class,
                    player.getBoundingBox().inflate(5.0, 5.0, 5.0),
                    e -> e.getType().getDescriptionId().contains("boat")
                            || e.getType().getDescriptionId().contains("raft"))) {

                double distance = player.distanceToSqr(entity);
                if (distance < closestDistance) {
                    closestDistance = distance;
                    closestBoat = entity;
                }
            }

            if (closestBoat != null && closestDistance <= 9.0) {
                // Use the interaction packet while holding a non-boat item or
                // an empty slot, then check riding state on the next tick.
                client.gameMode.interact(player, closestBoat, InteractionHand.MAIN_HAND);
                boatMountDelay = 1;
            }

            boatTicks--;
            if (boatTicks == 0) {
                player.getInventory().setSelectedSlot(oldSlot);
                boatMountDelay = 0;
            }
            return;
        }

        // After landing: pick the water back up and return to the old slot.
        if (placed) {
            ticksSincePlace++;

            if (player.isInWater() || player.onGround()) {
                if (player.getMainHandItem().is(Items.BUCKET)) {
                    player.setXRot(90f);
                    client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
                }
                player.getInventory().setSelectedSlot(oldSlot);
                placed = false;
            } else if (ticksSincePlace > 40) {
                placed = false;
            }
            return;
        }

        if (player.onGround() || player.isInWater() || player.isFallFlying()
                || player.getAbilities().flying || player.isPassenger()
                || player.fallDistance < MIN_FALL) {
            return;
        }

        int slot = !enabled || client.level.dimension() == Level.NETHER
                ? -1 : findInHotbar(player, Items.WATER_BUCKET);

        boolean useBoat = slot == -1 && boatEnabled;
        if (useBoat) slot = findBoat(player);
        if (slot == -1) return;

        Vec3 feet = player.position();
        BlockHitResult hit = client.level.clip(new ClipContext(
                feet, feet.add(0, -PLACE_HEIGHT, 0),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, player));

        if (hit.getType() != HitResult.Type.BLOCK) return;
        if (!client.level.getFluidState(hit.getBlockPos()).isEmpty()) return;

        oldSlot = player.getInventory().getSelectedSlot();
        player.getInventory().setSelectedSlot(slot);
        player.setXRot(90f);
        client.gameMode.useItem(player, InteractionHand.MAIN_HAND);

        if (useBoat) {
            // Switch away from the boat item before interacting with the boat.
            // Prefer an empty hotbar slot; otherwise use any non-boat slot.
            int handSlot = findEmptyHotbarSlot(player);
            if (handSlot == -1) handSlot = findNonBoatHotbarSlot(player);
            if (handSlot != -1) {
                player.getInventory().setSelectedSlot(handSlot);
            }
            boatMountDelay = 1;
            boatTicks = BOAT_MOUNT_TICKS;
        } else {
            placed = true;
            ticksSincePlace = 0;
        }
    }

    // While you hold back, places blocks under you at the bridge height.
    private void bridge(Minecraft client, LocalPlayer player) {
        if (player.onGround()) {
            floorY = BlockPos.containing(player.getX(), player.getY() - 0.5, player.getZ()).getY();
        }

        if (!client.options.keyDown.isDown()
                || !(player.getMainHandItem().getItem() instanceof BlockItem)) return;

        Vec3 move = player.getDeltaMovement();

        for (int ahead = 0; ahead <= 2; ahead++) {
            BlockPos target = BlockPos.containing(
                    player.getX() + move.x * ahead, floorY, player.getZ() + move.z * ahead);

            if (!client.level.getBlockState(target).canBeReplaced()) continue;

            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos support = target.relative(side);
                if (client.level.getBlockState(support).canBeReplaced()) continue;

                Direction face = side.getOpposite();
                Vec3 point = Vec3.atCenterOf(support).add(
                        face.getStepX() * 0.5, 0, face.getStepZ() * 0.5);

                client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND,
                        new BlockHitResult(point, face, support, false));
                return;
            }
        }
    }

    private int findEmptyHotbarSlot(LocalPlayer player) {
        for (int i = 0; i < 9; i++) {
            if (player.getInventory().getItem(i).isEmpty()) return i;
        }
        return -1;
    }

    private int findNonBoatHotbarSlot(LocalPlayer player) {
        for (int i = 0; i < 9; i++) {
            if (!(player.getInventory().getItem(i).getItem() instanceof BoatItem)) return i;
        }
        return -1;
    }

    private int findBoat(LocalPlayer player) {
        for (int i = 0; i < 9; i++) {
            if (player.getInventory().getItem(i).getItem() instanceof BoatItem) return i;
        }
        return -1;
    }

    private int findInHotbar(LocalPlayer player, Item item) {
        for (int i = 0; i < 9; i++) {
            if (player.getInventory().getItem(i).is(item)) return i;
        }
        return -1;
    }
}
