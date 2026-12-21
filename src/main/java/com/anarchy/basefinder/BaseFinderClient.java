package com.anarchy.basefinder;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.block.Blocks;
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
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Anarchy BaseFinder (1.21.11 Fabric)
 * - 보라색: 상자 밀집 청크 (3개 이상) + 상자 위치 3D 발광 & 선
 * - 초록색: 모든 블록/소리 다발 청크 (12회 이상) + 소리 위치 발광 & 선
 * - 노랑색: 상자·피스톤·타인 발소리 집중 청크 (5회 이상) + 소리 위치 발광 & 선
 * - 하늘색: 자란 자수정(Amethyst Cluster) 청크 + 자수정 위치 발광 & 선
 */
public class BaseFinderClient implements ClientModInitializer, SoundInstanceListener {
    public static final int CHEST_THRESHOLD = 3;
    public static final int GENERAL_SOUND_THRESHOLD = 12;
    public static final int PRIORITY_SOUND_THRESHOLD = 5;
    public static final long SOUND_WINDOW_MS = 45000L;
    public static final float CHUNK_ALPHA = 0.35f;
    public static final float BOX_ALPHA = 0.45f;
    public static final int MAX_TRACERS_PER_TYPE = 16;

    private static final float[] COLOR_PURPLE = {0.66f, 0.33f, 0.97f}; // 상자
    private static final float[] COLOR_GREEN  = {0.13f, 0.77f, 0.37f}; // 일반 소리
    private static final float[] COLOR_YELLOW = {0.95f, 0.75f, 0.05f}; // 상자/피스톤/타인 발소리
    private static final float[] COLOR_CYAN   = {0.13f, 0.83f, 0.93f}; // 자란 자수정

    private static boolean enabled = true;
    private static boolean listenerRegistered = false;
    private static KeyBinding toggleKey;

    private static final Map<Long, Deque<Long>> generalSoundMap = new ConcurrentHashMap<>();
    private static final Map<Long, Deque<Long>> prioritySoundMap = new ConcurrentHashMap<>();
    private static final Map<Long, Vec3d> lastGeneralSoundPos = new ConcurrentHashMap<>();
    private static final Map<Long, Vec3d> lastPrioritySoundPos = new ConcurrentHashMap<>();

