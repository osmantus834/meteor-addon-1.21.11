package com.example.addon.modules;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.entity.*;
import net.minecraft.block.enums.ChestType;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public class StashPlus extends Module {
    private static class Count {
        int chests, shulkers;
        long x, y, z;
        boolean natural;
    }

    private record Stash(int x, int y, int z, int chests, int shulkers, int score) {}

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> minScore = sgGeneral.add(new IntSetting.Builder()
        .name("minimum-score").description("Chests and barrels are worth 1 point.")
        .defaultValue(12).min(1).sliderMax(100).build());

    private final Setting<Integer> shulkerWeight = sgGeneral.add(new IntSetting.Builder()
        .name("shulker-score").description("Points per shulker box.")
        .defaultValue(4).min(1).sliderMax(20).build());

    private final Setting<Integer> mergeRadius = sgGeneral.add(new IntSetting.Builder()
        .name("merge-radius").description("Records within this distance count as one stash.")
        .defaultValue(48).min(0).sliderMax(160).build());

    private final Setting<Boolean> filterNatural = sgGeneral.add(new BoolSetting.Builder()
        .name("filter-structures").description("Skips areas with spawners, vaults or bells and no shulkers.")
        .defaultValue(true).build());

    private final Setting<Boolean> compass = sgGeneral.add(new BoolSetting.Builder()
        .name("direction-indicator").description("Shows the direction of the nearest stash.")
        .defaultValue(true).build());

    private final Setting<Boolean> sound = sgGeneral.add(new BoolSetting.Builder()
        .name("sound").description("Plays a sound on a new stash.")
        .defaultValue(true).build());

    private final Setting<String> webhook = sgGeneral.add(new StringSetting.Builder()
        .name("discord-webhook").description("Optional: sends new stash coordinates to your Discord channel.")
        .defaultValue("").build());

    private final List<Stash> stashes = new ArrayList<>();
    private Object lastWorld;
    private Path file;
    private int timer;

    public StashPlus() {
        super(Categories.World, "stash-plus", "Advanced stash finder with merging, filtering, list and direction indicator.");
    }

    @Override
    public void onActivate() {
        lastWorld = null;
        timer = 0;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.world == null || mc.player == null) return;

        if (mc.world != lastWorld) {
            lastWorld = mc.world;
            load();
            timer = 40; // wait for chunks
        }

        if (timer-- > 0) return;
        timer = 20;

        scan();
        if (compass.get()) showCompass();
    }

    private void scan() {
        Map<ChunkPos, Count> chunks = new HashMap<>();

        for (BlockEntity be : Utils.blockEntities()) {
            boolean shulker = be instanceof ShulkerBoxBlockEntity;
            boolean storage = shulker || be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity;
            boolean natural = be instanceof MobSpawnerBlockEntity || be instanceof TrialSpawnerBlockEntity
                || be instanceof VaultBlockEntity || be instanceof BellBlockEntity;
            if (!storage && !natural) continue;

            BlockPos pos = be.getPos();
            Count c = chunks.computeIfAbsent(new ChunkPos(pos), k -> new Count());
            if (natural) {
                c.natural = true;
                continue;
            }

            // A double chest counts once
            if (be.getCachedState().contains(ChestBlock.CHEST_TYPE)
                && be.getCachedState().get(ChestBlock.CHEST_TYPE) == ChestType.RIGHT) continue;

            if (shulker) c.shulkers++;
            else c.chests++;
            c.x += pos.getX();
            c.y += pos.getY();
            c.z += pos.getZ();
        }

        // Join neighbouring chunks into one cluster
        Set<ChunkPos> visited = new HashSet<>();
        boolean changed = false;

        for (ChunkPos start : chunks.keySet()) {
            if (!visited.add(start)) continue;

            Count sum = new Count();
            Deque<ChunkPos> queue = new ArrayDeque<>();
            queue.add(start);

            while (!queue.isEmpty()) {
                ChunkPos p = queue.poll();
                Count c = chunks.get(p);
                sum.chests += c.chests;
                sum.shulkers += c.shulkers;
                sum.x += c.x;
                sum.y += c.y;
                sum.z += c.z;
                sum.natural |= c.natural;

                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        ChunkPos n = new ChunkPos(p.x + dx, p.z + dz);
                        if (chunks.containsKey(n) && visited.add(n)) queue.add(n);
                    }
                }
            }

            int total = sum.chests + sum.shulkers;
            int score = sum.chests + sum.shulkers * shulkerWeight.get();
            if (total == 0 || score < minScore.get()) continue;
            if (filterNatural.get() && sum.natural && sum.shulkers == 0) continue;

            changed |= record(new Stash((int) (sum.x / total), (int) (sum.y / total), (int) (sum.z / total),
                sum.chests, sum.shulkers, score));
        }

        if (changed) save();
    }

    private boolean record(Stash found) {
        List<Stash> near = stashes.stream()
            .filter(s -> Math.hypot(s.x() - found.x(), s.z() - found.z()) <= mergeRadius.get())
            .toList();

        // Keep the best observation, partially loaded areas must not overwrite it
        if (near.stream().anyMatch(s -> s.score() >= found.score())) return false;

        stashes.removeAll(near);
        stashes.add(found);

        if (near.isEmpty()) {
            String message = "New stash: X " + found.x() + ", Y " + found.y() + ", Z " + found.z()
                + " | chests/barrels " + found.chests() + ", shulker " + found.shulkers() + ", score " + found.score();
            info("%s", message);
            if (sound.get()) mc.player.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1f);
            sendWebhook(message);
        }

        return true;
    }

    private void showCompass() {
        Stash best = null;
        double bestDistance = Double.MAX_VALUE;

        for (Stash s : stashes) {
            double d = Math.hypot(s.x() - mc.player.getX(), s.z() - mc.player.getZ());
            if (d < bestDistance) {
                best = s;
                bestDistance = d;
            }
        }
        if (best == null) return;

        double yaw = Math.toDegrees(Math.atan2(best.z() - mc.player.getZ(), best.x() - mc.player.getX())) - 90;
        double diff = MathHelper.wrapDegrees(yaw - mc.player.getYaw());

        String direction = Math.abs(diff) <= 45 ? "FORWARD" : Math.abs(diff) >= 135 ? "BACK" : diff > 0 ? "RIGHT" : "LEFT";
        mc.player.sendMessage(Text.literal("Stash: " + direction + " " + Math.round(bestDistance) + "m"), true);
    }

    private void sendWebhook(String message) {
        String url = webhook.get().trim();
        if (!url.startsWith("https://discord.com/api/webhooks/")) return;

        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"content\":\"" + message + "\"}", StandardCharsets.UTF_8))
                .build();
            HttpClient.newHttpClient().sendAsync(request, HttpResponse.BodyHandlers.discarding());
        } catch (IllegalArgumentException e) {
            warning("Invalid webhook URL.");
        }
    }

    // Stash list shown in the module settings screen
    @Override
    public WWidget getWidget(GuiTheme theme) {
        WTable table = theme.table();
        fill(theme, table);
        return table;
    }

    private void fill(GuiTheme theme, WTable table) {
        if (stashes.isEmpty()) {
            table.add(theme.label("No stashes recorded yet."));
            return;
        }

        List<Stash> sorted = new ArrayList<>(stashes);
        sorted.sort(Comparator.comparingInt(Stash::score).reversed());

        for (Stash s : sorted) {
            table.add(theme.label("X " + s.x() + "  Y " + s.y() + "  Z " + s.z()));
            table.add(theme.label("score " + s.score() + ", shulker " + s.shulkers()));

            WButton delete = theme.button("Delete");
            delete.action = () -> {
                stashes.remove(s);
                save();
                table.clear();
                fill(theme, table);
            };
            table.add(delete);
            table.row();
        }
    }

    private void load() {
        stashes.clear();

        String key = (Utils.getFileWorldName() + "_" + mc.world.getRegistryKey().getValue())
            .replaceAll("[^A-Za-z0-9._-]", "_");
        file = mc.runDirectory.toPath().resolve("stashplus").resolve(key + ".csv");
        if (!Files.exists(file)) return;

        try {
            for (String row : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] v = row.split(",");
                if (v.length != 6) continue;

                try {
                    stashes.add(new Stash(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]),
                        Integer.parseInt(v[3]), Integer.parseInt(v[4]), Integer.parseInt(v[5])));
                } catch (NumberFormatException ignored) {
                    // header or broken row
                }
            }
        } catch (IOException e) {
            warning("Could not read the stash file.");
        }
    }

    private void save() {
        if (file == null) return;

        List<String> rows = new ArrayList<>();
        rows.add("x,y,z,chests,shulkers,score");
        for (Stash s : stashes) {
            rows.add(s.x() + "," + s.y() + "," + s.z() + "," + s.chests() + "," + s.shulkers() + "," + s.score());
        }

        try {
            Files.createDirectories(file.getParent());
            Files.write(file, rows, StandardCharsets.UTF_8);
        } catch (IOException e) {
            warning("Could not write the stash file.");
        }
    }

    @Override
    public String getInfoString() {
        return String.valueOf(stashes.size());
    }
}
