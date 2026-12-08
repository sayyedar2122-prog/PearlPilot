
package dev.pearlpilot;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ThrowableItemProjectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.UUID;

public final class PearlPilotClient implements ClientModInitializer {
    private static final Minecraft MC = Minecraft.getInstance();

    private static KeyMapping activateKey;
    private static KeyMapping cancelKey;
    private static KeyMapping settingsKey;

    private enum Stage {
        IDLE, PEARL_THROWN, WAITING_FOR_BOOST, BOOST_THROWN, COMPLETE
    }

    private Stage stage = Stage.IDLE;

    private int tick;
    private int pearlSlot = -1;
    private int windSlot = -1;
    private UUID pearlId;

    private float savedYaw;
    private float savedPitch;

    // Adjustable defaults: distance and height in blocks, delay in ticks.
    private double targetDistance = 24.0;
    private double targetHeight = 4.0;
    private int boostDelay = 7;
    private boolean restoreView = true;
    private boolean autoSelect = true;

    @Override
    public void onInitializeClient() {
        activateKey = register(
            "key.pearlpilot.activate", GLFW.GLFW_KEY_U
        );
        cancelKey = register(
            "key.pearlpilot.cancel", GLFW.GLFW_KEY_K
        );
        settingsKey = register(
            "key.pearlpilot.settings", GLFW.GLFW_KEY_UNKNOWN
        );

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null ||
                client.level == null ||
                client.gameMode == null) {
                return;
            }

            while (activateKey.consumeClick()) start();
            while (cancelKey.consumeClick()) {
                cancel("PearlPilot cancelled");
            }
            while (settingsKey.consumeClick()) showSettings();

            tick();
        });
    }

    private KeyMapping register(String translationKey, int key) {
        return KeyBindingHelper.registerKeyBinding(
            new KeyMapping(
                translationKey,
                key,
                KeyMapping.Category.MISC
            )
        );
    }

    private void start() {
        if (stage != Stage.IDLE && stage != Stage.COMPLETE) {
            message("PearlPilot is already running");
            return;
        }

        pearlSlot = findHotbar(Items.ENDER_PEARL);
        windSlot = findHotbar(Items.WIND_CHARGE);

        if (pearlSlot < 0 || windSlot < 0) {
            message("Put an Ender Pearl and Wind Charge in your hotbar");
            return;
        }

        savedYaw = MC.player.getYRot();
        savedPitch = MC.player.getXRot();

        pearlId = null;
        tick = 0;

        if (autoSelect) {
            MC.player.getInventory().selected = pearlSlot;
        }

        MC.gameMode.useItem(
            MC.player,
            InteractionHand.MAIN_HAND
        );
        MC.player.swing(InteractionHand.MAIN_HAND);

        stage = Stage.PEARL_THROWN;
        message("PearlPilot: pearl launched; tracking trajectory");
    }

    private void tick() {
        if (stage == Stage.IDLE || stage == Stage.COMPLETE) {
            return;
        }

        tick++;

        if (stage == Stage.PEARL_THROWN) {
            Entity pearl = findNewestPearl();

            if (pearl != null) {
                pearlId = pearl.getUUID();
                stage = Stage.WAITING_FOR_BOOST;
                tick = 0;
            } else if (tick > 8) {
                cancel("Could not detect your pearl");
            }

            return;
        }

        if (stage == Stage.WAITING_FOR_BOOST) {
            Entity pearl = pearlId == null
                ? null
                : MC.level.getEntity(pearlId);

            if (pearl == null || !pearl.isAlive()) {
                finish("Pearl ended before boost");
                return;
            }

            if (tick >= boostDelay) {
                aimWindCharge(pearl);

                if (autoSelect) {
                    MC.player.getInventory().selected = windSlot;
                }

                MC.gameMode.useItem(
                    MC.player,
                    InteractionHand.MAIN_HAND
                );
                MC.player.swing(InteractionHand.MAIN_HAND);

                stage = Stage.BOOST_THROWN;
                tick = 0;

                message("PearlPilot: Wind Charge launched");
            }

            return;
        }

        if (stage == Stage.BOOST_THROWN && tick >= 5) {
            restoreCamera();
            finish("PearlPilot complete");
        }
    }

    private Entity findNewestPearl() {
        Entity best = null;
        double nearest = Double.MAX_VALUE;

        for (Entity entity : MC.level.entitiesForRendering()) {
            if (entity == MC.player || !entity.isAlive()) {
                continue;
            }

            if (!(entity instanceof ThrowableItemProjectile projectile)) {
                continue;
            }

            if (!projectile.getItem().is(Items.ENDER_PEARL)) {
                continue;
            }

            double distance = entity.distanceToSqr(MC.player);

            if (distance < nearest) {
                nearest = distance;
                best = entity;
            }
        }

        return best;
    }

    /*
     * Estimates a future pearl position and aims above it.
     * This is a heuristic, not a guaranteed trajectory calculation.
     */
    private void aimWindCharge(Entity pearl) {
        Vec3 position = pearl.position();
        Vec3 velocity = pearl.getDeltaMovement();

        double time = Math.max(
            1.0,
            targetDistance /
                Math.max(0.1, velocity.horizontalDistance())
        );

        time = Math.min(time, 18.0);

        Vec3 predicted = position.add(velocity.scale(time));
        predicted = predicted.add(0.0, targetHeight, 0.0);

        Vec3 eye = MC.player.getEyePosition();
        Vec3 direction = predicted.subtract(eye);

        double horizontal = Math.sqrt(
            direction.x * direction.x +
            direction.z * direction.z
        );

        float yaw = (float) (
            Math.toDegrees(
                Math.atan2(direction.z, direction.x)
            ) - 90.0
        );

        float pitch = (float) -Math.toDegrees(
            Math.atan2(direction.y, horizontal)
        );

        MC.player.setYRot(yaw);
        MC.player.setXRot(pitch);
        MC.player.setYHeadRot(yaw);
    }

    private int findHotbar(Item item) {
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack =
                MC.player.getInventory().getItem(slot);

            if (stack.is(item)) {
                return slot;
            }
        }

        return -1;
    }

    private void restoreCamera() {
        if (!restoreView || MC.player == null) {
            return;
        }

        MC.player.setYRot(savedYaw);
        MC.player.setXRot(savedPitch);
        MC.player.setYHeadRot(savedYaw);
    }

    private void finish(String text) {
        restoreCamera();
        stage = Stage.IDLE;
        pearlId = null;
        message(text);
    }

    private void cancel(String text) {
        if (stage != Stage.IDLE) {
            restoreCamera();
        }

        stage = Stage.IDLE;
        pearlId = null;
        tick = 0;

        message(text);
    }

    private void message(String text) {
        if (MC.player != null) {
            MC.player.displayClientMessage(
                Component.literal(text),
                true
            );
        }
    }

    private void showSettings() {
        message(
            "PearlPilot settings: distance=" + targetDistance +
            ", height=" + targetHeight +
            ", delay=" + boostDelay +
            " ticks. Edit these values in PearlPilotClient.java."
        );
    }
}
