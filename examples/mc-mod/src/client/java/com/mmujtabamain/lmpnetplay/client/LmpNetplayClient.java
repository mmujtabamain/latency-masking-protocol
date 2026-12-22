package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.config.ClientConfig;
import me.fzzyhmstrs.fzzy_config.api.ConfigApiJava;
import me.fzzyhmstrs.fzzy_config.api.RegisterType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Rect;
import org.lwjgl.system.MemoryStack;

public class LmpNetplayClient implements ClientModInitializer
{
    @Override
    public void onInitializeClient()
    {
        LmpNetplay.LOGGER.info("LMP Netplay client initializing");
        if (Boolean.getBoolean("lmp.selftest")) SelfTest.run(); // tools-client-check.sh: never returns
        ClientSide.config = ConfigApiJava.registerAndLoadConfig(ClientConfig::new, RegisterType.CLIENT);
        ClientSide.init();
        Overlay.init();
        ClientConfigCommand.register();

        int side = Integer.getInteger("lmp.demo.side", -1);
        if (side == 0 || side == 1) {
            ClientLifecycleEvents.CLIENT_STARTED.register(mc -> {
                var window = mc.getWindow();
                try (var stack = MemoryStack.stackPush()) {
                    var area = SDL_Rect.malloc(stack);
                    if (!SDLVideo.SDL_GetDisplayUsableBounds(SDLVideo.SDL_GetPrimaryDisplay(), area)) return;
                    int gap = 8;
                    int width = (area.w() - 3 * gap) / 2;
                    int height = area.h() - 2 * gap - 36;
                    window.setWindowed(width, height);
                    if (!SDLVideo.SDL_SetWindowPosition(window.handle(),
                            area.x() + gap + side * (width + gap), area.y() + gap + 36)) {
                        LmpNetplay.LOGGER.warn("Desktop declined demo window placement");
                    }
                }
            });
        }
    }
}
