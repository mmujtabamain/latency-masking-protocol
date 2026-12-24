package com.mmujtabamain.lmpmc.client.config;

import com.mmujtabamain.lmpmc.client.ClientConfigAccess;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.loader.api.FabricLoader;

@Environment(EnvType.CLIENT)
public class ModMenuIntegration implements ModMenuApi
{
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory()
    {
        return parent -> {
            if (!FabricLoader.getInstance().isModLoaded("cloth-config")) return parent;
            return ClientConfigAccess.createConfigScreen(parent);
        };
    }
}
