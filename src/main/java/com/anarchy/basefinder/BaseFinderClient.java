package com.anarchy.basefinder;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.BuiltBuffer;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.client.sound.SoundInstanceListener;
import net.minecraft.client.sound.WeightedSoundSet;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.vehicle.AbstractMinecartEntity;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.GlobalPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.WorldChunk;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public class BaseFinderClient implements ClientModInitializer, SoundInstanceListener {

    // ===== 임계값 및 상수 =====
    private static final int CHEST_THRESHOLD = 3;
    private static final int GENERAL_SOUND_THRESHOLD = 12;
    private static final int PRIORITY_SOUND_THRESHOLD = 5;
    private static final long SOUND_WINDOW_MS = 45_000L;
    private static final int HIGH_SCORE_THRESHOLD = 20;
    private static final int MAX_TARGETS_PER_TYPE = 32;
    private static final int SCAN_INTERVAL_TICKS = 20;

    // ===== 검정색 단일 선택(라디오) 모드 =====
    public static final int BLACK_MODE_OFF = 0;
    public static final int BLACK_MODE_HIGH_SCORE = 1;
    public static final int BLACK_MODE_BEST_BASE = 2;
    public static final int BLACK_MODE_DEATH_POS = 3;
    public static final int BLACK_MODE_STRUCTURES = 4;

    // ===== 기능 토글 상태 =====
    public static boolean modEnabled = true;
    public static boolean showPurple = true;
    public static boolean showGreen = true;
    public static boolean showYellow = true;
    public static boolean showBlue = true;
    public static boolean showOrange = true;
    public static boolean showRed = true;
    public static boolean showWhite = true;
    public static boolean showEsp = true;
    public static int blackMode = BLACK_MODE_HIGH_SCORE;
    public static int detectRadius = 24;

    // ===== 키 바인딩 =====
    private static KeyBinding menuKey;
    private static KeyBinding toggleKey;

    // ===== 사운드 및 감지 데이터 =====
    private static final Map<ChunkPos, Deque<Long>> generalSounds = new ConcurrentHashMap<>();
    private static final Map<ChunkPos, Deque<Long>> prioritySounds = new ConcurrentHashMap<>();
    private static final Map<ChunkPos, Vec3d> lastGeneralSoundPos = new ConcurrentHashMap<>();
    private static final Map<ChunkPos, Vec3d> lastPrioritySoundPos = new ConcurrentHashMap<>();
    private static final Map<ChunkPos, Integer> purpleChunks = new ConcurrentHashMap<>();
    private static final Set<ChunkPos> blueChunks = ConcurrentHashMap.newKeySet();
    private static final Set<ChunkPos> orangeChunks = ConcurrentHashMap.newKeySet();
    private static final Set<ChunkPos> redChunks = ConcurrentHashMap.newKeySet();
    private static final Set<ChunkPos> whiteChunks = ConcurrentHashMap.newKeySet();

    private static volatile List<Vec3d> purpleTargets = new ArrayList<>();
    private static volatile List<Vec3d> blueTargets = new ArrayList<>();
    private static volatile List<Vec3d> orangeTargets = new ArrayList<>();
    private static volatile List<Vec3d> redTargets = new ArrayList<>();
    private static volatile List<Vec3d> whiteTargets = new ArrayList<>();
    private static volatile List<Vec3d> blackTargets = new ArrayList<>();
    private static volatile Set<ChunkPos> blackChunks = ConcurrentHashMap.newKeySet();
    private static final Set<ChunkPos> alertedHighScoreChunks = ConcurrentHashMap.newKeySet();

    // ===== 죽은 좌표 자체 기록 (서버 동기화 보조) =====
    private static Vec3d lastClientDeathPos = null;
    private static String lastClientDeathDim = null;
    private static boolean wasPlayerAlive = true;

    // ===== 관전 모드(Freecam) 상태 =====
    public static boolean freecamActive = false;
    private static ArmorStandEntity freecamEntity = null;
    private static double freecamX, freecamY, freecamZ;
    private static float freecamYaw, freecamPitch;
    private static final double FREECAM_SPEED = 0.65;

    // ===== 내부 상태 =====
    private static boolean soundListenerRegistered = false;
    private static int tickCounter = 0;
    private static String lastWorldKey = "";

    @Override
    public void onInitializeClient() {
        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.basefinder.menu",
            InputUtil.Type.KEYSYM,
            GLFW.GLFW_KEY_J,
            "category.basefinder.main"
        ));

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.basefinder.toggle",
            InputUtil.Type.KEYSYM,
            GLFW.GLFW_KEY_K,
            "category.basefinder.main"
        ));

        // 틱 시작: 관전 중 본체 입력 완전 차단
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            if (freecamActive && client.player != null) {
                suppressPlayerMovement(client);
            }
        });

        // 틱 끝: 키 처리, 관전 카메라 이동, 청크 스캔
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null || client.world == null) {
                if (freecamActive) {
                    stopFreecam(client, false);
                }
                return;
            }

            if (!soundListenerRegistered) {
                client.getSoundManager().registerListener(this);
                soundListenerRegistered = true;
            }

            String currentDim = client.world.getRegistryKey().getValue().toString();
            if (!currentDim.equals(lastWorldKey)) {
                lastWorldKey = currentDim;
                clearAllData();
                if (freecamActive) {
                    stopFreecam(client, false);
                }
            }

            // 사망 좌표 추적
            boolean alive = client.player.isAlive();
            if (wasPlayerAlive && !alive) {
                lastClientDeathPos = new Vec3d(client.player.getX(), client.player.getY() + 0.5, client.player.getZ());
                lastClientDeathDim = currentDim;
            }
            wasPlayerAlive = alive;

            // K 키 처리: 관전 중이면 관전 종료, 아니면 모드 ON/OFF
            while (toggleKey.wasPressed()) {
                if (freecamActive) {
                    stopFreecam(client, true);
                } else {
                    modEnabled = !modEnabled;
                    client.player.sendMessage(
                        Text.literal(modEnabled ? "§a[BaseFinder] 켜짐" : "§c[BaseFinder] 꺼짐"),
                        true
                    );
                }
            }

            // J 키 처리: 설정 메뉴 열기
            while (menuKey.wasPressed()) {
                if (freecamActive) {
                    stopFreecam(client, false);
                }
                client.setScreen(new BaseFinderConfigScreen(client.currentScreen));
            }

            // 관전 모드 업데이트
            if (freecamActive) {
                if (client.currentScreen != null) {
                    stopFreecam(client, true);
                } else {
                    tickFreecam(client);
                }
            }

            // 주기적 청크 스캔
            tickCounter++;
            if (modEnabled && tickCounter % SCAN_INTERVAL_TICKS == 0) {
                scanLoadedChunks(client);
            }
        });

        // 월드 렌더링 (물/유리 뒤에서도 가려지지 않도록 WorldRenderEvents.LAST 사용)
        WorldRenderEvents.LAST.register(this::onWorldRender);
    }

    // ===== 관전 모드(Freecam) =====
    public static void startFreecam(MinecraftClient client) {
        if (client.player == null || client.world == null) return;
        freecamX = client.player.getX();
        freecamY = client.player.getY();
        freecamZ = client.player.getZ();
        freecamYaw = client.player.getYaw();
        freecamPitch = client.player.getPitch();

        freecamEntity = new ArmorStandEntity(EntityType.ARMOR_STAND, client.world);
        freecamEntity.setInvisible(true);
        freecamEntity.setNoGravity(true);
        freecamEntity.noClip = true;
        freecamEntity.setPosition(freecamX, freecamY, freecamZ);
        freecamEntity.setYaw(freecamYaw);
        freecamEntity.setPitch(freecamPitch);
        freecamEntity.setHeadYaw(freecamYaw);
        freecamEntity.resetPosition();
        freecamEntity.prevX = freecamX;
        freecamEntity.prevY = freecamY;
        freecamEntity.prevZ = freecamZ;
        freecamEntity.prevYaw = freecamYaw;
        freecamEntity.prevPitch = freecamPitch;
        freecamEntity.prevHeadYaw = freecamYaw;

        freecamActive = true;
        client.setCameraEntity(freecamEntity);
        suppressPlayerMovement(client);
        client.player.sendMessage(Text.literal("§b[관전 모드] 켜짐 (WASD/스페이스/시프트 이동, Ctrl 가속, K 또는 ESC 종료)"), true);
    }

    public static void stopFreecam(MinecraftClient client, boolean notify) {
        freecamActive = false;
        if (client.player != null) {
            client.setCameraEntity(client.player);
            if (notify) {
                client.player.sendMessage(Text.literal("§e[관전 모드] 종료됨"), true);
            }
        }
        freecamEntity = null;
    }

    private static void suppressPlayerMovement(MinecraftClient client) {
        client.options.forwardKey.setPressed(false);
        client.options.backKey.setPressed(false);
        client.options.leftKey.setPressed(false);
        client.options.rightKey.setPressed(false);
        client.options.jumpKey.setPressed(false);
        client.options.sneakKey.setPressed(false);
        client.options.sprintKey.setPressed(false);
        if (client.player != null) {
            client.player.setSprinting(false);
            client.player.setVelocity(Vec3d.ZERO);
        }
    }

    private static void tickFreecam(MinecraftClient client) {
        if (freecamEntity == null || client.player == null) {
            stopFreecam(client, false);
            return;
        }

        suppressPlayerMovement(client);

        // 마우스 시선은 플레이어 회전을 따라가되 본체는 고정
        freecamYaw = client.player.getYaw();
        freecamPitch = client.player.getPitch();

        long win = client.getWindow().getHandle();
        boolean forward = InputUtil.isKeyPressed(win, GLFW.GLFW_KEY_W);
        boolean back = InputUtil.isKeyPressed(win, GLFW.GLFW_KEY_S);
        boolean left = InputUtil.isKeyPressed(win, GLFW.GLFW_KEY_A);
        boolean right = InputUtil.isKeyPressed(win, GLFW.GLFW_KEY_D);
        boolean up = InputUtil.isKeyPressed(win, GLFW.GLFW_KEY_SPACE);
        boolean down = InputUtil.isKeyPressed(win, GLFW.GLFW_KEY_LEFT_SHIFT);
        boolean boost = InputUtil.isKeyPressed(win, GLFW.GLFW_KEY_LEFT_CONTROL);

        double speed = boost ? FREECAM_SPEED * 2.5 : FREECAM_SPEED;
        float yawRad = (float) Math.toRadians(freecamYaw);
        double forwardX = -Math.sin(yawRad);
        double forwardZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);

        double dx = 0, dy = 0, dz = 0;
        if (forward) { dx += forwardX; dz += forwardZ; }
        if (back)    { dx -= forwardX; dz -= forwardZ; }
        if (right)   { dx += rightX;   dz += rightZ;   }
        if (left)    { dx -= rightX;   dz -= rightZ;   }
        if (up)      { dy += 1.0; }
        if (down)    { dy -= 1.0; }

        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len > 0.0001) {
            freecamX += (dx / len) * speed;
            freecamY += (dy / len) * speed;
            freecamZ += (dz / len) * speed;
        }

        // 깜박임 방지: 이전 프레임 좌표/회전을 정확히 기록한 뒤 새 좌표 설정
        freecamEntity.prevX = freecamEntity.getX();
        freecamEntity.prevY = freecamEntity.getY();
        freecamEntity.prevZ = freecamEntity.getZ();
        freecamEntity.prevYaw = freecamEntity.getYaw();
        freecamEntity.prevPitch = freecamEntity.getPitch();
        freecamEntity.prevHeadYaw = freecamEntity.headYaw;

        freecamEntity.setPosition(freecamX, freecamY, freecamZ);
        freecamEntity.setYaw(freecamYaw);
        freecamEntity.setPitch(freecamPitch);
        freecamEntity.setHeadYaw(freecamYaw);

        if (client.getCameraEntity() != freecamEntity) {
            client.setCameraEntity(freecamEntity);
        }
    }

    // ===== 사운드 감지 (초록 / 노랑) =====
    @Override
    public void onSoundPlayed(SoundInstance sound, WeightedSoundSet soundSet, float range) {
        if (!modEnabled || sound == null) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) return;

        Identifier id = sound.getId();
        if (id == null) return;
        String path = id.getPath();

        double sx = sound.getX();
        double sy = sound.getY();
        double sz = sound.getZ();
        ChunkPos cp = new ChunkPos(BlockPos.ofFloored(sx, sy, sz));
        long now = System.currentTimeMillis();

        boolean isFootstep = path.contains(".step") || path.contains("footstep");
        if (isFootstep) {
            double hDistSq = Math.pow(sx - client.player.getX(), 2) + Math.pow(sz - client.player.getZ(), 2);
            double vDist = Math.abs(sy - client.player.getY());
            if (hDistSq <= 3.5 * 3.5 && vDist <= 3.0) {
                return; // 본인 발소리 제외
            }
        }

        boolean isPriority = isFootstep
            || path.contains("chest")
            || path.contains("barrel")
            || path.contains("shulker_box")
            || path.contains("piston");

        if (isPriority) {
            addSoundSample(prioritySounds, cp, now);
            lastPrioritySoundPos.put(cp, new Vec3d(sx, sy, sz));
        } else {
            addSoundSample(generalSounds, cp, now);
            lastGeneralSoundPos.put(cp, new Vec3d(sx, sy, sz));
        }
    }

    private static void addSoundSample(Map<ChunkPos, Deque<Long>> map, ChunkPos cp, long now) {
        Deque<Long> q = map.computeIfAbsent(cp, k -> new ArrayDeque<>());
        synchronized (q) {
            q.addLast(now);
            while (!q.isEmpty() && now - q.peekFirst() > SOUND_WINDOW_MS) {
                q.pollFirst();
            }
        }
    }

    private static int countRecentSounds(Map<ChunkPos, Deque<Long>> map, ChunkPos cp, long now) {
        Deque<Long> q = map.get(cp);
        if (q == null) return 0;
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > SOUND_WINDOW_MS) {
                q.pollFirst();
            }
            return q.size();
        }
    }

    // ===== 청크 & 엔티티 스캔 (ChunkSection 최적화 적용) =====
    private static void scanLoadedChunks(MinecraftClient client) {
        World world = client.world;
        PlayerEntity self = client.player;
        if (world == null || self == null) return;

        Entity refEntity = (freecamActive && freecamEntity != null) ? freecamEntity : self;
        Vec3d refPos = new Vec3d(refEntity.getX(), refEntity.getY(), refEntity.getZ());
        ChunkPos center = new ChunkPos(refEntity.getBlockPos());

        int radius = Math.min(detectRadius, client.options.getViewDistance().getValue() + 2);
        int minY = world.getBottomY();
        int maxY = minY + world.getHeight() - 1;

        Map<ChunkPos, Integer> nextPurpleChunks = new ConcurrentHashMap<>();
        Set<ChunkPos> nextBlueChunks = ConcurrentHashMap.newKeySet();
        Set<ChunkPos> nextOrangeChunks = ConcurrentHashMap.newKeySet();
        Set<ChunkPos> nextRedChunks = ConcurrentHashMap.newKeySet();
        Set<ChunkPos> nextWhiteChunks = ConcurrentHashMap.newKeySet();
        Set<ChunkPos> nextBlackChunks = ConcurrentHashMap.newKeySet();

        List<Vec3d> nextPurpleTargets = new ArrayList<>();
        List<Vec3d> nextBlueTargets = new ArrayList<>();
        List<Vec3d> nextOrangeTargets = new ArrayList<>();
        List<Vec3d> nextRedTargets = new ArrayList<>();
        List<Vec3d> nextWhiteTargets = new ArrayList<>();
        List<Vec3d> nextBlackTargets = new ArrayList<>();

        // 1. 주황색: 다른 플레이어 감지
        for (PlayerEntity other : world.getPlayers()) {
            if (other == self || other == freecamEntity) continue;
            ChunkPos cp = other.getChunkPos();
            nextOrangeChunks.add(cp);
            nextOrangeTargets.add(new Vec3d(other.getX(), other.getY() + 0.9, other.getZ()));
        }

        // 2. 엔티티 스캔 (마인카트, 갑옷 거치대, 농장/기지 엔티티)
        Map<ChunkPos, Integer> whiteEntityCount = new ConcurrentHashMap<>();
        Map<ChunkPos, Integer> undergroundWhiteEntityCount = new ConcurrentHashMap<>();
        Map<ChunkPos, Integer> farmEntityCount = new ConcurrentHashMap<>();
        Map<ChunkPos, Vec3d> chunkAnchorPos = new ConcurrentHashMap<>();

        Box scanBox = new Box(
            (center.x - radius) * 16.0, minY, (center.z - radius) * 16.0,
            (center.x + radius + 1) * 16.0, maxY + 1.0, (center.z + radius + 1) * 16.0
        );
        List<Entity> entities = world.getEntitiesByClass(Entity.class, scanBox, e -> e != self && e != freecamEntity);
        for (Entity e : entities) {
            ChunkPos cp = e.getChunkPos();
            Vec3d ep = new Vec3d(e.getX(), e.getY() + 0.5, e.getZ());
            if (e instanceof AbstractMinecartEntity || e instanceof ArmorStandEntity) {
                nextWhiteChunks.add(cp);
                nextWhiteTargets.add(ep);
                whiteEntityCount.merge(cp, 1, Integer::sum);
                if (!world.isSkyVisible(e.getBlockPos().up())) {
                    undergroundWhiteEntityCount.merge(cp, 1, Integer::sum);
                }
                chunkAnchorPos.putIfAbsent(cp, ep);
            } else if (e instanceof VillagerEntity || e instanceof ItemFrameEntity || e instanceof AnimalEntity) {
                farmEntityCount.merge(cp, 1, Integer::sum);
                chunkAnchorPos.putIfAbsent(cp, ep);
            }
        }

        // 3. 로드된 청크 블록 스캔 (빈 공기 섹션 건너뛰어 렉 최소화)
        BlockPos.Mutable mpos = new BlockPos.Mutable();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int cx = center.x + dx;
                int cz = center.z + dz;
                WorldChunk chunk = client.world.getChunkManager().getWorldChunk(cx, cz);
                if (chunk == null) continue;

                ChunkPos cp = chunk.getPos();
                int chestCount = 0;
                int undergroundChestCount = 0;
                int whiteCount = whiteEntityCount.getOrDefault(cp, 0);
                int undergroundWhiteCount = undergroundWhiteEntityCount.getOrDefault(cp, 0);
                int highValCount = 0;
                int midValCount = 0;

                Vec3d bestBaseAnchor = chunkAnchorPos.get(cp);
                Vec3d highScoreAnchor = chunkAnchorPos.get(cp);

                int baseX = cp.getStartX();
                int baseZ = cp.getStartZ();
                ChunkSection[] sections = chunk.getSectionArray();

                for (int si = 0; si < sections.length; si++) {
                    ChunkSection section = sections[si];
                    if (section == null || section.isEmpty()) continue;
                    int sectionBottomY = minY + (si * 16);

                    for (int ly = 0; ly < 16; ly++) {
                        int y = sectionBottomY + ly;
                        for (int lx = 0; lx < 16; lx++) {
                            for (int lz = 0; lz < 16; lz++) {
                                BlockState state = section.getBlockState(lx, ly, lz);
                                if (state.isAir()) continue;
                                Block b = state.getBlock();

                                // 보라색: 상자/통/셜커
                                if (isStorageBlock(b)) {
                                    mpos.set(baseX + lx, y, baseZ + lz);
                                    chestCount++;
                                    Vec3d p = Vec3d.ofCenter(mpos);
                                    nextPurpleTargets.add(p);
                                    if (highScoreAnchor == null) highScoreAnchor = p;
                                    if (!world.isSkyVisible(mpos.up())) {
                                        undergroundChestCount++;
                                        if (bestBaseAnchor == null) bestBaseAnchor = p;
                                    }
                                }
                                // 하늘색: 자수정 군집
                                else if (b == Blocks.AMETHYST_CLUSTER) {
                                    mpos.set(baseX + lx, y, baseZ + lz);
                                    nextBlueChunks.add(cp);
                                    nextBlueTargets.add(Vec3d.ofCenter(mpos));
                                }
                                // 빨강색: 희귀/기지 블록 (다이아 블록 포함)
                                else if (isRedBlock(b)) {
                                    mpos.set(baseX + lx, y, baseZ + lz);
                                    nextRedChunks.add(cp);
                                    Vec3d p = Vec3d.ofCenter(mpos);
                                    nextRedTargets.add(p);
                                    if (b == Blocks.RESPAWN_ANCHOR || b == Blocks.DIAMOND_BLOCK) {
                                        highValCount++;
                                        highScoreAnchor = p;
                                    }
                                }
                                // 하양색: 레드스톤/레일
                                else if (isWhiteBlock(b)) {
                                    mpos.set(baseX + lx, y, baseZ + lz);
                                    whiteCount++;
                                    nextWhiteChunks.add(cp);
                                    Vec3d p = Vec3d.ofCenter(mpos);
                                    nextWhiteTargets.add(p);
                                    if (highScoreAnchor == null) highScoreAnchor = p;
                                    if (!world.isSkyVisible(mpos.up())) {
                                        undergroundWhiteCount++;
                                        if (bestBaseAnchor == null) bestBaseAnchor = p;
                                    }
                                }
                                // 고득점 기지 핵심 블록 (+10점)
                                else if (isHighValueBaseBlock(b)) {
                                    mpos.set(baseX + lx, y, baseZ + lz);
                                    highValCount++;
                                    highScoreAnchor = Vec3d.ofCenter(mpos);
                                }
                                // 고득점 기지 보조 블록 (+5점)
                                else if (isMidValueBaseBlock(b)) {
                                    mpos.set(baseX + lx, y, baseZ + lz);
                                    midValCount++;
                                    if (highScoreAnchor == null) highScoreAnchor = Vec3d.ofCenter(mpos);
                                }

                                // 검정 모드 4: 구조물 안내
                                if (blackMode == BLACK_MODE_STRUCTURES && isStructureBlock(b)) {
                                    mpos.set(baseX + lx, y, baseZ + lz);
                                    nextBlackChunks.add(cp);
                                    nextBlackTargets.add(Vec3d.ofCenter(mpos));
                                }
                            }
                        }
                    }
                }

                if (chestCount >= CHEST_THRESHOLD) {
                    nextPurpleChunks.put(cp, chestCount);
                }

                // 검정 모드 1: 고득점 기지 (복합 점수 >= 20)
                if (blackMode == BLACK_MODE_HIGH_SCORE) {
                    int farmEntities = farmEntityCount.getOrDefault(cp, 0);
                    int score = (highValCount * 10)
                        + (midValCount * 5)
                        + (chestCount * 3)
                        + (whiteCount * 2)
                        + (farmEntities * 2);

                    if (score >= HIGH_SCORE_THRESHOLD) {
                        nextBlackChunks.add(cp);
                        Vec3d anchor = highScoreAnchor != null
                            ? highScoreAnchor
                            : new Vec3d(cp.getStartX() + 8.5, self.getY(), cp.getStartZ() + 8.5);
                        nextBlackTargets.add(anchor);

                        if (alertedHighScoreChunks.add(cp)) {
                            self.sendMessage(Text.literal(String.format(
                                "§8[고득점 기지 발견!] §f점수 §e%d점 §7| 좌표 §bX:%d Y:%d Z:%d §7(상자:%d, 레드스톤:%d)",
                                score, (int) anchor.x, (int) anchor.y, (int) anchor.z, chestCount, whiteCount
                            )), false);
                            self.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.2f);
                        }
                    }
                }
                // 검정 모드 2: 지하 기지 찾기 (하늘 덮임 + 상자 5개 이상 또는 하양 10개 이상)
                else if (blackMode == BLACK_MODE_BEST_BASE) {
                    if (undergroundChestCount >= 5 || undergroundWhiteCount >= 10) {
                        nextBlackChunks.add(cp);
                        Vec3d anchor = bestBaseAnchor != null
                            ? bestBaseAnchor
                            : new Vec3d(cp.getStartX() + 8.5, self.getY(), cp.getStartZ() + 8.5);
                        nextBlackTargets.add(anchor);
                    }
                }
            }
        }

        // 검정 모드 3: 죽은 좌표 안내
        if (blackMode == BLACK_MODE_DEATH_POS) {
            Vec3d deathTarget = null;
            Optional<GlobalPos> lastDeathOpt = self.getLastDeathPos();
            if (lastDeathOpt.isPresent()) {
                GlobalPos gp = lastDeathOpt.get();
                if (gp.dimension().equals(world.getRegistryKey())) {
                    deathTarget = Vec3d.ofCenter(gp.pos());
                }
            }
            if (deathTarget == null && lastClientDeathPos != null
                && world.getRegistryKey().getValue().toString().equals(lastClientDeathDim)) {
                deathTarget = lastClientDeathPos;
            }
            if (deathTarget != null) {
                nextBlackChunks.add(new ChunkPos(BlockPos.ofFloored(deathTarget)));
                nextBlackTargets.add(deathTarget);
            }
        }

        // 거리순 정렬 및 상한 적용
        purpleChunks.clear(); purpleChunks.putAll(nextPurpleChunks);
        blueChunks.clear(); blueChunks.addAll(nextBlueChunks);
        orangeChunks.clear(); orangeChunks.addAll(nextOrangeChunks);
        redChunks.clear(); redChunks.addAll(nextRedChunks);
        whiteChunks.clear(); whiteChunks.addAll(nextWhiteChunks);
        blackChunks = nextBlackChunks;

        purpleTargets = keepNearest(nextPurpleTargets, refPos, MAX_TARGETS_PER_TYPE);
        blueTargets = keepNearest(nextBlueTargets, refPos, MAX_TARGETS_PER_TYPE);
        orangeTargets = keepNearest(nextOrangeTargets, refPos, MAX_TARGETS_PER_TYPE);
        redTargets = keepNearest(nextRedTargets, refPos, MAX_TARGETS_PER_TYPE);
        whiteTargets = keepNearest(nextWhiteTargets, refPos, MAX_TARGETS_PER_TYPE);
        blackTargets = keepNearest(nextBlackTargets, refPos, MAX_TARGETS_PER_TYPE);
    }

    private static List<Vec3d> keepNearest(List<Vec3d> list, Vec3d origin, int limit) {
        if (list.size() <= limit) return list;
        list.sort(Comparator.comparingDouble(v -> v.squaredDistanceTo(origin)));
        return new ArrayList<>(list.subList(0, limit));
    }

    private static boolean isStorageBlock(Block b) {
        return b == Blocks.CHEST
            || b == Blocks.TRAPPED_CHEST
            || b == Blocks.BARREL
            || b instanceof ShulkerBoxBlock;
    }

    private static boolean isRedBlock(Block b) {
        return b == Blocks.ANCIENT_DEBRIS
            || b == Blocks.DEEPSLATE_EMERALD_ORE
            || b == Blocks.DEEPSLATE_COAL_ORE
            || b == Blocks.RESPAWN_ANCHOR
            || b == Blocks.DIAMOND_BLOCK;
    }

    private static boolean isWhiteBlock(Block b) {
        return b == Blocks.REDSTONE_WIRE
            || b == Blocks.REDSTONE_BLOCK
            || b == Blocks.REDSTONE_TORCH
            || b == Blocks.REDSTONE_WALL_TORCH
            || b == Blocks.REPEATER
            || b == Blocks.COMPARATOR
            || b == Blocks.PISTON
            || b == Blocks.STICKY_PISTON
            || b == Blocks.OBSERVER
            || b == Blocks.HOPPER
            || b == Blocks.DROPPER
            || b == Blocks.DISPENSER
            || b == Blocks.REDSTONE_LAMP
            || b == Blocks.TARGET
            || b == Blocks.SCULK_SENSOR
            || b == Blocks.CALIBRATED_SCULK_SENSOR
            || b == Blocks.CRAFTER
            || b == Blocks.RAIL
            || b == Blocks.POWERED_RAIL
            || b == Blocks.DETECTOR_RAIL
            || b == Blocks.ACTIVATOR_RAIL;
    }

    private static boolean isHighValueBaseBlock(Block b) {
        return b == Blocks.NETHER_PORTAL
            || b == Blocks.ENCHANTING_TABLE
            || b == Blocks.ENDER_CHEST
            || b == Blocks.BEACON
            || b == Blocks.RESPAWN_ANCHOR;
    }

    private static boolean isMidValueBaseBlock(Block b) {
        return b == Blocks.ANVIL
            || b == Blocks.CHIPPED_ANVIL
            || b == Blocks.DAMAGED_ANVIL
            || b == Blocks.BREWING_STAND
            || b == Blocks.FURNACE
            || b == Blocks.BLAST_FURNACE
            || b == Blocks.SMOKER
            || b == Blocks.CRAFTING_TABLE
            || b == Blocks.SMITHING_TABLE
            || b == Blocks.GRINDSTONE
            || b == Blocks.STONECUTTER
            || b instanceof BedBlock;
    }

    private static boolean isStructureBlock(Block b) {
        return b == Blocks.SPAWNER
            || b == Blocks.TRIAL_SPAWNER
            || b == Blocks.VAULT
            || b == Blocks.END_PORTAL_FRAME
            || b == Blocks.SCULK_SHRIEKER
            || b == Blocks.BELL;
    }

    private static void clearAllData() {
        generalSounds.clear();
        prioritySounds.clear();
        lastGeneralSoundPos.clear();
        lastPrioritySoundPos.clear();
        purpleChunks.clear();
        blueChunks.clear();
        orangeChunks.clear();
        redChunks.clear();
        whiteChunks.clear();
        blackChunks.clear();
        alertedHighScoreChunks.clear();
        purpleTargets = new ArrayList<>();
        blueTargets = new ArrayList<>();
        orangeTargets = new ArrayList<>();
        redTargets = new ArrayList<>();
        whiteTargets = new ArrayList<>();
        blackTargets = new ArrayList<>();
    }

    // ===== 월드 렌더링 (1.21.1 벽 투시 ESP + 트레이서) =====
    private void onWorldRender(WorldRenderContext context) {
        if (!modEnabled) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.world == null) return;

        MatrixStack matrices = context.matrixStack();
        if (matrices == null || context.camera() == null) return;

        Vec3d camPos = context.camera().getPos();
        Entity camEnt = client.getCameraEntity() != null ? client.getCameraEntity() : client.player;
        float yawRad = (float) Math.toRadians(camEnt.getYaw());
        float pitchRad = (float) Math.toRadians(camEnt.getPitch());
        Vec3d lookVec = new Vec3d(
            -MathHelper.sin(yawRad) * MathHelper.cos(pitchRad),
            -MathHelper.sin(pitchRad),
            MathHelper.cos(yawRad) * MathHelper.cos(pitchRad)
        );
        Vec3d tracerStart = camPos.add(lookVec.multiply(1.5));

        double highlightY = Math.floor(camEnt.getY()) - 1.0;
        long now = System.currentTimeMillis();

        List<Vec3d> activeGreenSounds = new ArrayList<>();
        List<Vec3d> activeYellowSounds = new ArrayList<>();

        matrices.push();
        matrices.translate(-camPos.x, -camPos.y, -camPos.z);

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorProgram);

        // 1. 채워진 면 렌더링 (청크 하이라이트 + ESP 박스)
        BufferBuilder fillBuf = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);

        if (showPurple) {
            for (ChunkPos cp : purpleChunks.keySet()) {
                drawChunkHighlight(matrices, fillBuf, cp, highlightY, 0.68f, 0.20f, 0.95f, 0.22f);
            }
        }
        if (showGreen) {
            for (ChunkPos cp : generalSounds.keySet()) {
                if (countRecentSounds(generalSounds, cp, now) >= GENERAL_SOUND_THRESHOLD) {
                    drawChunkHighlight(matrices, fillBuf, cp, highlightY + 0.05, 0.20f, 0.90f, 0.30f, 0.22f);
                    Vec3d sp = lastGeneralSoundPos.get(cp);
                    if (sp != null) activeGreenSounds.add(sp);
                }
            }
        }
        if (showYellow) {
            for (ChunkPos cp : prioritySounds.keySet()) {
                if (countRecentSounds(prioritySounds, cp, now) >= PRIORITY_SOUND_THRESHOLD) {
                    drawChunkHighlight(matrices, fillBuf, cp, highlightY + 0.10, 1.00f, 0.92f, 0.15f, 0.25f);
                    Vec3d sp = lastPrioritySoundPos.get(cp);
                    if (sp != null) activeYellowSounds.add(sp);
                }
            }
        }
        if (showBlue) {
            for (ChunkPos cp : blueChunks) {
                drawChunkHighlight(matrices, fillBuf, cp, highlightY + 0.15, 0.20f, 0.85f, 1.00f, 0.22f);
            }
        }
        if (showOrange) {
            for (ChunkPos cp : orangeChunks) {
                drawChunkHighlight(matrices, fillBuf, cp, highlightY + 0.20, 1.00f, 0.52f, 0.10f, 0.30f);
            }
        }
        if (showRed) {
            for (ChunkPos cp : redChunks) {
                drawChunkHighlight(matrices, fillBuf, cp, highlightY + 0.25, 0.95f, 0.15f, 0.15f, 0.26f);
            }
        }
        if (showWhite) {
            for (ChunkPos cp : whiteChunks) {
                drawChunkHighlight(matrices, fillBuf, cp, highlightY + 0.30, 0.95f, 0.95f, 0.95f, 0.22f);
            }
        }
        if (blackMode != BLACK_MODE_OFF) {
            for (ChunkPos cp : blackChunks) {
                drawChunkHighlight(matrices, fillBuf, cp, highlightY + 0.35, 0.06f, 0.06f, 0.08f, 0.42f);
            }
        }

        if (showEsp) {
            if (showPurple) drawFilledGroup(matrices, fillBuf, purpleTargets,      0.68f, 0.20f, 0.95f, 0.28f, 0.50);
            if (showGreen)  drawFilledGroup(matrices, fillBuf, activeGreenSounds,  0.20f, 0.90f, 0.30f, 0.25f, 0.45);
            if (showYellow) drawFilledGroup(matrices, fillBuf, activeYellowSounds, 1.00f, 0.92f, 0.15f, 0.30f, 0.50);
            if (showBlue)   drawFilledGroup(matrices, fillBuf, blueTargets,        0.20f, 0.85f, 1.00f, 0.28f, 0.48);
            if (showOrange) drawFilledGroup(matrices, fillBuf, orangeTargets,      1.00f, 0.52f, 0.10f, 0.30f, 0.55);
            if (showRed)    drawFilledGroup(matrices, fillBuf, redTargets,         0.95f, 0.15f, 0.15f, 0.28f, 0.50);
            if (showWhite)  drawFilledGroup(matrices, fillBuf, whiteTargets,       0.95f, 0.95f, 0.95f, 0.26f, 0.45);
            if (blackMode != BLACK_MODE_OFF) {
                drawFilledGroup(matrices, fillBuf, blackTargets, 0.05f, 0.05f, 0.08f, 0.45f, 0.65);
            }
        }

        BuiltBuffer builtFill = fillBuf.endNullable();
        if (builtFill != null) {
            BufferRenderer.drawWithGlobalProgram(builtFill);
        }

        // 2. 선 렌더링 (ESP 테두리 + 트레이서 안내선)
        RenderSystem.lineWidth(2.0f);
        BufferBuilder lineBuf = Tessellator.getInstance().begin(VertexFormat.DrawMode.DEBUG_LINES, VertexFormats.POSITION_COLOR);

        if (showEsp) {
            if (showPurple) drawLineGroup(matrices, lineBuf, tracerStart, purpleTargets,      0.68f, 0.20f, 0.95f, 0.50);
            if (showGreen)  drawLineGroup(matrices, lineBuf, tracerStart, activeGreenSounds,  0.20f, 0.90f, 0.30f, 0.45);
            if (showYellow) drawLineGroup(matrices, lineBuf, tracerStart, activeYellowSounds, 1.00f, 0.92f, 0.15f, 0.50);
            if (showBlue)   drawLineGroup(matrices, lineBuf, tracerStart, blueTargets,        0.20f, 0.85f, 1.00f, 0.48);
            if (showOrange) drawLineGroup(matrices, lineBuf, tracerStart, orangeTargets,      1.00f, 0.52f, 0.10f, 0.55);
            if (showRed)    drawLineGroup(matrices, lineBuf, tracerStart, redTargets,         0.95f, 0.15f, 0.15f, 0.50);
            if (showWhite)  drawLineGroup(matrices, lineBuf, tracerStart, whiteTargets,       0.95f, 0.95f, 0.95f, 0.45);
        }

        if (blackMode != BLACK_MODE_OFF) {
            for (Vec3d target : blackTargets) {
                drawTracer(matrices, lineBuf, tracerStart, target, 0.05f, 0.05f, 0.08f, 1.0f);
                if (showEsp) {
                    drawBoxOutline(matrices, lineBuf, target, 0.65, 0.05f, 0.05f, 0.08f, 1.0f);
                }
            }
        }

        BuiltBuffer builtLines = lineBuf.endNullable();
        if (builtLines != null) {
            BufferRenderer.drawWithGlobalProgram(builtLines);
        }

        // OpenGL 상태 복구
        RenderSystem.lineWidth(1.0f);
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();

        matrices.pop();
    }

    private static void drawFilledGroup(
        MatrixStack matrices, BufferBuilder buf, List<Vec3d> targets,
        float r, float g, float b, float a, double halfSize
    ) {
        for (Vec3d t : targets) {
            drawFilledBox(matrices, buf, t, halfSize, r, g, b, a);
        }
    }

    private static void drawLineGroup(
        MatrixStack matrices, BufferBuilder buf, Vec3d tracerStart, List<Vec3d> targets,
        float r, float g, float b, double halfSize
    ) {
        for (Vec3d t : targets) {
            drawBoxOutline(matrices, buf, t, halfSize, r, g, b, 0.95f);
            drawTracer(matrices, buf, tracerStart, t, r, g, b, 0.85f);
        }
    }

    private static void drawChunkHighlight(
        MatrixStack matrices, BufferBuilder vc, ChunkPos cp, double y,
        float r, float g, float b, float a
    ) {
        float x1 = cp.getStartX();
        float z1 = cp.getStartZ();
        float x2 = x1 + 16.0f;
        float z2 = z1 + 16.0f;
        float yf = (float) y;
        Matrix4f m = matrices.peek().getPositionMatrix();

        vc.vertex(m, x1, yf, z1).color(r, g, b, a);
        vc.vertex(m, x1, yf, z2).color(r, g, b, a);
        vc.vertex(m, x2, yf, z2).color(r, g, b, a);
        vc.vertex(m, x2, yf, z1).color(r, g, b, a);
    }

    private static void drawFilledBox(
        MatrixStack matrices, BufferBuilder vc, Vec3d c, double h,
        float r, float g, float b, float a
    ) {
        float x1 = (float) (c.x - h), y1 = (float) (c.y - h), z1 = (float) (c.z - h);
        float x2 = (float) (c.x + h), y2 = (float) (c.y + h), z2 = (float) (c.z + h);
        Matrix4f m = matrices.peek().getPositionMatrix();

        // 아래
        vc.vertex(m, x1, y1, z1).color(r, g, b, a);
        vc.vertex(m, x2, y1, z1).color(r, g, b, a);
        vc.vertex(m, x2, y1, z2).color(r, g, b, a);
        vc.vertex(m, x1, y1, z2).color(r, g, b, a);
        // 위
        vc.vertex(m, x1, y2, z1).color(r, g, b, a);
        vc.vertex(m, x1, y2, z2).color(r, g, b, a);
        vc.vertex(m, x2, y2, z2).color(r, g, b, a);
        vc.vertex(m, x2, y2, z1).color(r, g, b, a);
        // 북
        vc.vertex(m, x1, y1, z1).color(r, g, b, a);
        vc.vertex(m, x1, y2, z1).color(r, g, b, a);
        vc.vertex(m, x2, y2, z1).color(r, g, b, a);
        vc.vertex(m, x2, y1, z1).color(r, g, b, a);
        // 남
        vc.vertex(m, x1, y1, z2).color(r, g, b, a);
        vc.vertex(m, x2, y1, z2).color(r, g, b, a);
        vc.vertex(m, x2, y2, z2).color(r, g, b, a);
        vc.vertex(m, x1, y2, z2).color(r, g, b, a);
        // 서
        vc.vertex(m, x1, y1, z1).color(r, g, b, a);
        vc.vertex(m, x1, y1, z2).color(r, g, b, a);
        vc.vertex(m, x1, y2, z2).color(r, g, b, a);
        vc.vertex(m, x1, y2, z1).color(r, g, b, a);
        // 동
        vc.vertex(m, x2, y1, z1).color(r, g, b, a);
        vc.vertex(m, x2, y2, z1).color(r, g, b, a);
        vc.vertex(m, x2, y2, z2).color(r, g, b, a);
        vc.vertex(m, x2, y1, z2).color(r, g, b, a);
    }

    private static void drawBoxOutline(
        MatrixStack matrices, BufferBuilder vc, Vec3d c, double h,
        float r, float g, float b, float a
    ) {
        float x1 = (float) (c.x - h), y1 = (float) (c.y - h), z1 = (float) (c.z - h);
        float x2 = (float) (c.x + h), y2 = (float) (c.y + h), z2 = (float) (c.z + h);

        // 바닥 4선
        drawLine(matrices, vc, x1, y1, z1, x2, y1, z1, r, g, b, a);
        drawLine(matrices, vc, x2, y1, z1, x2, y1, z2, r, g, b, a);
        drawLine(matrices, vc, x2, y1, z2, x1, y1, z2, r, g, b, a);
        drawLine(matrices, vc, x1, y1, z2, x1, y1, z1, r, g, b, a);
        // 천장 4선
        drawLine(matrices, vc, x1, y2, z1, x2, y2, z1, r, g, b, a);
        drawLine(matrices, vc, x2, y2, z1, x2, y2, z2, r, g, b, a);
        drawLine(matrices, vc, x2, y2, z2, x1, y2, z2, r, g, b, a);
        drawLine(matrices, vc, x1, y2, z2, x1, y2, z1, r, g, b, a);
        // 기둥 4선
        drawLine(matrices, vc, x1, y1, z1, x1, y2, z1, r, g, b, a);
        drawLine(matrices, vc, x2, y1, z1, x2, y2, z1, r, g, b, a);
        drawLine(matrices, vc, x2, y1, z2, x2, y2, z2, r, g, b, a);
        drawLine(matrices, vc, x1, y1, z2, x1, y2, z2, r, g, b, a);
    }

    private static void drawTracer(
        MatrixStack matrices, BufferBuilder vc, Vec3d from, Vec3d to,
        float r, float g, float b, float a
    ) {
        drawLine(
            matrices, vc,
            (float) from.x, (float) from.y, (float) from.z,
            (float) to.x, (float) to.y, (float) to.z,
            r, g, b, a
        );
    }

    private static void drawLine(
        MatrixStack matrices, BufferBuilder vc,
        float x1, float y1, float z1,
        float x2, float y2, float z2,
        float r, float g, float b, float a
    ) {
        Matrix4f m = matrices.peek().getPositionMatrix();
        vc.vertex(m, x1, y1, z1).color(r, g, b, a);
        vc.vertex(m, x2, y2, z2).color(r, g, b, a);
    }

    // ===== J 키 설정 화면 =====
    public static class BaseFinderConfigScreen extends Screen {
        private final Screen parent;

        public BaseFinderConfigScreen(Screen parent) {
            super(Text.literal("BaseFinder 설정 (1.21.1)"));
            this.parent = parent;
        }

        @Override
        protected void init() {
            int centerX = this.width / 2;
            int colW = 165;
            int gap = 8;
            int leftX = centerX - colW - (gap / 2);
            int rightX = centerX + (gap / 2);
            int startY = Math.max(28, this.height / 2 - 102);
            int rowH = 22;

            // 왼쪽 열: 색상 감지 토글
            addToggle(leftX, startY, colW, "보라 (상자/셜커)", () -> showPurple, v -> showPurple = v);
            addToggle(leftX, startY + rowH, colW, "초록 (일반 소리)", () -> showGreen, v -> showGreen = v);
            addToggle(leftX, startY + rowH * 2, colW, "노랑 (발소리/상자소리)", () -> showYellow, v -> showYellow = v);
            addToggle(leftX, startY + rowH * 3, colW, "하늘 (자수정)", () -> showBlue, v -> showBlue = v);
            addToggle(leftX, startY + rowH * 4, colW, "주황 (플레이어)", () -> showOrange, v -> showOrange = v);
            addToggle(leftX, startY + rowH * 5, colW, "빨강 (희귀/다이아블록)", () -> showRed, v -> showRed = v);
            addToggle(leftX, startY + rowH * 6, colW, "하양 (레드스톤/갑옷거치대)", () -> showWhite, v -> showWhite = v);

            // 오른쪽 열: 검정색 단일 선택(라디오) 4종 + ESP + 거리 + 관전
            addBlackRadio(rightX, startY, colW, "검정: 고득점 기지", BLACK_MODE_HIGH_SCORE);
            addBlackRadio(rightX, startY + rowH, colW, "검정: 지하 기지 찾기", BLACK_MODE_BEST_BASE);
            addBlackRadio(rightX, startY + rowH * 2, colW, "검정: 죽은 좌표 안내", BLACK_MODE_DEATH_POS);
            addBlackRadio(rightX, startY + rowH * 3, colW, "검정: 구조물 안내", BLACK_MODE_STRUCTURES);

            addToggle(rightX, startY + rowH * 4, colW, "ESP (벽 투시)", () -> showEsp, v -> showEsp = v);

            this.addDrawableChild(ButtonWidget.builder(
                Text.literal("감지 거리: " + detectRadius + " 청크"),
                btn -> {
                    if (detectRadius == 12) detectRadius = 16;
                    else if (detectRadius == 16) detectRadius = 24;
                    else if (detectRadius == 24) detectRadius = 32;
                    else detectRadius = 12;
                    btn.setMessage(Text.literal("감지 거리: " + detectRadius + " 청크"));
                }
            ).dimensions(rightX, startY + rowH * 5, colW, 20).build());

            this.addDrawableChild(ButtonWidget.builder(
                Text.literal(freecamActive ? "§c관전 모드 종료" : "§b관전 모드 시작 (본체 고정)"),
                btn -> {
                    MinecraftClient client = MinecraftClient.getInstance();
                    this.close();
                    if (freecamActive) {
                        stopFreecam(client, true);
                    } else {
                        startFreecam(client);
                    }
                }
            ).dimensions(rightX, startY + rowH * 6, colW, 20).build());

            // 하단: 모드 전체 ON/OFF + 닫기
            addToggle(leftX, startY + rowH * 7 + 6, colW, "모드 전체", () -> modEnabled, v -> modEnabled = v);

            this.addDrawableChild(ButtonWidget.builder(
                Text.literal("닫기"),
                btn -> this.close()
            ).dimensions(rightX, startY + rowH * 7 + 6, colW, 20).build());
        }

        @Override
        public void render(DrawContext context, int mouseX, int mouseY, float delta) {
            super.render(context, mouseX, mouseY, delta);
            context.drawCenteredTextWithShadow(this.textRenderer, this.title, this.width / 2, 12, 0xFFFFFF);
        }

        private void addToggle(int x, int y, int w, String label, BooleanSupplier getter, Consumer<Boolean> setter) {
            this.addDrawableChild(ButtonWidget.builder(
                Text.literal(label + ": " + (getter.getAsBoolean() ? "§aON" : "§cOFF")),
                btn -> {
                    boolean next = !getter.getAsBoolean();
                    setter.accept(next);
                    btn.setMessage(Text.literal(label + ": " + (next ? "§aON" : "§cOFF")));
                }
            ).dimensions(x, y, w, 20).build());
        }

        private void addBlackRadio(int x, int y, int w, String label, int modeId) {
            boolean active = (blackMode == modeId);
            this.addDrawableChild(ButtonWidget.builder(
                Text.literal(label + ": " + (active ? "§aON" : "§7OFF")),
                btn -> {
                    blackMode = (blackMode == modeId) ? BLACK_MODE_OFF : modeId;
                    blackChunks.clear();
                    blackTargets = new ArrayList<>();
                    if (blackMode == BLACK_MODE_HIGH_SCORE) {
                        alertedHighScoreChunks.clear();
                    }
                    this.clearAndInit();
                }
            ).dimensions(x, y, w, 20).build());
        }

        @Override
        public void close() {
            MinecraftClient.getInstance().setScreen(this.parent);
        }
    }
}
