package com.anarchy.basefinder;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.block.entity.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.*;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.client.sound.SoundInstanceListener;
import net.minecraft.client.sound.WeightedSoundSet;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.text.Text;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.WorldChunk;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Anarchy BaseFinder (1.21.11 Fabric - No Mixin Crash Fix)
 * - 보라색: 상자가 밀집된 청크 (6개 이상)
 * - 초록색: 피스톤·상자·모든 블록/발소리 누적 청크 (12회 이상)
 * - 노랑색: 상자·피스톤·발소리가 유독 많이 나는 청크 (5회 이상)
 */
public class BaseFinderClient implements ClientModInitializer, SoundInstanceListener {
    public static final int CHEST_THRESHOLD = 6;
    public static final int GENERAL_SOUND_THRESHOLD = 12;
    public static final int PRIORITY_SOUND_THRESHOLD = 5;
    public static final long SOUND_WINDOW_MS = 45000L;
    public static final float OVERLAY_ALPHA = 0.45f;

    private static final float[] COLOR_PURPLE = {0.66f, 0.33f, 0.97f}; // 상자 밀집
    private static final float[] COLOR_GREEN  = {0.13f, 0.77f, 0.37f}; // 일반 소리 다발
    private static final float[] COLOR_YELLOW = {0.92f, 0.70f, 0.03f}; // 상자/피스톤/발소리 집중

    private static boolean enabled = true;
    private static boolean listenerRegistered = false;
    private static KeyBinding toggleKey;

