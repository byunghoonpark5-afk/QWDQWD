package com.anarchy.basefinder.mixin;

import com.anarchy.basefinder.BaseFinderClient;
import net.minecraft.client.sound.SoundInstance;
import net.minecraft.client.sound.SoundSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 클라이언트에서 재생되는 모든 소리 패킷(피스톤, 상자, 블록, 발소리 등)을 가로채어
 * BaseFinderClient 청크 히트맵으로 전달합니다.
 */
@Mixin(SoundSystem.class)
public class SoundSystemMixin {
    @Inject(method = "play(Lnet/minecraft/client/sound/SoundInstance;)V", at = @At("HEAD"))
    private void basefinder$onPlaySound(SoundInstance sound, CallbackInfo ci) {
        if (sound == null || sound.getId() == null) return;
        BaseFinderClient.onSoundPlayed(
                sound.getId().getPath(),
                sound.getX(),
                sound.getY(),
                sound.getZ()
        );
    }
}
