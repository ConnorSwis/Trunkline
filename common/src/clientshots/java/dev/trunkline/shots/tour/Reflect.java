package dev.trunkline.shots.tour;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** The screens keep their state to themselves; the tour reaches it by name. Development only. */
public final class Reflect {
    private Reflect() {
    }

    private static Field field(Class<?> type, String name) {
        for (var c = type; c != null; c = c.getSuperclass()) {
            try {
                var out = c.getDeclaredField(name);
                out.setAccessible(true);
                return out;
            } catch (NoSuchFieldException ignored) {
                // Look further up.
            }
        }
        return null;
    }

    static boolean has(Object target, String name) {
        return field(target.getClass(), name) != null;
    }

    @SuppressWarnings("unchecked")
    static <T> T get(Object target, String name) {
        try {
            var field = field(target.getClass(), name);
            if (field == null) throw new IllegalStateException(target.getClass().getName() + "." + name);
            return (T) field.get(target);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The field of this name and kind, whichever class of the object has it; null when none has. */
    static <T> T part(Object target, String name, Class<T> kind) {
        for (var c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                var field = c.getDeclaredField(name);
                if (!kind.isAssignableFrom(field.getType())) continue;
                field.setAccessible(true);
                return kind.cast(field.get(target));
            } catch (NoSuchFieldException ignored) {
                // Look further up.
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        return null;
    }

    public static void set(Object target, String name, Object value) {
        try {
            field(target.getClass(), name).set(target, value);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    static <T> T statics(String type, String name) {
        try {
            var field = field(Class.forName(type), name);
            return (T) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static void setStatic(String type, String name, Object value) {
        try {
            field(Class.forName(type), name).set(null, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The first method of this name which takes this many arguments. */
    @SuppressWarnings("unchecked")
    public static <T> T call(Object target, String name, Object... args) {
        Class<?> type = target instanceof Class<?> c ? c : target.getClass();
        for (var c = type; c != null; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if (!method.getName().equals(name) || method.getParameterCount() != args.length || method.isBridge()) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                    return (T) method.invoke(target instanceof Class<?> ? null : target, args);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(name, e);
                }
            }
        }
        throw new IllegalStateException("no method " + type.getName() + "." + name);
    }

    @SuppressWarnings("unchecked")
    static <T> T make(String type, Object... args) {
        try {
            for (var constructor : Class.forName(type).getDeclaredConstructors()) {
                if (constructor.getParameterCount() != args.length) continue;
                constructor.setAccessible(true);
                return (T) constructor.newInstance(args);
            }
            throw new IllegalStateException("no constructor " + type);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(type, e);
        }
    }
}
