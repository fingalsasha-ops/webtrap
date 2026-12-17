package com.example.webtrap;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class WebTrapClient implements ClientModInitializer {

    // ============ НАСТРОЙКИ ============
    private static final double REACH = 4.5;       // радиус постановки (блоки)
    private static final int MAX_PER_TICK = 4;     // паутин за один тик
    private static final int DELAY_TICKS = 0;      // пауза между тиками постановки
    private static final boolean ROTATE = true;    // разворот к блоку перед кликом
    private static final boolean WEB_HEAD = true;  // паутина на уровне головы
    private static final boolean WEB_AROUND = true;// паутина вокруг (4 стороны, 2 уровня)
    // ===================================

    private static final Direction[] SUPPORT = {
            Direction.DOWN, Direction.NORTH, Direction.SOUTH,
            Direction.EAST, Direction.WEST, Direction.UP
    };
    private static final Direction[] SIDES = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };

    private static KeyBinding toggleKey;
    private static boolean enabled = false;
    private int cooldown = 0;
    private int warnCooldown = 0;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.webtrap.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_G,
                KeyBinding.Category.create(Identifier.of("webtrap", "main"))
        ));
        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private void onTick(MinecraftClient client) {
        ClientPlayerEntity me = client.player;
        if (me == null || client.world == null || client.interactionManager == null) {
            enabled = false;
            return;
        }

        while (toggleKey.wasPressed()) {
            enabled = !enabled;
            me.sendMessage(Text.literal("WebTrap: " + (enabled ? "§aВКЛ" : "§cВЫКЛ")), true);
        }
        if (!enabled) return;

        if (cooldown > 0) { cooldown--; return; }
        if (warnCooldown > 0) warnCooldown--;

        int webSlot = findWebSlot(me);
        if (webSlot == -1) {
            if (warnCooldown == 0) {
                me.sendMessage(Text.literal("§eWebTrap: положи паутину в хотбар"), true);
                warnCooldown = 40;
            }
            return;
        }

        // все игроки в радиусе, ближние первыми
        List<PlayerEntity> targets = new ArrayList<>();
        for (PlayerEntity p : client.world.getPlayers()) {
            if (p == me || !p.isAlive() || p.isSpectator()) continue;
            if (me.squaredDistanceTo(p) <= (REACH + 1) * (REACH + 1)) targets.add(p);
        }
        targets.sort(Comparator.comparingDouble(me::squaredDistanceTo));

        int placed = 0;
        BlockPos myFeet = me.getBlockPos();
        BlockPos myHead = myFeet.up();

        for (PlayerEntity target : targets) {
            for (BlockPos pos : buildPositions(target.getBlockPos())) {
                if (placed >= MAX_PER_TICK) break;
                if (pos.equals(myFeet) || pos.equals(myHead)) continue; // не вебаем себя
                if (!canWebHere(client, pos)) continue;
                if (tryPlace(client, webSlot, pos)) placed++;
            }
            if (placed >= MAX_PER_TICK) break;
        }

        if (placed > 0) cooldown = DELAY_TICKS;
    }

    /** Порядок важен: сначала ноги, потом голова, потом стороны. */
    private static List<BlockPos> buildPositions(BlockPos feet) {
        List<BlockPos> list = new ArrayList<>();
        list.add(feet);
        if (WEB_HEAD) list.add(feet.up());
        if (WEB_AROUND) {
            for (Direction d : SIDES) list.add(feet.offset(d));
            if (WEB_HEAD) for (Direction d : SIDES) list.add(feet.up().offset(d));
        }
        return list;
    }

    private static boolean canWebHere(MinecraftClient client, BlockPos pos) {
        BlockState s = client.world.getBlockState(pos);
        return s.isAir() || s.isReplaceable();
    }

    private static int findWebSlot(ClientPlayerEntity player) {
        for (int i = 0; i < 9; i++) {
            if (player.getInventory().getStack(i).isOf(Items.COBWEB)) return i;
        }
        return -1;
    }

    /** Ищет соседний твёрдый блок как опору и кликает по нужной грани. */
    private static boolean tryPlace(MinecraftClient client, int slot, BlockPos pos) {
        ClientPlayerEntity player = client.player;
        Vec3d eye = player.getEyePos();

        for (Direction dir : SUPPORT) {
            BlockPos neighbor = pos.offset(dir);
            BlockState ns = client.world.getBlockState(neighbor);
            if (ns.isAir() || ns.isReplaceable()) continue; // опора должна быть твёрдой

            Direction face = dir.getOpposite();
            Vec3d hitPos = Vec3d.ofCenter(neighbor).add(
                    face.getOffsetX() * 0.5, face.getOffsetY() * 0.5, face.getOffsetZ() * 0.5);
            if (eye.distanceTo(hitPos) > REACH) continue;

            float oldYaw = player.getYaw();
            float oldPitch = player.getPitch();

            if (ROTATE) {
                double dx = hitPos.x - eye.x;
                double dy = hitPos.y - eye.y;
                double dz = hitPos.z - eye.z;
                float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
                float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
                player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                        yaw, pitch, player.isOnGround(), player.horizontalCollision));
            }

            int prevSlot = player.getInventory().getSelectedSlot();
            player.getInventory().setSelectedSlot(slot);

            BlockHitResult hit = new BlockHitResult(hitPos, face, neighbor, false);
            client.interactionManager.interactBlock(player, Hand.MAIN_HAND, hit);
            player.swingHand(Hand.MAIN_HAND);

            player.getInventory().setSelectedSlot(prevSlot);

            if (ROTATE) {
                player.networkHandler.sendPacket(new PlayerMoveC2SPacket.LookAndOnGround(
                        oldYaw, oldPitch, player.isOnGround(), player.horizontalCollision));
            }
            return true;
        }
        return false;
    }
}
