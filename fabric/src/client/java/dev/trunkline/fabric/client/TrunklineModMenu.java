package dev.trunkline.fabric.client;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import dev.trunkline.client.config.ConfigScreen;

/** The Config button in Mod Menu's list. Only Mod Menu loads this class: the mod starts without it. */
public final class TrunklineModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return ConfigScreen::new;
    }
}
