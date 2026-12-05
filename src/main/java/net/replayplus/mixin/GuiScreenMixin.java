package net.replayplus.mixin;

import net.minecraft.unmapped.C_63482794; // ClickEvent
import net.minecraft.unmapped.C_50927867; // ChatStyle
import net.minecraft.unmapped.C_85740840; // GuiScreen
import net.minecraft.unmapped.C_95231345; // IChatComponent
import net.replayplus.ReplayPlusMod;
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Locale;

@Mixin(C_85740840.class)
public abstract class GuiScreenMixin {
    @Inject(method = "m_20129793(Lnet/minecraft/unmapped/C_95231345;)Z", at = @At("HEAD"), cancellable = true)
    private void replayplus$onChatComponentClick(C_95231345 component, CallbackInfoReturnable<Boolean> cir) {
        if (ReplayPlayer.isPlayingReplay()) {
            // Prevent recorded/shared replay chat messages from opening external URLs, local files, or running commands
            cir.setReturnValue(true);
            return;
        }
        if (component == null) return;
        C_50927867 style = component.m_07293437();
        C_63482794 click = style != null ? style.m_71913557() : null;
        if (click == null || click.m_59751245() == null) return;
        String val = click.m_59751245().trim();
        String lower = val.toLowerCase(Locale.ROOT);
        if (lower.equals("/rpf") || lower.startsWith("/rpf ")
                || lower.equals("/replayf") || lower.startsWith("/replayf ")
                || lower.equals("/rf") || lower.startsWith("/rf ")
                || lower.equals("/rp") || lower.startsWith("/rp ")
                || lower.equals("/replayplus") || lower.startsWith("/replayplus ")) {
            ReplayPlusMod.handleCommand(val);
            cir.setReturnValue(true);
        }
    }
}
