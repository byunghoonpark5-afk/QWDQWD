package com.anarchy.basefinder;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.*;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.client.sound.SoundInstanceListener;
import net.minecraft.client.sound.WeightedSoundSet;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.vehicle.AbstractMinecartEntity;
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
 * - 주황: 플레이어 (1명만 있어도 청크 표시 + 발광 + 선)
 * - 빨강: 고대 잔해, 심층암 에메랄드, 심층암 석탄, 리스폰 정박기
 * - 하양: 레드스톤 관련 블록 + 레일/수레
 * - 보라: 상자/통/셜커 (3개 이상 청크 + 개별 발광 + 선)
 * - 파랑: 자란 자수정 (AMETHYST_CLUSTER)
 * - 노랑: 상자·피스톤·타인 발소리 집중 (5회 이상)
 * - 초록: 일반 블록 소리 다발 (12회 이상)
 * - J 키: 기능 ON/OFF 및 관전 모드 메뉴 | K / ESC: 관전 중단 (평소 K는 전체 ON/OFF)
 */
public class BaseFinderClient implements ClientModInitializer, SoundInstanceListener {
    public static final int CHEST_THRESHOLD = 3;
    public static final int GENERAL_SOUND_THRESHOLD = 12;
    public static final int PRIORITY_SOUND_THRESHOLD = 5;
    public static final long SOUND_WINDOW_MS = 45000L;
    public static final float CHUNK_ALPHA = 0.35f;
    public static final float BOX_ALPHA = 0.45f;
    public static final int MAX_TARGETS_PER_TYPE = 16;

    // 색상 정의
    private static final float[] COLOR_ORANGE = {1.00f, 0.55f, 0.08f}; // 플레이어
    private static final float[] COLOR_RED    = {0.95f, 0.18f, 0.22f}; // 고대잔해/심층암에메랄드/석탄/정박기
    private static final float[] COLOR_WHITE  = {1.00f, 1.00f, 1.00f}; // 레드스톤/수레
    private static final float[] COLOR_PURPLE = {0.66f, 0.33f, 0.97f}; // 상자
    private static final float[] COLOR_CYAN   = {0.13f, 0.83f, 0.93f}; // 자란 자수정
    private static final float[] COLOR_YELLOW = {0.95f, 0.75f, 0.05f}; // 상자/피스톤/타인 발소리
    private static final float[] COLOR_GREEN  = {0.13f, 0.77f, 0.37f}; // 일반 블록 소리

    // J 메뉴에서 켜고 끌 수 있는 설정 (선 기능 포함 기본 전부 ON)
    public static boolean enabled = true;
    public static boolean showTracers = true;
    public static boolean showPlayers = true;
    public static boolean showRare = true;
    public static boolean showRedstone = true;
    public static boolean showChests = true;
    public static boolean showAmethyst = true;
    public static boolean showPrioritySounds = true;
    public static boolean showGeneralSounds = true;

    // 관전(자유 카메라) 상태
    public static boolean freecamActive = false;
    private static ArmorStandEntity freecamEntity = null;

    private static boolean listenerRegistered = false;
    private static KeyBinding toggleKey;
    private static KeyBinding menuKey;

    private static final Set<Block> REDSTONE_BLOCKS = Set.of(
            Blocks.REDSTONE_WIRE, Blocks.REDSTONE_BLOCK,
            Blocks.REDSTONE_TORCH, Blocks.REDSTONE_WALL_TORCH,
            Blocks.REPEATER, Blocks.COMPARATOR,
            Blocks.PISTON, Blocks.STICKY_PISTON,
            Blocks.OBSERVER, Blocks.HOPPER,
            Blocks.DROPPER, Blocks.DISPENSER,
            Blocks.REDSTONE_LAMP, Blocks.TARGET,
            Blocks.SCULK_SENSOR, Blocks.CALIBRATED_SCULK_SENSOR,
            Blocks.CRAFTER,
            Blocks.RAIL, Blocks.POWERED_RAIL, Blocks.DETECTOR_RAIL, Blocks.ACTIVATOR_RAIL
    );

    private static final Set<Block> RARE_BLOCKS = Set.of(
            Blocks.ANCIENT_DEBRIS,
            Blocks.DEEPSLATE_EMERALD_ORE,
            Blocks.DEEPSLATE_COAL_ORE,
            Blocks.RESPAWN_ANCHOR
    );

