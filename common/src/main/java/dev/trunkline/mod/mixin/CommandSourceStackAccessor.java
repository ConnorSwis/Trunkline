package dev.trunkline.mod.mixin;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Who actually issued a command. {@code /execute as} changes the entity of a command but not this, so it tells
 * a player's own command from one run on their behalf.
 */
@Mixin(CommandSourceStack.class)
public interface CommandSourceStackAccessor {
    @Accessor("source")
    CommandSource trunkline$source();
}
