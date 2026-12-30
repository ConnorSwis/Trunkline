package dev.trunkline.mod.gui.screen;

import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import java.lang.reflect.Constructor;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/**
 * The packet form of the screen records: components in order, with a limit on every string and list, so that
 * a record cannot be extended without its packet following. Supports booleans, ints, longs, strings, enums,
 * block positions, lists, records and sealed interfaces of records.
 */
public final class RecordCodec {
    private final int maxString;
    private final int maxList;

    private RecordCodec(int maxString, int maxList) {
        this.maxString = maxString;
        this.maxList = maxList;
    }

    public static <T> StreamCodec<FriendlyByteBuf, T> of(Class<T> type, int maxString, int maxList) {
        var codec = new RecordCodec(maxString, maxList);
        return StreamCodec.of((buf, value) -> codec.write(buf, type, value),
                buf -> type.cast(codec.read(buf, type)));
    }

    private void write(FriendlyByteBuf buf, Type type, Object value) {
        if (type instanceof ParameterizedType list) {
            var items = (List<?>) value;
            if (items.size() > maxList) throw new EncoderException("list too long");
            buf.writeVarInt(items.size());
            for (var item : items) write(buf, list.getActualTypeArguments()[0], item);
            return;
        }
        var c = (Class<?>) type;
        if (c == boolean.class) buf.writeBoolean((Boolean) value);
        else if (c == int.class) buf.writeVarInt((Integer) value);
        else if (c == long.class) buf.writeVarLong((Long) value);
        else if (c == String.class) buf.writeUtf((String) value, maxString);
        else if (c == BlockPos.class) buf.writeBlockPos((BlockPos) value);
        else if (c.isEnum()) buf.writeVarInt(((Enum<?>) value).ordinal());
        else if (c.isSealed() && c.isInterface()) {
            int index = Arrays.asList(c.getPermittedSubclasses()).indexOf(value.getClass());
            buf.writeVarInt(index);
            write(buf, value.getClass(), value);
        } else if (c.isRecord()) {
            for (var component : c.getRecordComponents()) {
                write(buf, component.getGenericType(), get(component, value));
            }
        } else {
            throw new EncoderException("unsupported type " + c);
        }
    }

    private Object read(FriendlyByteBuf buf, Type type) {
        if (type instanceof ParameterizedType list) {
            int count = buf.readVarInt();
            if (count < 0 || count > maxList) throw new DecoderException("list too long");
            var items = new ArrayList<>(count);
            for (int i = 0; i < count; i++) items.add(read(buf, list.getActualTypeArguments()[0]));
            return List.copyOf(items);
        }
        var c = (Class<?>) type;
        if (c == boolean.class) return buf.readBoolean();
        if (c == int.class) return buf.readVarInt();
        if (c == long.class) return buf.readVarLong();
        if (c == String.class) return buf.readUtf(maxString);
        if (c == BlockPos.class) return buf.readBlockPos();
        if (c.isEnum()) return pick(c.getEnumConstants(), buf.readVarInt());
        if (c.isSealed() && c.isInterface()) return read(buf, pick(c.getPermittedSubclasses(), buf.readVarInt()));
        if (!c.isRecord()) throw new DecoderException("unsupported type " + c);
        var components = c.getRecordComponents();
        var types = new Class<?>[components.length];
        var values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            types[i] = components[i].getType();
            values[i] = read(buf, components[i].getGenericType());
        }
        try {
            Constructor<?> constructor = c.getDeclaredConstructor(types);
            constructor.setAccessible(true);
            return constructor.newInstance(values);
        } catch (ReflectiveOperationException e) {
            throw new DecoderException(e);
        }
    }

    private static <T> T pick(T[] values, int index) {
        if (index < 0 || index >= values.length) throw new DecoderException("no such value");
        return values[index];
    }

    private static Object get(RecordComponent component, Object record) {
        try {
            var accessor = component.getAccessor();
            accessor.setAccessible(true);
            return accessor.invoke(record);
        } catch (ReflectiveOperationException e) {
            throw new EncoderException(e);
        }
    }
}
