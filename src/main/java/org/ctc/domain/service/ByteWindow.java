package org.ctc.domain.service;

import java.io.ByteArrayOutputStream;

/** Reads big-endian values and bits from a part of an untrusted file and never leaves that part. */
final class ByteWindow {

    private final byte[] data;
    private final int start;
    private final int end;
    private int position;
    private int bit;

    ByteWindow(byte[] data) {
        this(data, 0, data.length);
    }

    private ByteWindow(byte[] data, int start, int end) {
        this.data = data;
        this.start = start;
        this.position = start;
        this.end = end;
    }

    /** The whole length of the window, whatever was read. */
    int size() {
        return end - start;
    }

    int remaining() {
        return end - position;
    }

    boolean isEmpty() {
        return remaining() == 0;
    }

    /** The next bytes as their own window; reading goes on behind them. */
    ByteWindow take(long length) {
        requireRemaining(length);
        var part = new ByteWindow(data, position, position + (int) length);
        position += (int) length;
        return part;
    }

    void skip(long length) {
        requireRemaining(length);
        position += (int) length;
    }

    /** A part by its offset from the start of this window, whatever was read before. */
    ByteWindow at(long offset, long length) {
        if (offset < 0 || length < 0 || offset > size() || length > size() - offset) throw outside();
        return new ByteWindow(data, start + (int) offset, start + (int) (offset + length));
    }

    /** An unsigned value of 0 to 8 bytes; a value above the range of a long is refused. */
    long uint(int bytes) {
        requireRemaining(bytes);
        long value = 0;
        for (int i = 0; i < bytes; i++) value = value << 8 | data[position++] & 0xFF;
        if (value < 0) throw outside();
        return value;
    }

    int uint8() {
        return (int) uint(1);
    }

    int uint16() {
        return (int) uint(2);
    }

    long uint32() {
        return uint(4);
    }

    /** The next bits, at most 32; the byte-wise methods work only behind a full byte. */
    long bits(int count) {
        long value = 0;
        for (int i = 0; i < count; i++) {
            requireRemaining(1);
            value = value << 1 | data[position] >> (7 - bit) & 1;
            if (++bit == 8) {
                bit = 0;
                position++;
            }
        }
        return value;
    }

    boolean flag() {
        return bits(1) == 1;
    }

    void copyTo(ByteArrayOutputStream out) {
        out.write(data, position, remaining());
    }

    private void requireRemaining(long length) {
        if (length < 0 || length > remaining()) throw outside();
    }

    private static UncheckableAvifException outside() {
        return new UncheckableAvifException("a length points outside the file");
    }
}
