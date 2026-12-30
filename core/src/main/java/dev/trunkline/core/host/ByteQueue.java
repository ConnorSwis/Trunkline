package dev.trunkline.core.host;

/** A bounded FIFO of bytes. Its array grows as it is used: most connections never fill their window. */
final class ByteQueue {
    private static final int INITIAL = 512;

    private final int capacity;
    private byte[] buffer;
    private int head;
    private int size;

    ByteQueue(int capacity) {
        this.capacity = capacity;
        buffer = new byte[Math.min(capacity, INITIAL)];
    }

    /** The bytes of memory in use. */
    int allocated() {
        return buffer.length;
    }

    int size() {
        return size;
    }

    int free() {
        return capacity - size;
    }

    private void reserve(int needed) {
        if (needed <= buffer.length) return;
        int length = buffer.length;
        while (length < needed) length = (int) Math.min(capacity, length * 2L);
        var grown = new byte[length];
        System.arraycopy(peek(0, size), 0, grown, 0, size);
        buffer = grown;
        head = 0;
    }

    int write(byte[] data, int offset, int length) {
        int n = Math.min(length, free());
        if (n <= 0) return 0;
        reserve(size + n);
        int tail = (head + size) % buffer.length;
        int first = Math.min(n, buffer.length - tail);
        System.arraycopy(data, offset, buffer, tail, first);
        System.arraycopy(data, offset + first, buffer, 0, n - first);
        size += n;
        return n;
    }

    byte[] peek(int offset, int length) {
        var out = new byte[Math.max(0, Math.min(length, size - offset))];
        int from = (head + offset) % buffer.length;
        int first = Math.min(out.length, buffer.length - from);
        System.arraycopy(buffer, from, out, 0, first);
        System.arraycopy(buffer, 0, out, first, out.length - first);
        return out;
    }

    void discard(int count) {
        int n = Math.min(count, size);
        head = (head + n) % buffer.length;
        size -= n;
    }

    byte[] read(int max) {
        var out = peek(0, max);
        discard(out.length);
        return out;
    }
}