    private static final Map<Long, List<BlockPos>> chestPositionsByChunk = new ConcurrentHashMap<>();
    private static final Map<Long, List<BlockPos>> amethystPositionsByChunk = new ConcurrentHashMap<>();
    private static final Set<Long> scannedAmethystChunks = ConcurrentHashMap.newKeySet();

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
                long time = client.world.getTime();
                if (time % 10 == 0) {
                    scanChests(client);
                    pruneOldSounds(System.currentTimeMillis());
                }
                if (time % 20 == 0) {
                    scanAmethystClusters(client);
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
            renderAll(matrices, camPos, client);
        });
    }

    @Override
    public void onSoundPlayed(SoundInstance sound, WeightedSoundSet soundSet, float range) {
        if (!enabled || sound == null || sound.getId() == null) return;
        handleSound(sound.getId().getPath(), sound.getX(), sound.getY(), sound.getZ());
    }

    private static void handleSound(String soundId, double x, double y, double z) {
        if (!enabled || soundId == null) return;
        String id = soundId.toLowerCase(Locale.ROOT);

        boolean isStep = id.endsWith(".step") || id.contains("step.");

        // 내 발소리 무시 (플레이어 반경 3.5블록 이내 발소리 제외)
        MinecraftClient client = MinecraftClient.getInstance();
        if (isStep && client.player != null) {
            double dx = x - client.player.getX();
            double dz = z - client.player.getZ();
            double dy = Math.abs(y - client.player.getY());
            if ((dx * dx + dz * dz) < 12.25 && dy < 3.0) {
                return;
            }
        }

        boolean isPriority = isStep
                || id.contains("piston")
                || id.contains("chest")
                || id.contains("barrel")
                || id.contains("shulker_box");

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
        Vec3d pos = new Vec3d(x, y, z);

        generalSoundMap.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(now);
        lastGeneralSoundPos.put(key, pos);

        if (isPriority) {
            prioritySoundMap.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(now);
            lastPrioritySoundPos.put(key, pos);
        }
    }

    private static void scanChests(MinecraftClient client) {
        chestPositionsByChunk.clear();
        int playerCx = client.player.getChunkPos().x;
        int playerCz = client.player.getChunkPos().z;
        int radius = Math.min(client.options.getViewDistance().getValue(), 12);

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                WorldChunk chunk = client.world.getChunkManager().getWorldChunk(playerCx + dx, playerCz + dz);
                if (chunk == null) continue;

                List<BlockPos> found = new ArrayList<>();
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (be instanceof ChestBlockEntity
                            || be instanceof TrappedChestBlockEntity
                            || be instanceof BarrelBlockEntity
                            || be instanceof ShulkerBoxBlockEntity) {
                        found.add(be.getPos());
                    }
                }
                if (!found.isEmpty()) {
                    chestPositionsByChunk.put(chunk.getPos().toLong(), found);
                }
            }
        }
    }

    private static void scanAmethystClusters(MinecraftClient client) {
        int playerCx = client.player.getChunkPos().x;
        int playerCz = client.player.getChunkPos().z;
        int radius = Math.min(client.options.getViewDistance().getValue(), 10);

        Set<Long> loadedKeys = new HashSet<>();
        int scannedThisTick = 0;

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int cx = playerCx + dx;
                int cz = playerCz + dz;
                long key = ChunkPos.toLong(cx, cz);
                loadedKeys.add(key);

                if (scannedAmethystChunks.contains(key)) continue;
                if (scannedThisTick >= 12) continue;

                WorldChunk chunk = client.world.getChunkManager().getWorldChunk(cx, cz);
                if (chunk == null) continue;

                scannedThisTick++;
                scannedAmethystChunks.add(key);

                List<BlockPos> clusters = new ArrayList<>();
                ChunkSection[] sections = chunk.getSectionArray();
                int bottomSection = chunk.getBottomSectionCoord();

                for (int s = 0; s < sections.length; s++) {
                    ChunkSection section = sections[s];
                    if (section == null || section.isEmpty()) continue;
                    if (!section.hasAny(state -> state.isOf(Blocks.AMETHYST_CLUSTER))) continue;

                    int baseY = (bottomSection + s) << 4;
                    int baseX = cx << 4;
                    int baseZ = cz << 4;

                    for (int ly = 0; ly < 16; ly++) {
                        for (int lz = 0; lz < 16; lz++) {
                            for (int lx = 0; lx < 16; lx++) {
                                if (section.getBlockState(lx, ly, lz).isOf(Blocks.AMETHYST_CLUSTER)) {
                                    clusters.add(new BlockPos(baseX + lx, baseY + ly, baseZ + lz));
                                }
                            }
                        }
                    }
                }

                if (!clusters.isEmpty()) {
                    amethystPositionsByChunk.put(key, clusters);
                } else {
                    amethystPositionsByChunk.remove(key);
                }
            }
        }

        // 시야 밖으로 나간 청크 캐시 정리
        scannedAmethystChunks.retainAll(loadedKeys);
        amethystPositionsByChunk.keySet().retainAll(loadedKeys);
    }

    private static void pruneOldSounds(long now) {
        long cutoff = now - SOUND_WINDOW_MS;
        pruneMap(generalSoundMap, lastGeneralSoundPos, cutoff);
        pruneMap(prioritySoundMap, lastPrioritySoundPos, cutoff);
    }

    private static void pruneMap(Map<Long, Deque<Long>> map, Map<Long, Vec3d> posMap, long cutoff) {
        map.entrySet().removeIf(entry -> {
            Deque<Long> q = entry.getValue();
            while (!q.isEmpty() && q.peekFirst() < cutoff) {
                q.pollFirst();
            }
            if (q.isEmpty()) {
                posMap.remove(entry.getKey());
                return true;
            }
            return false;
        });
    }

    private static float[] resolveChunkColor(long chunkKey) {
        int chestCount = chestPositionsByChunk.getOrDefault(chunkKey, Collections.emptyList()).size();
        int totalSounds = generalSoundMap.getOrDefault(chunkKey, new ArrayDeque<>()).size();
        int prioritySounds = prioritySoundMap.getOrDefault(chunkKey, new ArrayDeque<>()).size();
        boolean hasAmethyst = amethystPositionsByChunk.containsKey(chunkKey);

        if (prioritySounds >= PRIORITY_SOUND_THRESHOLD) {
            return COLOR_YELLOW;
        } else if (chestCount >= CHEST_THRESHOLD) {
            return COLOR_PURPLE;
        } else if (hasAmethyst) {
            return COLOR_CYAN;
        } else if (totalSounds >= GENERAL_SOUND_THRESHOLD) {
            return COLOR_GREEN;
        }
        return null;
    }

    private static void renderAll(MatrixStack matrices, Vec3d camPos, MinecraftClient client) {
        Set<Long> activeChunks = new HashSet<>();
        activeChunks.addAll(chestPositionsByChunk.keySet());
        activeChunks.addAll(amethystPositionsByChunk.keySet());
        activeChunks.addAll(generalSoundMap.keySet());
        activeChunks.addAll(prioritySoundMap.keySet());
        if (activeChunks.isEmpty()) return;

        VertexConsumerProvider.Immediate consumers = client.getBufferBuilders().getEntityVertexConsumers();

        matrices.push();
        matrices.translate(-camPos.x, -camPos.y, -camPos.z);
        Matrix4f mat = matrices.peek().getPositionMatrix();
        float chunkY = (float) (client.player.getY() + 0.05);

        // 트레이서 시작점: 카메라 정면 0.6블록 앞
        Vec3d look = client.player.getRotationVec(1.0f);
        Vec3d tracerStart = camPos.add(look.multiply(0.6));

        // 1) 채워진 박스 & 청크 평면 렌더링
        VertexConsumer boxBuf = consumers.getBuffer(RenderLayers.debugFilledBox());

        // 청크 평면 (양면 렌더링)
        for (Long key : activeChunks) {
            float[] color = resolveChunkColor(key);
            if (color == null) continue;
            float minX = ChunkPos.getPackedX(key) << 4;
            float minZ = ChunkPos.getPackedZ(key) << 4;
            drawDoubleSidedHorizontalQuad(boxBuf, mat, minX, chunkY, minZ, minX + 16, minZ + 16, color, CHUNK_ALPHA);
        }

        // 개별 상자 위치 3D 발광 박스 (보라색)
        List<BlockPos> nearestChests = collectNearest(chestPositionsByChunk.values(), camPos, MAX_TRACERS_PER_TYPE);
        for (BlockPos pos : nearestChests) {
            drawFilledBox(boxBuf, mat, pos.getX() - 0.02f, pos.getY() - 0.02f, pos.getZ() - 0.02f,
                    pos.getX() + 1.02f, pos.getY() + 1.02f, pos.getZ() + 1.02f, COLOR_PURPLE, BOX_ALPHA);
        }

        // 자란 자수정 위치 3D 발광 박스 (하늘색)
        List<BlockPos> nearestAmethysts = collectNearest(amethystPositionsByChunk.values(), camPos, MAX_TRACERS_PER_TYPE);
        for (BlockPos pos : nearestAmethysts) {
            drawFilledBox(boxBuf, mat, pos.getX() - 0.02f, pos.getY() - 0.02f, pos.getZ() - 0.02f,
                    pos.getX() + 1.02f, pos.getY() + 1.02f, pos.getZ() + 1.02f, COLOR_CYAN, BOX_ALPHA);
        }

        // 소리 발생 위치 3D 발광 박스 (노랑 / 초록)
        List<Vec3d> yellowPoints = new ArrayList<>();
        List<Vec3d> greenPoints = new ArrayList<>();
        for (Long key : activeChunks) {
            int prioritySounds = prioritySoundMap.getOrDefault(key, new ArrayDeque<>()).size();
            int totalSounds = generalSoundMap.getOrDefault(key, new ArrayDeque<>()).size();
            if (prioritySounds >= PRIORITY_SOUND_THRESHOLD && lastPrioritySoundPos.containsKey(key)) {
                Vec3d p = lastPrioritySoundPos.get(key);
                yellowPoints.add(p);
                drawFilledBox(boxBuf, mat, (float) p.x - 0.4f, (float) p.y - 0.4f, (float) p.z - 0.4f,
                        (float) p.x + 0.4f, (float) p.y + 0.4f, (float) p.z + 0.4f, COLOR_YELLOW, BOX_ALPHA);
            } else if (totalSounds >= GENERAL_SOUND_THRESHOLD && lastGeneralSoundPos.containsKey(key)) {
                Vec3d p = lastGeneralSoundPos.get(key);
                greenPoints.add(p);
                drawFilledBox(boxBuf, mat, (float) p.x - 0.4f, (float) p.y - 0.4f, (float) p.z - 0.4f,
                        (float) p.x + 0.4f, (float) p.y + 0.4f, (float) p.z + 0.4f, COLOR_GREEN, BOX_ALPHA);
            }
        }

        consumers.draw(RenderLayers.debugFilledBox());

        // 2) 청크 테두리선 & 위치 안내선(Tracer) 렌더링
        VertexConsumer lineBuf = consumers.getBuffer(RenderLayers.LINES);

        for (Long key : activeChunks) {
            float[] color = resolveChunkColor(key);
            if (color == null) continue;
            float minX = ChunkPos.getPackedX(key) << 4;
            float minZ = ChunkPos.getPackedZ(key) << 4;
            float maxX = minX + 16;
            float maxZ = minZ + 16;
            drawLine(lineBuf, mat, minX, chunkY, minZ, maxX, chunkY, minZ, color, 0.9f);
            drawLine(lineBuf, mat, maxX, chunkY, minZ, maxX, chunkY, maxZ, color, 0.9f);
            drawLine(lineBuf, mat, maxX, chunkY, maxZ, minX, chunkY, maxZ, color, 0.9f);
            drawLine(lineBuf, mat, minX, chunkY, maxZ, minX, chunkY, minZ, color, 0.9f);
        }

        for (BlockPos pos : nearestChests) {
            drawLine(lineBuf, mat, (float) tracerStart.x, (float) tracerStart.y, (float) tracerStart.z,
                    pos.getX() + 0.5f, pos.getY() + 0.5f, pos.getZ() + 0.5f, COLOR_PURPLE, 0.85f);
        }

        for (BlockPos pos : nearestAmethysts) {
            drawLine(lineBuf, mat, (float) tracerStart.x, (float) tracerStart.y, (float) tracerStart.z,
                    pos.getX() + 0.5f, pos.getY() + 0.5f, pos.getZ() + 0.5f, COLOR_CYAN, 0.85f);
        }

        for (Vec3d p : yellowPoints) {
            drawLine(lineBuf, mat, (float) tracerStart.x, (float) tracerStart.y, (float) tracerStart.z,
                    (float) p.x, (float) p.y, (float) p.z, COLOR_YELLOW, 0.9f);
        }

        for (Vec3d p : greenPoints) {
            drawLine(lineBuf, mat, (float) tracerStart.x, (float) tracerStart.y, (float) tracerStart.z,
                    (float) p.x, (float) p.y, (float) p.z, COLOR_GREEN, 0.85f);
        }

        consumers.draw(RenderLayers.LINES);
        matrices.pop();
    }

    private static List<BlockPos> collectNearest(Collection<List<BlockPos>> groups, Vec3d camPos, int limit) {
        List<BlockPos> all = new ArrayList<>();
        for (List<BlockPos> list : groups) {
            all.addAll(list);
        }
        all.sort(Comparator.comparingDouble(p -> p.getSquaredDistance(camPos.x, camPos.y, camPos.z)));
        return all.size() > limit ? all.subList(0, limit) : all;
    }

    private static void drawDoubleSidedHorizontalQuad(VertexConsumer buf, Matrix4f mat,
                                                      float minX, float y, float minZ, float maxX, float maxZ,
                                                      float[] c, float a) {
        // 윗면
        buf.vertex(mat, minX, y, minZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, minX, y, maxZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, maxX, y, maxZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, maxX, y, minZ).color(c[0], c[1], c[2], a);
        // 아랫면
        buf.vertex(mat, minX, y, minZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, maxX, y, minZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, maxX, y, maxZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, minX, y, maxZ).color(c[0], c[1], c[2], a);
    }

    private static void drawFilledBox(VertexConsumer buf, Matrix4f mat,
                                      float x1, float y1, float z1, float x2, float y2, float z2,
                                      float[] c, float a) {
        float r = c[0], g = c[1], b = c[2];
        // Front (+Z)
        buf.vertex(mat, x1, y1, z2).color(r, g, b, a);
        buf.vertex(mat, x2, y1, z2).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z2).color(r, g, b, a);
        buf.vertex(mat, x1, y2, z2).color(r, g, b, a);
        // Back (-Z)
        buf.vertex(mat, x2, y1, z1).color(r, g, b, a);
        buf.vertex(mat, x1, y1, z1).color(r, g, b, a);
        buf.vertex(mat, x1, y2, z1).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z1).color(r, g, b, a);
        // Left (-X)
        buf.vertex(mat, x1, y1, z1).color(r, g, b, a);
        buf.vertex(mat, x1, y1, z2).color(r, g, b, a);
        buf.vertex(mat, x1, y2, z2).color(r, g, b, a);
        buf.vertex(mat, x1, y2, z1).color(r, g, b, a);
        // Right (+X)
        buf.vertex(mat, x2, y1, z2).color(r, g, b, a);
        buf.vertex(mat, x2, y1, z1).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z1).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z2).color(r, g, b, a);
        // Top (+Y)
        buf.vertex(mat, x1, y2, z2).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z2).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z1).color(r, g, b, a);
        buf.vertex(mat, x1, y2, z1).color(r, g, b, a);
        // Bottom (-Y)
        buf.vertex(mat, x1, y1, z1).color(r, g, b, a);
        buf.vertex(mat, x2, y1, z1).color(r, g, b, a);
        buf.vertex(mat, x2, y1, z2).color(r, g, b, a);
        buf.vertex(mat, x1, y1, z2).color(r, g, b, a);
    }

    private static void drawLine(VertexConsumer buf, Matrix4f mat,
                                 float x1, float y1, float z1, float x2, float y2, float z2,
                                 float[] c, float a) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float dz = z2 - z1;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = len > 0.0001f ? dx / len : 0f;
        float ny = len > 0.0001f ? dy / len : 1f;
        float nz = len > 0.0001f ? dz / len : 0f;

        buf.vertex(mat, x1, y1, z1).color(c[0], c[1], c[2], a).normal(nx, ny, nz).lineWidth(2.0f);
        buf.vertex(mat, x2, y2, z2).color(c[0], c[1], c[2], a).normal(nx, ny, nz).lineWidth(2.0f);
    }
}
