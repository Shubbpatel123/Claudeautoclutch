package com.example.autoclutch;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;
import net.minecraft.network.chat.Component;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.BoatItem;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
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
    private boolean enabled = true; // water clutch
    private boolean placed = false;
    private static final int PEARL_DELAY = 1; // ticks between pearl and wind charge
    private KeyMapping pearlKey;
    private KeyMapping lungeKey;
    private KeyMapping quickPearlKey;
    private int pearlTicks = 0;
    private int pearlReturnSlot = 0;
    private int lungeReturnSlot = -1;
    private KeyMapping boatKey;
    private boolean boatEnabled = true;
    private int boatTicks = 0;
    private boolean boatSeen = false;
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
        pearlKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Pearl Catch", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_C, KeyMapping.Category.MISC));
        lungeKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Lunge Swap", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_R, KeyMapping.Category.MISC));
        quickPearlKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Quick Pearl", InputConstants.Type.KEYSYM,
                GLFW.GLFW_KEY_GRAVE_ACCENT, KeyMapping.Category.MISC));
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
            player.displayClientMessage(Component.literal("Water Clutch: " + (enabled ? "ON" : "OFF")), true);
        }

        while (boatKey.consumeClick()) {
            boatEnabled = !boatEnabled;
            player.displayClientMessage(Component.literal("Boat Clutch: " + (boatEnabled ? "ON" : "OFF")), true);
        }

        if (combos(client, player)) return;

        // Crafting table open: make a boat if you don't have one
        if (boatEnabled && player.containerMenu instanceof CraftingMenu menu) {
            craftBoat(client, player, menu);
            return;
        }

        // Boat placed: right-click it until seated
        if (boatTicks > 0) {
            boatTicks--;
            if (!player.isPassenger()) {
                for (Entity boat : client.level.getEntitiesOfClass(Entity.class,
                        player.getBoundingBox().inflate(2.0, 4.0, 2.0),
                        e -> e.getType().getDescriptionId().contains("boat")
                                || e.getType().getDescriptionId().contains("raft"))) {
                    boatSeen = true;
                    // Look at the boat, then press the use button like a player
                    Vec3 aim = boat.getBoundingBox().getCenter().subtract(player.getEyePosition());
                    player.setYRot((float) Math.toDegrees(Math.atan2(-aim.x, aim.z)));
                    player.setXRot((float) -Math.toDegrees(
                            Math.atan2(aim.y, Math.hypot(aim.x, aim.z))));
                    KeyMapping.click(InputConstants.getKey(client.options.keyUse.saveString()));
                    break;
                }
            }
            if (!player.isPassenger() && boatTicks == 0) {
                player.displayClientMessage(Component.literal(boatSeen
                        ? "Boat found, but could not sit"
                        : "Mod could not find the boat"), false);
            }
            if (player.isPassenger() || boatTicks == 0) {
                player.getInventory().setSelectedSlot(oldSlot);
                boatTicks = 0;
            }
            return;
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
        if (!client.level.getFluidState(hit.getBlockPos()).isEmpty()) return; // already water or lava

        oldSlot = player.getInventory().getSelectedSlot();
        player.getInventory().setSelectedSlot(slot);
        player.setXRot(90f); // look straight down
        client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        if (useBoat) {
            boatTicks = 40;
            boatSeen = false;
        } else {
            placed = true;
            ticksSincePlace = 0;
        }
    }

    // Returns true while a pearl catch or lunge swap is running
    private boolean combos(Minecraft client, LocalPlayer player) {
        if (lungeReturnSlot != -1) {
            player.getInventory().setSelectedSlot(lungeReturnSlot);
            lungeReturnSlot = -1;
            return true;
        }
        if (pearlTicks > 0) {
            if (--pearlTicks == 0) {
                int wind = findInHotbar(player, Items.WIND_CHARGE);
                if (wind != -1) {
                    player.getInventory().setSelectedSlot(wind);
                    float look = player.getXRot();
                    player.setXRot(catchPitch(look)); // aim where the pearl will drop to
                    client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
                    player.setXRot(look);
                }
                player.getInventory().setSelectedSlot(pearlReturnSlot);
            }
            return true;
        }
        while (pearlKey.consumeClick()) {
            int pearl = findInHotbar(player, Items.ENDER_PEARL);
            if (pearl == -1 || findInHotbar(player, Items.WIND_CHARGE) == -1) continue;
            pearlReturnSlot = player.getInventory().getSelectedSlot();
            player.getInventory().setSelectedSlot(pearl);
            client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
            pearlTicks = PEARL_DELAY;
            return true;
        }
        while (quickPearlKey.consumeClick()) {
            int pearl = findInHotbar(player, Items.ENDER_PEARL);
            if (pearl == -1) continue;
            int previous = player.getInventory().getSelectedSlot();
            player.getInventory().setSelectedSlot(pearl);
            client.gameMode.useItem(player, InteractionHand.MAIN_HAND);
            player.getInventory().setSelectedSlot(previous);
            return true;
        }
        while (lungeKey.consumeClick()) {
            for (int i = 0; i < 9; i++) {
                ItemStack stack = player.getInventory().getItem(i);
                if (stack.getEnchantments().keySet().stream()
                        .noneMatch(e -> e.is(Enchantments.LUNGE))) continue;
                lungeReturnSlot = player.getInventory().getSelectedSlot();
                player.getInventory().setSelectedSlot(i);
                KeyMapping.click(InputConstants.getKey(client.options.keyAttack.saveString()));
                return true;
            }
        }
        return false;
    }

    // Simulates the pearl's path and returns the pitch that lets a wind charge meet it
    private float catchPitch(float look) {
        double angle = Math.toRadians(-look);
        double vx = 1.5 * Math.cos(angle);
        double vy = 1.5 * Math.sin(angle);
        double x = 0;
        double y = 0;
        for (int tick = 1; tick <= 40; tick++) {
            vx *= 0.99;                  // pearl drag
            vy = (vy - 0.03) * 0.99;     // pearl gravity and drag
            x += vx;
            y += vy;
            if (tick > PEARL_DELAY && Math.hypot(x, y) <= 1.5 * (tick - PEARL_DELAY)) {
                return (float) -Math.toDegrees(Math.atan2(y, x));
            }
        }
        return look;
    }

    private void craftBoat(Minecraft client, LocalPlayer player, CraftingMenu menu) {
        if (menu.getSlot(0).getItem().getItem() instanceof BoatItem) {
            click(client, player, menu, 0, 0, ClickType.QUICK_MOVE); // take the boat
            return;
        }
        for (int i = 0; i < 36; i++) {
            if (player.getInventory().getItem(i).getItem() instanceof BoatItem) return;
        }
        if (!menu.getCarried().isEmpty()) return;
        for (int i = 1; i <= 9; i++) {
            if (!menu.getSlot(i).getItem().isEmpty()) return;
        }
        for (int from = 10; from <= 45; from++) {
            ItemStack stack = menu.getSlot(from).getItem();
            if (!stack.is(ItemTags.PLANKS) || stack.getCount() < 5) continue;
            click(client, player, menu, from, 0, ClickType.PICKUP);
            for (int grid : new int[] {4, 6, 7, 8, 9}) {
                click(client, player, menu, grid, 1, ClickType.PICKUP); // place one plank
            }
            click(client, player, menu, from, 0, ClickType.PICKUP); // put the rest back
            return;
        }
    }

    private void click(Minecraft client, LocalPlayer player, CraftingMenu menu,
            int slot, int button, ClickType type) {
        client.gameMode.handleInventoryMouseClick(menu.containerId, slot, button, type, player);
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