    private static final Map<Long, Deque<Long>> generalSoundMap = new ConcurrentHashMap<>();
    private static final Map<Long, Deque<Long>> prioritySoundMap = new ConcurrentHashMap<>();
    private static final Map<Long, Integer> chestCountCache = new ConcurrentHashMap<>();

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.basefinder.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_K,
                KeyBinding.Category.MISC
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (!listenerRegistered && client.getSoundManager() != null) {
                client.getSoundManager().registerListener(this);
                listenerRegistered = true;
            }
            while (toggleKey.wasPressed()) {
                enabled = !enabled;
                if (client.player != null) {
                    client.player.sendMessage(
                        Text.literal("§d[BaseFinder] §f" + (enabled ? "§a활성화됨" : "§c비활성화됨")),
                        true
                    );
                }
            }
            if (enabled && client.world != null && client.player != null) {
                if (client.world.getTime() % 10 == 0) {
                    scanLoadedChunks(client);
                    pruneOldSounds(System.currentTimeMillis());
                }
            }
        });

        WorldRenderEvents.AFTER_ENTITIES.register(context -> {
            if (!enabled) return;
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.world == null || client.player == null) return;
            MatrixStack matrices = context.matrices();
            if (matrices == null) return;
            Vec3d camPos = context.worldState().cameraRenderState.pos;
            renderChunkHighlights(matrices, camPos, client);
        });
    }

    @Override
    public void onSoundPlayed(SoundInstance sound, WeightedSoundSet soundSet, float range) {
        if (!enabled || sound == null || sound.getId() == null) return;
        onSoundPlayed(sound.getId().getPath(), sound.getX(), sound.getY(), sound.getZ());
    }

    public static void onSoundPlayed(String soundId, double x, double y, double z) {
        if (!enabled || soundId == null) return;
        String id = soundId.toLowerCase(Locale.ROOT);

        boolean isPriority = id.contains("piston")
                || id.contains("chest")
                || id.contains("barrel")
                || id.contains("shulker_box")
                || id.endsWith(".step")
                || id.contains("step.");

        boolean isTrackedBlockOrStep = isPriority
                || id.startsWith("block.")
                || id.contains(".break")
                || id.contains(".place")
                || id.contains(".hit")
                || id.contains("door")
                || id.contains("trapdoor")
                || id.contains("lever")
                || id.contains("button");

        if (!isTrackedBlockOrStep) return;

        int chunkX = ((int) Math.floor(x)) >> 4;
        int chunkZ = ((int) Math.floor(z)) >> 4;
        long key = ChunkPos.toLong(chunkX, chunkZ);
        long now = System.currentTimeMillis();

        generalSoundMap.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(now);
        if (isPriority) {
            prioritySoundMap.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(now);
        }
    }

    private static void scanLoadedChunks(MinecraftClient client) {
        chestCountCache.clear();
        int playerCx = client.player.getChunkPos().x;
        int playerCz = client.player.getChunkPos().z;
        int radius = Math.min(client.options.getViewDistance().getValue(), 12);

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                WorldChunk chunk = client.world.getChunkManager().getWorldChunk(playerCx + dx, playerCz + dz);
                if (chunk == null) continue;

                int chests = 0;
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be instanceof ChestBlockEntity || be instanceof TrappedChestBlockEntity || be instanceof BarrelBlockEntity || be instanceof ShulkerBoxBlockEntity) {
                        chests++;
                    }
                }
                if (chests > 0) {
                    chestCountCache.put(chunk.getPos().toLong(), chests);
                }
            }
        }
    }

    private static void pruneOldSounds(long now) {
        long cutoff = now - SOUND_WINDOW_MS;
        pruneMap(generalSoundMap, cutoff);
        pruneMap(prioritySoundMap, cutoff);
    }

    private static void pruneMap(Map<Long, Deque<Long>> map, long cutoff) {
        map.entrySet().removeIf(entry -> {
            Deque<Long> q = entry.getValue();
            while (!q.isEmpty() && q.peekFirst() < cutoff) {
                q.pollFirst();
            }
            return q.isEmpty();
        });
    }

    private static float[] resolveChunkColor(long chunkKey) {
        int chestCount = chestCountCache.getOrDefault(chunkKey, 0);
        int totalSounds = generalSoundMap.getOrDefault(chunkKey, new ArrayDeque<>()).size();
        int prioritySounds = prioritySoundMap.getOrDefault(chunkKey, new ArrayDeque<>()).size();

        if (prioritySounds >= PRIORITY_SOUND_THRESHOLD) {
            return COLOR_YELLOW;
        } else if (chestCount >= CHEST_THRESHOLD) {
            return COLOR_PURPLE;
        } else if (totalSounds >= GENERAL_SOUND_THRESHOLD) {
            return COLOR_GREEN;
        }
        return null;
    }

    private static void renderChunkHighlights(MatrixStack matrices, Vec3d camPos, MinecraftClient client) {
        Set<Long> activeChunks = new HashSet<>();
        activeChunks.addAll(chestCountCache.keySet());
        activeChunks.addAll(generalSoundMap.keySet());
        activeChunks.addAll(prioritySoundMap.keySet());
        if (activeChunks.isEmpty()) return;

        VertexConsumerProvider.Immediate consumers = client.getBufferBuilders().getEntityVertexConsumers();
        VertexConsumer buffer = consumers.getBuffer(RenderLayers.debugFilledBox());

        matrices.push();
        matrices.translate(-camPos.x, -camPos.y, -camPos.z);
        Matrix4f mat = matrices.peek().getPositionMatrix();
        float renderY = (float) (client.player.getY() - 0.15);

        for (Long key : activeChunks) {
            float[] color = resolveChunkColor(key);
            if (color == null) continue;

            int minX = ChunkPos.getPackedX(key) << 4;
            int minZ = ChunkPos.getPackedZ(key) << 4;
            int maxX = minX + 16;
            int maxZ = minZ + 16;

            buffer.vertex(mat, minX, renderY, minZ).color(color[0], color[1], color[2], OVERLAY_ALPHA);
            buffer.vertex(mat, minX, renderY, maxZ).color(color[0], color[1], color[2], OVERLAY_ALPHA);
            buffer.vertex(mat, maxX, renderY, maxZ).color(color[0], color[1], color[2], OVERLAY_ALPHA);
            buffer.vertex(mat, maxX, renderY, minZ).color(color[0], color[1], color[2], OVERLAY_ALPHA);
        }

        matrices.pop();
        consumers.draw();
    }
}
