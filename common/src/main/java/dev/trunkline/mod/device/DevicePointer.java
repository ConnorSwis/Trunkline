package dev.trunkline.mod.device;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * The item component {@code trunkline:device}: a pointer to a record of the {@link DeviceVault}, and no more.
 * Settings, keys, passwords, pages and grants never go into it. {@code label} is what the owner calls the device,
 * {@code contents} whether there are things inside, {@code faxes} how many faxes are stored.
 */
public record DevicePointer(UUID id, int gen, String label, boolean contents, int faxes, String tier) {
    public static final int MAX_LABEL = 32;

    public static final Codec<DevicePointer> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(DevicePointer::id),
            Codec.INT.fieldOf("gen").forGetter(DevicePointer::gen),
            Codec.string(0, MAX_LABEL).optionalFieldOf("label", "").forGetter(DevicePointer::label),
            Codec.BOOL.optionalFieldOf("contents", false).forGetter(DevicePointer::contents),
            Codec.INT.optionalFieldOf("faxes", 0).forGetter(DevicePointer::faxes),
            Codec.string(0, 16).optionalFieldOf("tier", "").forGetter(DevicePointer::tier)
    ).apply(instance, DevicePointer::new));

    public static final StreamCodec<ByteBuf, DevicePointer> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, DevicePointer::id,
            ByteBufCodecs.VAR_INT, DevicePointer::gen,
            ByteBufCodecs.stringUtf8(MAX_LABEL), DevicePointer::label,
            ByteBufCodecs.BOOL, DevicePointer::contents,
            ByteBufCodecs.VAR_INT, DevicePointer::faxes,
            ByteBufCodecs.stringUtf8(16), DevicePointer::tier,
            DevicePointer::new);

    public static final DataComponentType<DevicePointer> TYPE = DataComponentType.<DevicePointer>builder()
            .persistent(CODEC).networkSynchronized(STREAM_CODEC).build();

    public DevicePointer {
        if (label.length() > MAX_LABEL) label = label.substring(0, MAX_LABEL);
    }

    public DevicePointer(UUID id, int gen, String label, boolean contents, int faxes) {
        this(id, gen, label, contents, faxes, "");
    }

    /** A device without stored faxes. */
    public DevicePointer(UUID id, int gen, String label, boolean contents) {
        this(id, gen, label, contents, 0);
    }

    /** The first eight characters of the id, for tooltips and commands. */
    public String shortId() {
        return id.toString().substring(0, 8);
    }
}
