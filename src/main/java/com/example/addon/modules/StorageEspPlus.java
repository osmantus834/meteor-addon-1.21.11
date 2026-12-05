package com.example.addon.modules;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.entity.*;
import net.minecraft.block.enums.ChestType;
import net.minecraft.sound.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public class StorageEspPlus extends Module {
    private enum Type { Chest, TrappedChest, Barrel, Shulker, EnderChest, Furnace, Hopper, Dispenser }

    private record Found(BlockPos pos, Type type, double distance) {}

    private record Stash(int x, int y, int z, int chests, int shulkers, int score) {}

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgStash = settings.createGroup("Stash Bulucu");
    private final SettingGroup sgColors = settings.createGroup("Renkler");

    private final Map<Type, Setting<Boolean>> enabled = new EnumMap<>(Type.class);
    private final Map<Type, Setting<SettingColor>> colors = new EnumMap<>(Type.class);

    private final Setting<Integer> maxDistance = sgGeneral.add(new IntSetting.Builder()
        .name("en-fazla-mesafe").description("Blok cinsinden en uzak gösterim mesafesi.")
        .defaultValue(128).min(8).sliderMax(512).build());

    private final Setting<ShapeMode> shapeMode = sgGeneral.add(new EnumSetting.Builder<ShapeMode>()
        .name("sekil-modu").description("Kutuların nasıl çizileceği.")
        .defaultValue(ShapeMode.Both).build());

    private final Setting<Integer> fillOpacity = sgGeneral.add(new IntSetting.Builder()
        .name("dolgu-saydamligi").description("Kutu yüzeylerinin opaklığı.")
        .defaultValue(40).range(0, 255).sliderRange(0, 255).build());

    private final Setting<Boolean> tracers = sgGeneral.add(new BoolSetting.Builder()
        .name("cizgiler").description("Depo bloklarına çizgi çeker.")
        .defaultValue(false).build());

    private final Setting<Boolean> nearest = sgGeneral.add(new BoolSetting.Builder()
        .name("en-yakini-vurgula").description("En yakın depoyu ışın ve çizgiyle gösterir.")
        .defaultValue(true).build());

    private final Setting<Boolean> stashFinder = sgStash.add(new BoolSetting.Builder()
        .name("stash-bulucu").description("Yüklü chunklarda stash arar.")
        .defaultValue(true).build());

    private final Setting<Integer> minScore = sgStash.add(new IntSetting.Builder()
        .name("en-az-puan").description("Stash sayılması için gereken puan.")
        .defaultValue(12).min(1).sliderMax(100).build());

    private final Setting<Integer> shulkerWeight = sgStash.add(new IntSetting.Builder()
        .name("shulker-puani").description("Bir shulker kutusunun puanı (sandık ve fıçı 1 puandır).")
        .defaultValue(4).min(1).sliderMax(20).build());

    private final Setting<Integer> minFromZero = sgStash.add(new IntSetting.Builder()
        .name("merkezden-uzaklik").description("X 0, Z 0 noktasına bundan yakın stashleri yok sayar.")
        .defaultValue(0).min(0).sliderMax(10000).build());

    private final Setting<Boolean> sound = sgStash.add(new BoolSetting.Builder()
        .name("sesli-uyari").description("Yeni stash bulununca ses çalar.")
        .defaultValue(true).build());

    private final Setting<Boolean> save = sgStash.add(new BoolSetting.Builder()
        .name("dosyaya-kaydet").description("Bulunan stashleri CSV dosyasına yazar.")
        .defaultValue(true).build());

    private final Setting<Boolean> beams = sgStash.add(new BoolSetting.Builder()
        .name("stash-isaretle").description("Kayıtlı stashlerin üstüne ışın çizer.")
        .defaultValue(true).build());

    private final Setting<Boolean> stashTracers = sgStash.add(new BoolSetting.Builder()
        .name("stash-cizgisi").description("Kayıtlı stashlere çizgi çeker.")
        .defaultValue(false).build());

    private final Setting<SettingColor> stashColor = sgStash.add(new ColorSetting.Builder()
        .name("stash-rengi").description("Stash ışınının rengi.")
        .defaultValue(new SettingColor(0, 255, 120, 255)).build());

    private final List<Found> found = new ArrayList<>();
    private final Map<ChunkPos, Stash> stashes = new HashMap<>();
    private final Color side = new Color();
    private Object lastWorld;
    private Path file;
    private int timer;

    public StorageEspPlus() {
        super(Categories.Render, "depo-esp-plus", "Depoları gösterir, sayar ve stash bulur.");

        add(Type.Chest, "sandik", "Sandık", 255, 160, 0);
        add(Type.TrappedChest, "tuzakli-sandik", "Tuzaklı sandık", 255, 0, 0);
        add(Type.Barrel, "fici", "Fıçı", 180, 120, 60);
        add(Type.Shulker, "shulker", "Shulker kutusu", 200, 80, 255);
        add(Type.EnderChest, "ender-sandigi", "Ender sandığı", 80, 0, 255);
        add(Type.Furnace, "firin", "Fırın", 150, 150, 150);
        add(Type.Hopper, "huni", "Huni", 90, 90, 90);
        add(Type.Dispenser, "firlatici", "Fırlatıcı ve bırakıcı", 120, 140, 160);
    }

    private void add(Type type, String id, String label, int r, int g, int b) {
        enabled.put(type, sgGeneral.add(new BoolSetting.Builder()
            .name(id + "-goster").description(label + " gösterilsin.")
            .defaultValue(true).build()));

        colors.put(type, sgColors.add(new ColorSetting.Builder()
            .name(id + "-rengi").description(label + " rengi.")
            .defaultValue(new SettingColor(r, g, b, 255)).build()));
    }

    @Override
    public void onActivate() {
        found.clear();
        lastWorld = null; // force reload of saved stashes
        timer = 0;
    }

    private static Type typeOf(BlockEntity be) {
        // TrappedChest must be checked before Chest (it is a subclass)
        if (be instanceof TrappedChestBlockEntity) return Type.TrappedChest;
        if (be instanceof ChestBlockEntity) return Type.Chest;
        if (be instanceof BarrelBlockEntity) return Type.Barrel;
        if (be instanceof ShulkerBoxBlockEntity) return Type.Shulker;
        if (be instanceof EnderChestBlockEntity) return Type.EnderChest;
        if (be instanceof AbstractFurnaceBlockEntity) return Type.Furnace;
        if (be instanceof HopperBlockEntity) return Type.Hopper;
        if (be instanceof DispenserBlockEntity) return Type.Dispenser;
        return null;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;

        if (mc.world != lastWorld) {
            lastWorld = mc.world;
            found.clear();
            load();
            timer = 0;
        }

        // Scan twice per second
        if (timer-- > 0) return;
        timer = 10;

        found.clear();
        // per chunk: chests, shulkers, sum of x, y, z
        Map<ChunkPos, int[]> perChunk = new HashMap<>();

        for (BlockEntity be : Utils.blockEntities()) {
            Type type = typeOf(be);
            if (type == null) continue;

            BlockPos pos = be.getPos();
            boolean secondHalf = be.getCachedState().contains(ChestBlock.CHEST_TYPE)
                && be.getCachedState().get(ChestBlock.CHEST_TYPE) == ChestType.RIGHT;

            // A double chest counts once
            if (!secondHalf && (type == Type.Chest || type == Type.TrappedChest || type == Type.Barrel || type == Type.Shulker)) {
                int[] c = perChunk.computeIfAbsent(new ChunkPos(pos), k -> new int[5]);
                c[type == Type.Shulker ? 1 : 0]++;
                c[2] += pos.getX();
                c[3] += pos.getY();
                c[4] += pos.getZ();
            }

            if (!enabled.get(type).get()) continue;

            double distance = Math.sqrt(mc.player.squaredDistanceTo(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
            if (distance <= maxDistance.get()) found.add(new Found(pos, type, distance));
        }

        found.sort(Comparator.comparingDouble(Found::distance));

        if (stashFinder.get()) findStashes(perChunk);
    }

    private void findStashes(Map<ChunkPos, int[]> perChunk) {
        boolean changed = false;

        for (Map.Entry<ChunkPos, int[]> entry : perChunk.entrySet()) {
            int[] c = entry.getValue();
            int total = c[0] + c[1];
            int score = c[0] + c[1] * shulkerWeight.get();
            if (score < minScore.get()) continue;

            Stash stash = new Stash(c[2] / total, c[3] / total, c[4] / total, c[0], c[1], score);
            if (Math.hypot(stash.x(), stash.z()) < minFromZero.get()) continue;

            Stash old = stashes.get(entry.getKey());
            if (old != null && old.score() >= score) continue;

            stashes.put(entry.getKey(), stash);
            changed = true;

            info("%s: X %d, Y %d, Z %d | sandık/fıçı %d, shulker %d, puan %d",
                old == null ? "Yeni stash" : "Stash büyüdü",
                stash.x(), stash.y(), stash.z(), stash.chests(), stash.shulkers(), score);

            if (old == null && sound.get()) mc.player.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1f);
        }

        if (changed && save.get()) write();
    }

    private void load() {
        stashes.clear();

        String key = (Utils.getFileWorldName() + "_" + mc.world.getRegistryKey().getValue())
            .replaceAll("[^A-Za-z0-9._-]", "_");
        file = mc.runDirectory.toPath().resolve("stashler").resolve(key + ".csv");
        if (!Files.exists(file)) return;

        try {
            for (String row : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] v = row.split(",");
                if (v.length != 6 || v[0].equals("x")) continue;

                try {
                    Stash st = new Stash(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]),
                        Integer.parseInt(v[3]), Integer.parseInt(v[4]), Integer.parseInt(v[5]));
                    stashes.put(new ChunkPos(new BlockPos(st.x(), st.y(), st.z())), st);
                } catch (NumberFormatException ignored) {
                    // skip broken row
                }
            }
        } catch (IOException e) {
            warning("Stash dosyası okunamadı: %s", e.getMessage());
        }
    }

    private void write() {
        List<String> rows = new ArrayList<>();
        rows.add("x,y,z,sandik,shulker,puan");
        stashes.values().stream()
            .sorted(Comparator.comparingInt(Stash::score).reversed())
            .forEach(t -> rows.add(t.x() + "," + t.y() + "," + t.z() + "," + t.chests() + "," + t.shulkers() + "," + t.score()));

        try {
            Files.createDirectories(file.getParent());
            Files.write(file, rows, StandardCharsets.UTF_8);
        } catch (IOException e) {
            warning("Stash dosyası yazılamadı: %s", e.getMessage());
        }
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        renderStashes(event);

        for (int i = 0; i < found.size(); i++) {
            Found f = found.get(i);
            BlockPos p = f.pos();
            Color line = colors.get(f.type()).get();
            side.set(line).a(fillOpacity.get());

            event.renderer.box(p, side, line, shapeMode.get(), 0);

            boolean isNearest = i == 0 && nearest.get();
            if (tracers.get() || isNearest) {
                event.renderer.line(RenderUtils.center.x, RenderUtils.center.y, RenderUtils.center.z,
                    p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5, line);
            }
            if (isNearest) {
                event.renderer.line(p.getX() + 0.5, p.getY() + 1, p.getZ() + 0.5,
                    p.getX() + 0.5, p.getY() + 40, p.getZ() + 0.5, line);
            }
        }
    }

    private void renderStashes(Render3DEvent event) {
        if (!stashFinder.get()) return;
        Color color = stashColor.get();

        for (Stash t : stashes.values()) {
            double x = t.x() + 0.5, z = t.z() + 0.5;
            if (beams.get()) event.renderer.line(x, t.y(), z, x, t.y() + 120, z, color);
            if (stashTracers.get()) {
                event.renderer.line(RenderUtils.center.x, RenderUtils.center.y, RenderUtils.center.z, x, t.y(), z, color);
            }
        }
    }

    @Override
    public String getInfoString() {
        String stash = " | stash " + stashes.size();
        if (found.isEmpty()) return "0" + stash;
        return found.size() + " | " + Math.round(found.get(0).distance()) + "m" + stash;
    }
}