    // 소리 추적
    private static final Map<Long, Deque<Long>> generalSoundMap = new ConcurrentHashMap<>();
    private static final Map<Long, Deque<Long>> prioritySoundMap = new ConcurrentHashMap<>();
    private static final Map<Long, Vec3d> lastGeneralSoundPos = new ConcurrentHashMap<>();
    private static final Map<Long, Vec3d> lastPrioritySoundPos = new ConcurrentHashMap<>();

    // 블록/엔티티 추적
    private static final Map<Long, List<BlockPos>> chestPositionsByChunk = new ConcurrentHashMap<>();
    private static final Map<Long, List<BlockPos>> amethystPositionsByChunk = new ConcurrentHashMap<>();
    private static final Map<Long, List<BlockPos>> redstonePositionsByChunk = new ConcurrentHashMap<>();
    private static final Map<Long, List<BlockPos>> rarePositionsByChunk = new ConcurrentHashMap<>();
    private static final Set<Long> scannedBlockChunks = ConcurrentHashMap.newKeySet();

    private static final Set<Long> playerChunkSet = ConcurrentHashMap.newKeySet();
    private static final List<Vec3d> otherPlayerPositions = Collections.synchronizedList(new ArrayList<>());
    private static final Set<Long> minecartChunkSet = ConcurrentHashMap.newKeySet();
    private static final List<Vec3d> minecartPositions = Collections.synchronizedList(new ArrayList<>());

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.basefinder.toggle",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_K,
                KeyBinding.Category.MISC
        ));

        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.basefinder.menu",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_J,
                KeyBinding.Category.MISC
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (!listenerRegistered && client.getSoundManager() != null) {
                client.getSoundManager().registerListener(this);
                listenerRegistered = true;
            }

            if (client.world == null || client.player == null) {
                if (freecamActive) stopFreecam(client);
                return;
            }

            // J 키: 설정 GUI 열기
            while (menuKey.wasPressed()) {
                if (freecamActive) stopFreecam(client);
                client.setScreen(new BaseFinderConfigScreen());
            }

            // K 키: 관전 중이면 관전 중단, 평소에는 전체 탐지기 ON/OFF
            while (toggleKey.wasPressed()) {
                if (freecamActive) {
                    stopFreecam(client);
                } else {
                    enabled = !enabled;
                    client.player.sendMessage(
                            Text.literal("§d[BaseFinder] §f" + (enabled ? "§a활성화됨" : "§c비활성화됨")),
                            true
                    );
                }
            }

            // 관전 모드 틱 처리 (ESC로 메뉴가 열리면 자동 중단)
            if (freecamActive) {
                if (client.currentScreen != null) {
                    stopFreecam(client);
                } else {
                    tickFreecam(client);
                }
            }

            if (enabled) {
                long time = client.world.getTime();
                if (time % 5 == 0) {
                    scanEntities(client);
                }
                if (time % 10 == 0) {
                    scanChests(client);
                    pruneOldSounds(System.currentTimeMillis());
                }
                if (time % 15 == 0) {
                    scanSpecialBlocks(client);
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

    public static void startFreecam(MinecraftClient client) {
        if (client.world == null || client.player == null) return;
        freecamEntity = new ArmorStandEntity(
                client.world,
                client.player.getX(),
                client.player.getY() + 0.5,
                client.player.getZ()
        );
        freecamEntity.setInvisible(true);
        freecamEntity.setNoGravity(true);
        freecamEntity.noClip = true;
        freecamEntity.setYaw(client.player.getYaw());
        freecamEntity.setPitch(client.player.getPitch());
        freecamEntity.setHeadYaw(client.player.getYaw());

        client.setCameraEntity(freecamEntity);
        freecamActive = true;
        client.player.sendMessage(
                Text.literal("§b[관전 모드 시작] §fWASD/스페이스/시프트 이동 | §eESC 또는 K로 중단"),
                true
        );
    }

    public static void stopFreecam(MinecraftClient client) {
        freecamActive = false;
        if (client.player != null) {
            client.setCameraEntity(client.player);
            client.player.sendMessage(Text.literal("§b[관전 모드] §c중단됨"), true);
        }
        freecamEntity = null;
    }

    private static void tickFreecam(MinecraftClient client) {
        if (freecamEntity == null || client.player == null) {
            stopFreecam(client);
            return;
        }

        // 본체 이동 방지
        client.player.setVelocity(Vec3d.ZERO);

        float yaw = client.player.getYaw();
        float pitch = client.player.getPitch();
        Vec3d forward = Vec3d.fromPolar(pitch, yaw).normalize();
        Vec3d right = Vec3d.fromPolar(0f, yaw + 90f).normalize();

        double speed = client.options.sprintKey.isPressed() ? 1.5 : 0.7;
        Vec3d move = Vec3d.ZERO;

        if (client.options.forwardKey.isPressed()) move = move.add(forward);
        if (client.options.backKey.isPressed()) move = move.subtract(forward);
        if (client.options.rightKey.isPressed()) move = move.add(right);
        if (client.options.leftKey.isPressed()) move = move.subtract(right);
        if (client.options.jumpKey.isPressed()) move = move.add(0, 1, 0);
        if (client.options.sneakKey.isPressed()) move = move.add(0, -1, 0);

        if (move.lengthSquared() > 0.0001) {
            move = move.normalize().multiply(speed);
        }

        double nx = freecamEntity.getX() + move.x;
        double ny = freecamEntity.getY() + move.y;
        double nz = freecamEntity.getZ() + move.z;

        freecamEntity.setPosition(nx, ny, nz);
        freecamEntity.setYaw(yaw);
        freecamEntity.setPitch(pitch);
        freecamEntity.setHeadYaw(yaw);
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

    private static void scanEntities(MinecraftClient client) {
        playerChunkSet.clear();
        otherPlayerPositions.clear();
        minecartChunkSet.clear();
        minecartPositions.clear();

        // 다른 플레이어 탐지 (1명만 있어도 주황 청크)
        for (AbstractClientPlayerEntity p : client.world.getPlayers()) {
            if (p == client.player) continue;
            Vec3d pos = new Vec3d(p.getX(), p.getY() + 1.0, p.getZ());
            otherPlayerPositions.add(pos);
            int cx = ((int) Math.floor(p.getX())) >> 4;
            int cz = ((int) Math.floor(p.getZ())) >> 4;
            playerChunkSet.add(ChunkPos.toLong(cx, cz));
        }

        // 수레 엔티티 탐지 (하얀색)
        for (Entity e : client.world.getEntities()) {
            if (e instanceof AbstractMinecartEntity) {
                Vec3d pos = new Vec3d(e.getX(), e.getY() + 0.4, e.getZ());
                minecartPositions.add(pos);
                int cx = ((int) Math.floor(e.getX())) >> 4;
                int cz = ((int) Math.floor(e.getZ())) >> 4;
                minecartChunkSet.add(ChunkPos.toLong(cx, cz));
            }
        }
    }

    private static void scanChests(MinecraftClient client) {
        chestPositionsByChunk.clear();
        Entity center = freecamActive && freecamEntity != null ? freecamEntity : client.player;
        int centerCx = ((int) Math.floor(center.getX())) >> 4;
        int centerCz = ((int) Math.floor(center.getZ())) >> 4;
        int radius = Math.min(client.options.getViewDistance().getValue(), 12);

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                WorldChunk chunk = client.world.getChunkManager().getWorldChunk(centerCx + dx, centerCz + dz);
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

    private static void scanSpecialBlocks(MinecraftClient client) {
        Entity center = freecamActive && freecamEntity != null ? freecamEntity : client.player;
        int centerCx = ((int) Math.floor(center.getX())) >> 4;
        int centerCz = ((int) Math.floor(center.getZ())) >> 4;
        int radius = Math.min(client.options.getViewDistance().getValue(), 10);

        Set<Long> loadedKeys = new HashSet<>();
        int scannedThisTick = 0;

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int cx = centerCx + dx;
                int cz = centerCz + dz;
                long key = ChunkPos.toLong(cx, cz);
                loadedKeys.add(key);

                if (scannedBlockChunks.contains(key)) continue;
                if (scannedThisTick >= 10) continue;

                WorldChunk chunk = client.world.getChunkManager().getWorldChunk(cx, cz);
                if (chunk == null) continue;

                scannedThisTick++;
                scannedBlockChunks.add(key);

                List<BlockPos> amethysts = new ArrayList<>();
                List<BlockPos> redstones = new ArrayList<>();
                List<BlockPos> rares = new ArrayList<>();

                ChunkSection[] sections = chunk.getSectionArray();
                int bottomSection = chunk.getBottomSectionCoord();

                for (int s = 0; s < sections.length; s++) {
                    ChunkSection section = sections[s];
                    if (section == null || section.isEmpty()) continue;

                    boolean maybeInteresting = section.hasAny(state -> {
                        Block b = state.getBlock();
                        return b == Blocks.AMETHYST_CLUSTER
                                || RARE_BLOCKS.contains(b)
                                || REDSTONE_BLOCKS.contains(b);
                    });
                    if (!maybeInteresting) continue;

                    int baseY = (bottomSection + s) << 4;
                    int baseX = cx << 4;
                    int baseZ = cz << 4;

                    for (int ly = 0; ly < 16; ly++) {
                        for (int lz = 0; lz < 16; lz++) {
                            for (int lx = 0; lx < 16; lx++) {
                                BlockState st = section.getBlockState(lx, ly, lz);
                                Block b = st.getBlock();
                                if (b == Blocks.AMETHYST_CLUSTER) {
                                    amethysts.add(new BlockPos(baseX + lx, baseY + ly, baseZ + lz));
                                } else if (RARE_BLOCKS.contains(b)) {
                                    rares.add(new BlockPos(baseX + lx, baseY + ly, baseZ + lz));
                                } else if (REDSTONE_BLOCKS.contains(b)) {
                                    redstones.add(new BlockPos(baseX + lx, baseY + ly, baseZ + lz));
                                }
                            }
                        }
                    }
                }

                updateMapList(amethystPositionsByChunk, key, amethysts);
                updateMapList(redstonePositionsByChunk, key, redstones);
                updateMapList(rarePositionsByChunk, key, rares);
            }
        }

        scannedBlockChunks.retainAll(loadedKeys);
        amethystPositionsByChunk.keySet().retainAll(loadedKeys);
        redstonePositionsByChunk.keySet().retainAll(loadedKeys);
        rarePositionsByChunk.keySet().retainAll(loadedKeys);
    }

    private static void updateMapList(Map<Long, List<BlockPos>> map, long key, List<BlockPos> list) {
        if (!list.isEmpty()) map.put(key, list);
        else map.remove(key);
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
        if (showPlayers && playerChunkSet.contains(chunkKey)) {
            return COLOR_ORANGE;
        }
        if (showRare && rarePositionsByChunk.containsKey(chunkKey)) {
            return COLOR_RED;
        }
        if (showPrioritySounds && prioritySoundMap.getOrDefault(chunkKey, new ArrayDeque<>()).size() >= PRIORITY_SOUND_THRESHOLD) {
            return COLOR_YELLOW;
        }
        if (showChests && chestPositionsByChunk.getOrDefault(chunkKey, Collections.emptyList()).size() >= CHEST_THRESHOLD) {
            return COLOR_PURPLE;
        }
        if (showRedstone && (redstonePositionsByChunk.containsKey(chunkKey) || minecartChunkSet.contains(chunkKey))) {
            return COLOR_WHITE;
        }
        if (showAmethyst && amethystPositionsByChunk.containsKey(chunkKey)) {
            return COLOR_CYAN;
        }
        if (showGeneralSounds && generalSoundMap.getOrDefault(chunkKey, new ArrayDeque<>()).size() >= GENERAL_SOUND_THRESHOLD) {
            return COLOR_GREEN;
        }
        return null;
    }

    private static void renderAll(MatrixStack matrices, Vec3d camPos, MinecraftClient client) {
        Set<Long> activeChunks = new HashSet<>();
        if (showPlayers) activeChunks.addAll(playerChunkSet);
        if (showRare) activeChunks.addAll(rarePositionsByChunk.keySet());
        if (showRedstone) {
            activeChunks.addAll(redstonePositionsByChunk.keySet());
            activeChunks.addAll(minecartChunkSet);
        }
        if (showChests) activeChunks.addAll(chestPositionsByChunk.keySet());
        if (showAmethyst) activeChunks.addAll(amethystPositionsByChunk.keySet());
        if (showPrioritySounds) activeChunks.addAll(prioritySoundMap.keySet());
        if (showGeneralSounds) activeChunks.addAll(generalSoundMap.keySet());

        if (activeChunks.isEmpty() && otherPlayerPositions.isEmpty() && minecartPositions.isEmpty()) return;

        VertexConsumerProvider.Immediate consumers = client.getBufferBuilders().getEntityVertexConsumers();

        matrices.push();
        matrices.translate(-camPos.x, -camPos.y, -camPos.z);
        Matrix4f mat = matrices.peek().getPositionMatrix();
        float chunkY = (float) (camPos.y - 1.55);

        Vec3d look = Vec3d.fromPolar(client.player.getPitch(), client.player.getYaw()).normalize();
        Vec3d tracerStart = camPos.add(look.multiply(0.6));

        // 수집 목록
        List<BlockPos> nearestChests = showChests ? collectNearest(chestPositionsByChunk.values(), camPos, MAX_TARGETS_PER_TYPE) : Collections.emptyList();
        List<BlockPos> nearestAmethysts = showAmethyst ? collectNearest(amethystPositionsByChunk.values(), camPos, MAX_TARGETS_PER_TYPE) : Collections.emptyList();
        List<BlockPos> nearestRedstones = showRedstone ? collectNearest(redstonePositionsByChunk.values(), camPos, MAX_TARGETS_PER_TYPE) : Collections.emptyList();
        List<BlockPos> nearestRares = showRare ? collectNearest(rarePositionsByChunk.values(), camPos, MAX_TARGETS_PER_TYPE) : Collections.emptyList();

        List<Vec3d> yellowPoints = new ArrayList<>();
        List<Vec3d> greenPoints = new ArrayList<>();
        for (Long key : activeChunks) {
            if (showPrioritySounds && prioritySoundMap.getOrDefault(key, new ArrayDeque<>()).size() >= PRIORITY_SOUND_THRESHOLD && lastPrioritySoundPos.containsKey(key)) {
                yellowPoints.add(lastPrioritySoundPos.get(key));
            } else if (showGeneralSounds && generalSoundMap.getOrDefault(key, new ArrayDeque<>()).size() >= GENERAL_SOUND_THRESHOLD && lastGeneralSoundPos.containsKey(key)) {
                greenPoints.add(lastGeneralSoundPos.get(key));
            }
        }

        // 1) 채워진 박스 & 청크 평면 렌더링
        VertexConsumer boxBuf = consumers.getBuffer(RenderLayers.debugFilledBox());

        for (Long key : activeChunks) {
            float[] color = resolveChunkColor(key);
            if (color == null) continue;
            float minX = ChunkPos.getPackedX(key) << 4;
            float minZ = ChunkPos.getPackedZ(key) << 4;
            drawDoubleSidedHorizontalQuad(boxBuf, mat, minX, chunkY, minZ, minX + 16, minZ + 16, color, CHUNK_ALPHA);
        }

        // 플레이어 발광 박스 (주황)
        if (showPlayers) {
            synchronized (otherPlayerPositions) {
                for (Vec3d p : otherPlayerPositions) {
                    drawFilledBox(boxBuf, mat, (float) p.x - 0.35f, (float) p.y - 1.0f, (float) p.z - 0.35f,
                            (float) p.x + 0.35f, (float) p.y + 0.9f, (float) p.z + 0.35f, COLOR_ORANGE, BOX_ALPHA);
                }
            }
        }

        // 수레 발광 박스 (하양)
        if (showRedstone) {
            synchronized (minecartPositions) {
                for (Vec3d p : minecartPositions) {
                    drawFilledBox(boxBuf, mat, (float) p.x - 0.5f, (float) p.y - 0.4f, (float) p.z - 0.5f,
                            (float) p.x + 0.5f, (float) p.y + 0.5f, (float) p.z + 0.5f, COLOR_WHITE, BOX_ALPHA);
                }
            }
        }

        for (BlockPos pos : nearestRares) {
            drawBlockBox(boxBuf, mat, pos, COLOR_RED);
        }
        for (BlockPos pos : nearestRedstones) {
            drawBlockBox(boxBuf, mat, pos, COLOR_WHITE);
        }
        for (BlockPos pos : nearestChests) {
            drawBlockBox(boxBuf, mat, pos, COLOR_PURPLE);
        }
        for (BlockPos pos : nearestAmethysts) {
            drawBlockBox(boxBuf, mat, pos, COLOR_CYAN);
        }
        for (Vec3d p : yellowPoints) {
            drawFilledBox(boxBuf, mat, (float) p.x - 0.4f, (float) p.y - 0.4f, (float) p.z - 0.4f,
                    (float) p.x + 0.4f, (float) p.y + 0.4f, (float) p.z + 0.4f, COLOR_YELLOW, BOX_ALPHA);
        }
        for (Vec3d p : greenPoints) {
            drawFilledBox(boxBuf, mat, (float) p.x - 0.4f, (float) p.y - 0.4f, (float) p.z - 0.4f,
                    (float) p.x + 0.4f, (float) p.y + 0.4f, (float) p.z + 0.4f, COLOR_GREEN, BOX_ALPHA);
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

        if (showTracers) {
            if (showPlayers) {
                synchronized (otherPlayerPositions) {
                    for (Vec3d p : otherPlayerPositions) {
                        drawTracer(lineBuf, mat, tracerStart, p, COLOR_ORANGE);
                    }
                }
            }
            if (showRedstone) {
                synchronized (minecartPositions) {
                    for (Vec3d p : minecartPositions) {
                        drawTracer(lineBuf, mat, tracerStart, p, COLOR_WHITE);
                    }
                }
            }
            for (BlockPos pos : nearestRares) drawTracer(lineBuf, mat, tracerStart, Vec3d.ofCenter(pos), COLOR_RED);
            for (BlockPos pos : nearestRedstones) drawTracer(lineBuf, mat, tracerStart, Vec3d.ofCenter(pos), COLOR_WHITE);
            for (BlockPos pos : nearestChests) drawTracer(lineBuf, mat, tracerStart, Vec3d.ofCenter(pos), COLOR_PURPLE);
            for (BlockPos pos : nearestAmethysts) drawTracer(lineBuf, mat, tracerStart, Vec3d.ofCenter(pos), COLOR_CYAN);
            for (Vec3d p : yellowPoints) drawTracer(lineBuf, mat, tracerStart, p, COLOR_YELLOW);
            for (Vec3d p : greenPoints) drawTracer(lineBuf, mat, tracerStart, p, COLOR_GREEN);
        }

        consumers.draw(RenderLayers.LINES);
        matrices.pop();
    }

    private static void drawBlockBox(VertexConsumer buf, Matrix4f mat, BlockPos pos, float[] color) {
        drawFilledBox(buf, mat, pos.getX() - 0.02f, pos.getY() - 0.02f, pos.getZ() - 0.02f,
                pos.getX() + 1.02f, pos.getY() + 1.02f, pos.getZ() + 1.02f, color, BOX_ALPHA);
    }

    private static void drawTracer(VertexConsumer buf, Matrix4f mat, Vec3d start, Vec3d end, float[] color) {
        drawLine(buf, mat, (float) start.x, (float) start.y, (float) start.z,
                (float) end.x, (float) end.y, (float) end.z, color, 0.88f);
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
        buf.vertex(mat, minX, y, minZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, minX, y, maxZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, maxX, y, maxZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, maxX, y, minZ).color(c[0], c[1], c[2], a);

        buf.vertex(mat, minX, y, minZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, maxX, y, minZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, maxX, y, maxZ).color(c[0], c[1], c[2], a);
        buf.vertex(mat, minX, y, maxZ).color(c[0], c[1], c[2], a);
    }

    private static void drawFilledBox(VertexConsumer buf, Matrix4f mat,
                                      float x1, float y1, float z1, float x2, float y2, float z2,
                                      float[] c, float a) {
        float r = c[0], g = c[1], b = c[2];
        buf.vertex(mat, x1, y1, z2).color(r, g, b, a);
        buf.vertex(mat, x2, y1, z2).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z2).color(r, g, b, a);
        buf.vertex(mat, x1, y2, z2).color(r, g, b, a);

        buf.vertex(mat, x2, y1, z1).color(r, g, b, a);
        buf.vertex(mat, x1, y1, z1).color(r, g, b, a);
        buf.vertex(mat, x1, y2, z1).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z1).color(r, g, b, a);

        buf.vertex(mat, x1, y1, z1).color(r, g, b, a);
        buf.vertex(mat, x1, y1, z2).color(r, g, b, a);
        buf.vertex(mat, x1, y2, z2).color(r, g, b, a);
        buf.vertex(mat, x1, y2, z1).color(r, g, b, a);

        buf.vertex(mat, x2, y1, z2).color(r, g, b, a);
        buf.vertex(mat, x2, y1, z1).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z1).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z2).color(r, g, b, a);

        buf.vertex(mat, x1, y2, z2).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z2).color(r, g, b, a);
        buf.vertex(mat, x2, y2, z1).color(r, g, b, a);
        buf.vertex(mat, x1, y2, z1).color(r, g, b, a);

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

    /**
     * J 키로 여는 기능 ON/OFF 및 관전 모드 메뉴 화면
     */
    public static class BaseFinderConfigScreen extends Screen {
        protected BaseFinderConfigScreen() {
            super(Text.literal("Anarchy BaseFinder 설정 (J)"));
        }

        private Text toggleLabel(String name, boolean value) {
            return Text.literal(name + ": " + (value ? "§aON" : "§cOFF"));
        }

        @Override
        protected void init() {
            int cx = this.width / 2;
            int y = 42;
            int w = 155;
            int h = 20;
            int gapX = 10;
            int leftX = cx - w - gapX / 2;
            int rightX = cx + gapX / 2;

            addDrawableChild(ButtonWidget.builder(toggleLabel("선(Tracer) 전체", showTracers), b -> {
                showTracers = !showTracers;
                b.setMessage(toggleLabel("선(Tracer) 전체", showTracers));
            }).dimensions(leftX, y, w, h).build());

            addDrawableChild(ButtonWidget.builder(toggleLabel("§6주황 플레이어", showPlayers), b -> {
                showPlayers = !showPlayers;
                b.setMessage(toggleLabel("§6주황 플레이어", showPlayers));
            }).dimensions(rightX, y, w, h).build());

            y += 26;
            addDrawableChild(ButtonWidget.builder(toggleLabel("§c빨강 고대잔해/희귀", showRare), b -> {
                showRare = !showRare;
                b.setMessage(toggleLabel("§c빨강 고대잔해/희귀", showRare));
            }).dimensions(leftX, y, w, h).build());

            addDrawableChild(ButtonWidget.builder(toggleLabel("§f하양 레드스톤/수레", showRedstone), b -> {
                showRedstone = !showRedstone;
                b.setMessage(toggleLabel("§f하양 레드스톤/수레", showRedstone));
            }).dimensions(rightX, y, w, h).build());

            y += 26;
            addDrawableChild(ButtonWidget.builder(toggleLabel("§d보라 상자/셜커", showChests), b -> {
                showChests = !showChests;
                b.setMessage(toggleLabel("§d보라 상자/셜커", showChests));
            }).dimensions(leftX, y, w, h).build());

            addDrawableChild(ButtonWidget.builder(toggleLabel("§b파랑 자란 자수정", showAmethyst), b -> {
                showAmethyst = !showAmethyst;
                b.setMessage(toggleLabel("§b파랑 자란 자수정", showAmethyst));
            }).dimensions(rightX, y, w, h).build());

            y += 26;
            addDrawableChild(ButtonWidget.builder(toggleLabel("§e노랑 핵심 소리", showPrioritySounds), b -> {
                showPrioritySounds = !showPrioritySounds;
                b.setMessage(toggleLabel("§e노랑 핵심 소리", showPrioritySounds));
            }).dimensions(leftX, y, w, h).build());

            addDrawableChild(ButtonWidget.builder(toggleLabel("§a초록 일반 소리", showGeneralSounds), b -> {
                showGeneralSounds = !showGeneralSounds;
                b.setMessage(toggleLabel("§a초록 일반 소리", showGeneralSounds));
            }).dimensions(rightX, y, w, h).build());

            // 관전 모드 시작 버튼
            y += 34;
            int fullW = w * 2 + gapX;
            addDrawableChild(ButtonWidget.builder(
                    Text.literal("§b관전 모드 시작 (ESC 또는 K로 중단)"),
                    b -> {
                        MinecraftClient mc = MinecraftClient.getInstance();
                        mc.setScreen(null);
                        startFreecam(mc);
                    }
            ).dimensions(leftX, y, fullW, 24).build());

            // 닫기 버튼
            y += 30;
            addDrawableChild(ButtonWidget.builder(
                    Text.literal("닫기"),
                    b -> this.close()
            ).dimensions(cx - 60, y, 120, 20).build());
        }

        @Override
        public void render(DrawContext context, int mouseX, int mouseY, float delta) {
            super.render(context, mouseX, mouseY, delta);
            context.drawCenteredTextWithShadow(this.textRenderer, this.title, this.width / 2, 18, 0xFFFFFFFF);
        }

        @Override
        public boolean shouldPause() {
            return false;
        }
    }
}
