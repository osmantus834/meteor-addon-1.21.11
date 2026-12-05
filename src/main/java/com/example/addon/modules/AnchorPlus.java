package com.example.addon.modules;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Blocks;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

public class AnchorPlus extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("gecikme").description("Adımlar arasındaki bekleme (tick).")
        .defaultValue(4).min(2).sliderMax(20).build());

    private BlockHitResult target;
    private BlockPos anchorPos;
    private int step, timer;

    public AnchorPlus() {
        super(Categories.Combat, "AnchorPlus", "Baktığın bloğa anchor koyar, doldurur ve patlatır.");
    }

    @Override
    public void onActivate() {
        step = 0;
        timer = 0;
        target = null;

        if (mc.player == null || mc.crosshairTarget == null || mc.crosshairTarget.getType() != HitResult.Type.BLOCK) {
            warning("Bir bloğa bakarken aç.");
            toggle();
            return;
        }

        target = (BlockHitResult) mc.crosshairTarget;
        anchorPos = target.getBlockPos().offset(target.getSide());
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (target == null || mc.player == null || mc.world == null) return;
        if (timer-- > 0) return;
        timer = delay.get();

        FindItemResult anchor = InvUtils.findInHotbar(Items.RESPAWN_ANCHOR);
        FindItemResult glowstone = InvUtils.findInHotbar(Items.GLOWSTONE);
        if (!anchor.found() || !glowstone.found()) {
            warning("Hotbarda anchor ve glowstone olmalı.");
            toggle();
            return;
        }

        if (step == 0) {
            click(anchor.slot(), target);
        } else {
            if (!mc.world.getBlockState(anchorPos).isOf(Blocks.RESPAWN_ANCHOR)) {
                warning("Anchor konulamadı.");
                toggle();
                return;
            }

            BlockHitResult hit = new BlockHitResult(Vec3d.ofCenter(anchorPos), Direction.UP, anchorPos, false);
            // Step 1 charges with glowstone, step 2 detonates with a non-glowstone item
            click(step == 1 ? glowstone.slot() : anchor.slot(), hit);
        }

        if (++step > 2) toggle();
    }

    private void click(int slot, BlockHitResult hit) {
        InvUtils.swap(slot, false);
        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        mc.player.swingHand(Hand.MAIN_HAND);
    }
}
