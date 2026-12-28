package dev.svclan.core;

import java.io.*;
import java.nio.charset.StandardCharsets;

/** Payloads carried inside a frame. All decoding is bounds checked: input comes from the network. */
public sealed interface Packet {
    int MAX_STRING = 96;
    int MAX_OPUS = 1100;
    /** A group-sealed frame carries a nonce and tag on top of the Opus data. */
    int MAX_PAYLOAD = MAX_OPUS + 28;

    record Beacon(String name, GroupInfo group) implements Packet {}
    record Ping(long token, long sentNanos, String name, GroupInfo group) implements Packet {}
    record Pong(long token, long sentNanos, long targetPeerId) implements Packet {}
    record Audio(long sequence, boolean whisper, String dimension, Vec position, long groupId, boolean sealed,
                 byte[] opus) implements Packet {
        public Audio(long sequence, boolean whisper, String dimension, Vec position, byte[] opus) {
            this(sequence, whisper, dimension, position, 0, false, opus);
        }
    }
    record Bye() implements Packet {}

    default byte type() {
        return switch (this) {
            case Beacon b -> 1;
            case Ping p -> 2;
            case Pong p -> 3;
            case Audio a -> 4;
            case Bye b -> 5;
        };
    }

    default byte[] encodeBody() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            switch (this) {
                case Beacon b -> {
                    writeString(out, b.name());
                    writeGroup(out, b.group());
                }
                case Ping p -> {
                    out.writeLong(p.token());
                    out.writeLong(p.sentNanos());
                    writeString(out, p.name());
                    writeGroup(out, p.group());
                }
                case Pong p -> {
                    out.writeLong(p.token());
                    out.writeLong(p.sentNanos());
                    out.writeLong(p.targetPeerId());
                }
                case Audio a -> {
                    if (a.opus().length > MAX_PAYLOAD) throw new IllegalArgumentException("Opus frame too large");
                    out.writeLong(a.sequence());
                    out.writeByte((a.whisper() ? 1 : 0) | (a.position() != null ? 2 : 0)
                            | (a.groupId() != 0 ? 4 : 0) | (a.sealed() ? 8 : 0));
                    if (a.groupId() != 0) out.writeLong(a.groupId());
                    if (a.position() != null) {
                        writeString(out, a.dimension());
                        out.writeDouble(a.position().x());
                        out.writeDouble(a.position().y());
                        out.writeDouble(a.position().z());
                    }
                    out.writeShort(a.opus().length);
                    out.write(a.opus());
                }
                case Bye b -> {}
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    static Packet decodeBody(byte type, byte[] body) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        Packet packet = switch (type) {
            case 1 -> new Beacon(readString(in), readGroup(in));
            case 2 -> new Ping(in.readLong(), in.readLong(), readString(in), readGroup(in));
            case 3 -> new Pong(in.readLong(), in.readLong(), in.readLong());
            case 4 -> {
                long sequence = in.readLong();
                int flags = in.readUnsignedByte();
                long groupId = (flags & 4) != 0 ? in.readLong() : 0;
                String dimension = null;
                Vec position = null;
                if ((flags & 2) != 0) {
                    dimension = readString(in);
                    position = new Vec(in.readDouble(), in.readDouble(), in.readDouble());
                    if (!position.isFinite()) throw new IOException("Non-finite position");
                }
                int length = in.readUnsignedShort();
                if (length > MAX_PAYLOAD) throw new IOException("Opus frame too large");
                byte[] opus = new byte[length];
                in.readFully(opus);
                yield new Audio(sequence, (flags & 1) != 0, dimension, position, groupId, (flags & 8) != 0, opus);
            }
            case 5 -> new Bye();
            default -> throw new IOException("Unknown packet type " + type);
        };
        if (in.read() != -1) throw new IOException("Trailing bytes");
        return packet;
    }

    private static void writeGroup(DataOutputStream out, GroupInfo group) throws IOException {
        out.writeBoolean(group != null);
        if (group == null) return;
        out.writeLong(group.id());
        writeString(out, group.name());
        out.writeByte(group.type().ordinal());
        out.writeBoolean(group.locked());
    }

    private static GroupInfo readGroup(DataInputStream in) throws IOException {
        if (!in.readBoolean()) return null;
        long id = in.readLong();
        String name = GroupInfo.cleanName(readString(in));
        int type = in.readUnsignedByte();
        if (type >= GroupInfo.Type.values().length) throw new IOException("Unknown group type");
        return new GroupInfo(id, name, GroupInfo.Type.values()[type], in.readBoolean());
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        String s = value == null ? "" : value;
        byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
        while (utf8.length > MAX_STRING) {
            s = s.substring(0, s.length() - 1);
            utf8 = s.getBytes(StandardCharsets.UTF_8);
        }
        out.writeByte(utf8.length);
        out.write(utf8);
    }

    private static String readString(DataInputStream in) throws IOException {
        int length = in.readUnsignedByte();
        if (length > MAX_STRING) throw new IOException("String too long");
        byte[] utf8 = new byte[length];
        in.readFully(utf8);
        return new String(utf8, StandardCharsets.UTF_8);
    }
}
