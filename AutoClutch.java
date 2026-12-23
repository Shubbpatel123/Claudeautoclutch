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
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

public class AutoClutch implements ClientModInitializer {
    private static final double MIN_FALL = 3.5;   // shorter falls do no damage
    private static final double PLACE_HEIGHT = 2.8; // feet-to-ground distance within reach

    private KeyMapping toggleKey;
    private boolean enabled = true;
    private boolean placed = false;
    private int ticksSincePlace = 0;
    private int oldSlot = 0;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Toggle Auto Clutch", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_K, KeyMapping.Category.MISC));
        ClientTickEvents.START_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.gameMode == null) {
            placed = false;
            return;
        }

        while (toggleKey.consumeClick()) {
            enabled = !enabled;
            player.displayClientMessage(
                    Component.literal("Auto Clutch: " + (enabled ? "ON" : "OFF")), true);
        }

        // After landing: pick the water back up and return to the old slot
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

        if (!enabled || player.onGround() || player.isInWater() || player.isFallFlying()
                || player.getAbilities().flying || player.fallDistance < MIN_FALL
                || client.level.dimension() == Level.NETHER) {
            return;
        }

        int slot = findInHotbar(player, Items.WATER_BUCKET);
        if (slot == -1) return;

        Vec3 feet = player.position();
        BlockHitResult hit = client.level.clip(new ClipContext(
                feet, feet.add(0, -PLACE_HEIGHT, 0),
                ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, player));

        if (hit.getType() != HitResult.Type.BLOCK) return;
        if (!client.level.getFluidState(hit.getBlockPos()).isEmpty()) return; // already water or lava

        oldSlot = player.getInventory().getSelectedSlot();
        player.getInventory().setSelectedSlot(slot);
        player.setXRot(90f); // look straight down
        client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        placed = true;
        ticksSincePlace = 0;
    }

    private int findInHotbar(LocalPlayer player, Item item) {
        for (int i = 0; i < 9; i++) {
            if (player.getInventory().getItem(i).is(item)) return i;
        }
        return -1;
    }
}
