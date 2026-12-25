package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.LmpMc;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Rect;
import org.lwjgl.system.MemoryStack;

/** Tiles the demo client windows side by side when launched with -Dlmp.demo.side=0|1. */
public final class DemoWindowPlacement
{
    private DemoWindowPlacement() { }

    public static void register()
    {
        int side = Integer.getInteger("lmp.demo.side", -1);
        if (side != 0 && side != 1) return;
        ClientLifecycleEvents.CLIENT_STARTED.register(mc ->
                                                      {
                                                          var window = mc.getWindow();
                                                          try (var stack = MemoryStack.stackPush())
                                                          {
                                                              var area = SDL_Rect.malloc(stack);
                                                              if (!SDLVideo.SDL_GetDisplayUsableBounds(
                                                                      SDLVideo.SDL_GetPrimaryDisplay(),
                                                                      area
                                                              ))
                                                              {
                                                                  LmpMc.LOGGER.warn(
                                                                          "Demo window placement unavailable: no usable display bounds");
                                                                  return;
                                                              }
                                                              int gap = 8;
                                                              int width = (area.w() - 3 * gap) / 2;
                                                              int height = area.h() - 2 * gap - 36;
                                                              window.setWindowed(width, height);
                                                              int x = area.x() + gap + side * (width + gap);
                                                              int y = area.y() + gap + 36;
                                                              if (!SDLVideo.SDL_SetWindowPosition(
                                                                      window.handle(),
                                                                      x,
                                                                      y
                                                              ))
                                                              {
                                                                  LmpMc.LOGGER.warn(
                                                                          "Desktop declined demo window placement");
                                                                  return;
                                                              }
                                                              LmpMc.LOGGER.info(
                                                                      "Demo window placed side {} at {},{} ({}x{})",
                                                                      side,
                                                                      x,
                                                                      y,
                                                                      width,
                                                                      height
                                                              );
                                                          }
                                                      });
    }
}
