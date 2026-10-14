package com.tyl.xiangqi.ndxq.core;

import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** QY V1: Zstandard + bincode 2 Serde fixed-int little endian. No QYL container support. */
public final class QyManualCodec {
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    // Large opening manuals contain tens of thousands of variation nodes, not just mainline plies.
    public static final int MAX_NODES = 100000;
    public static final int MAX_DEPTH = 2048;
    public static final int MAX_BRANCH_DEPTH = 64;

    public static final class Node {
        public int from, to, parent = -1;
        public final List<Integer> children = new ArrayList<>();
        public String comment;
        Move move() { return new Move(from / 9, from % 9, to / 9, to % 9); }
    }

    public static final class Document {
        public String title = "节点象棋棋谱", startFen;
        public final List<Node> nodes = new ArrayList<>();
        // Wire order: players, teams, times, event/site, round/table/referee/time control,
        // recorder/author/ECCO. Null is None, empty is Some("").
        public final String[] tags = new String[15];
        public int result, position;
        public long date; // Raw unsigned 64-bit bits, never interpreted as an epoch.
        public Integer typeTag, ecco;
    }

    private QyManualCodec() {}

    public static boolean looksLikeQy(byte[] data) {
        if (data == null || data.length < 4) return false;
        boolean frame = (data[0] & 255) == 0x28 && (data[1] & 255) == 0xb5
                && (data[2] & 255) == 0x2f && (data[3] & 255) == 0xfd;
        boolean skippable = (data[0] & 0xf0) == 0x50 && (data[1] & 255) == 0x2a
                && (data[2] & 255) == 0x4d && (data[3] & 255) == 0x18;
        return frame || skippable;
    }

    public static Document decode(byte[] compressed) {
        if (!looksLikeQy(compressed)) throw error("不是有效的 QY Zstandard 文件");
        if (compressed.length > MAX_BYTES) throw error("压缩文件超过 16 MiB");
        try (ZstdInputStream in = new ZstdInputStream(new ByteArrayInputStream(compressed))) {
            in.setLongMax(24); // Bound native decoder window as well as Java output.
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (out.size() > MAX_BYTES - n) throw error("解压内容超过 16 MiB");
                out.write(buffer, 0, n);
            }
            return decodeRaw(out.toByteArray());
        } catch (IOException | LinkageError e) {
            throw new IllegalArgumentException("QY 解压失败：" + e.getMessage(), e);
        }
    }

    static Document decodeRaw(byte[] raw) {
        Reader r = new Reader(raw);
        int version = (int) r.number(2);
        if (version != 1) throw error("暂不支持 QY 版本 " + version);
        Document d = new Document();
        d.title = r.text();
        d.startFen = r.optionalText();
        int count = r.count(MAX_NODES, "节点数量");
        if (count == 0 || count > r.remaining() / 15) throw error("节点数量无效");
        int edges = 0;
        for (int i = 0; i < count; i++) {
            Node node = new Node();
            node.from = (int) r.number(1); node.to = (int) r.number(1);
            node.parent = (int) r.number(4);
            int children = r.count(count - 1, "节点 " + i + " 的子节点数量");
            edges += children;
            if (edges > count - 1 || children > r.remaining() / 4) throw error("子节点数量无效");
            for (int j = 0; j < children; j++) node.children.add((int) r.number(4));
            node.comment = r.optionalText();
            d.nodes.add(node);
        }
        for (int i = 0; i < 4; i++) d.tags[i] = r.optionalText();
        d.result = (int) r.number(1);
        for (int i = 4; i < 8; i++) d.tags[i] = r.optionalText();
        d.date = r.number(8);
        for (int i = 8; i < 15; i++) d.tags[i] = r.optionalText();
        d.typeTag = r.option() ? (int) r.number(1) : null;
        d.ecco = r.option() ? (int) r.number(2) : null;
        d.position = (int) r.number(1);
        if (r.remaining() != 0) throw error("存在多余的尾随数据");
        validate(d);
        return d;
    }

    public static byte[] encode(Document d) {
        byte[] raw = encodeRaw(d);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ZstdOutputStream zstd = new ZstdOutputStream(out, 3)) { zstd.write(raw); }
            byte[] compressed = out.toByteArray();
            if (compressed.length > MAX_BYTES) throw error("压缩文件超过 16 MiB");
            return compressed;
        } catch (IOException | LinkageError e) {
            throw new IllegalArgumentException("QY 压缩失败：" + e.getMessage(), e);
        }
    }

    static byte[] encodeRaw(Document d) {
        validate(d);
        Writer w = new Writer();
        w.number(1, 2); w.text(d.title); w.optionalText(d.startFen);
        w.number(d.nodes.size(), 8);
        for (Node n : d.nodes) {
            w.number(n.from, 1); w.number(n.to, 1); w.number(n.parent, 4);
            w.number(n.children.size(), 8);
            for (int c : n.children) w.number(c, 4);
            w.optionalText(n.comment);
        }
        for (int i = 0; i < 4; i++) w.optionalText(d.tags[i]);
        w.number(d.result, 1);
        for (int i = 4; i < 8; i++) w.optionalText(d.tags[i]);
        w.number(d.date, 8);
        for (int i = 8; i < 15; i++) w.optionalText(d.tags[i]);
        w.number(d.typeTag == null ? 0 : 1, 1);
        if (d.typeTag != null) w.number(d.typeTag, 1);
        w.number(d.ecco == null ? 0 : 1, 1);
        if (d.ecco != null) w.number(d.ecco, 2);
        w.number(d.position, 1);
        return w.out.toByteArray();
    }

    /** Validate structure and every branch before the caller replaces its current session. */
    public static void validate(Document d) {
        if (d.nodes.isEmpty() || d.nodes.size() > MAX_NODES) throw error("节点数量超限或为空");
        if (d.result < 0 || d.result > 255 || d.position < 0 || d.position > 255
                || (d.typeTag != null && (d.typeTag < 0 || d.typeTag > 255))
                || (d.ecco != null && (d.ecco < 0 || d.ecco > 65535))) throw error("元数据越界");
        Node root = d.nodes.get(0);
        if (root.parent != -1 || root.from != 0 || root.to != 0) throw error("根节点无效");
        String fen = normalizedFen(d.startFen);
        boolean[] seen = new boolean[d.nodes.size()];
        ArrayDeque<Visit> stack = new ArrayDeque<>();
        stack.push(new Visit(0, 0, 0, XiangqiRules.fromFen(fen), XiangqiRules.redToMoveFromFen(fen)));
        int visited = 0;
        while (!stack.isEmpty()) {
            Visit v = stack.peek();
            Node n = d.nodes.get(v.index);
            if (!v.entered) {
                if (seen[v.index]) throw error("树存在循环或重复子节点");
                seen[v.index] = true; visited++; v.entered = true;
                if (v.depth > MAX_DEPTH || v.branches > MAX_BRANCH_DEPTH) throw error("棋谱深度超过支持上限");
                if (v.index != 0) {
                    if (n.from < 0 || n.from >= 90 || n.to < 0 || n.to >= 90) throw error("着法坐标越界");
                    Move m = n.move();
                    char piece = v.board[m.fromRow][m.fromCol];
                    if (!XiangqiRules.isPiece(piece) || XiangqiRules.isRed(piece) != v.red
                            || !XiangqiRules.isLegalMove(v.board, m)) throw error("节点 " + v.index + " 着法非法：" + m.toEngineStep());
                    v.board[m.toRow][m.toCol] = piece; v.board[m.fromRow][m.fromCol] = ' ';
                }
            }
            // Schedule one child at a time: board snapshots scale with depth, not tree width.
            if (v.nextChild < n.children.size()) {
                int i = v.nextChild++;
                int c = n.children.get(i);
                if (c <= 0 || c >= d.nodes.size() || d.nodes.get(c).parent != v.index) throw error("父子节点关系无效");
                stack.push(new Visit(c, v.depth + 1, v.branches + (i > 0 ? 1 : 0),
                        XiangqiRules.copyBoard(v.board), v.index == 0 ? v.red : !v.red));
            } else {
                stack.pop();
            }
        }
        if (visited != d.nodes.size()) throw error("存在不可达节点");
    }

    public static String normalizedFen(String fen) {
        if (fen == null) return XiangqiRules.START_FEN;
        String[] parts = fen.trim().split("\\s+");
        if (parts.length < 2 || !(parts[1].equals("w") || parts[1].equals("r") || parts[1].equals("b"))
                || !parts[0].matches("[rnbakcpRNBAKCP1-9/]+")) throw error("起始 FEN 无效");
        XiangqiRules.fromFen(fen);
        parts[1] = parts[1].equals("r") ? "w" : parts[1];
        return parts[0] + " " + parts[1] + " - - 0 1";
    }

    private static final class Visit {
        final int index, depth, branches;
        final char[][] board;
        final boolean red;
        int nextChild;
        boolean entered;
        Visit(int i, int d, int b, char[][] p, boolean r) { index=i; depth=d; branches=b; board=p; red=r; }
    }

    private static final class Reader {
        final byte[] data;
        int pos;
        Reader(byte[] bytes) {
            if (bytes.length > MAX_BYTES) throw error("内容超过 16 MiB");
            data = bytes;
        }
        int remaining() { return data.length - pos; }
        long number(int size) {
            if (remaining() < size) throw error("文件被截断");
            long value = 0;
            for (int i = 0; i < size; i++) value |= (long) (data[pos++] & 255) << (i * 8);
            return value;
        }
        int count(int max, String field) {
            int offset = pos;
            long n = number(8);
            if (n < 0 || n > max) {
                String actual = n >= 0 ? Long.toString(n)
                        : java.math.BigInteger.valueOf(n & Long.MAX_VALUE).setBit(63).toString();
                throw error(field + " " + actual + " 超过支持上限 " + max + "（解压偏移 " + offset + "）");
            }
            return (int) n;
        }
        boolean option() {
            int tag = (int) number(1);
            if (tag > 1) throw error("Option 标签无效");
            return tag == 1;
        }
        String optionalText() { return option() ? text() : null; }
        String text() {
            int n = count(MAX_BYTES, "字符串字节数");
            if (n > remaining()) throw error("字符串被截断");
            try {
                String s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data, pos, n)).toString();
                pos += n;
                return s;
            } catch (CharacterCodingException e) { throw error("UTF-8 文本无效"); }
        }
    }

    private static final class Writer {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        void reserve(int n) { if (n > MAX_BYTES - out.size()) throw error("内容超过 16 MiB"); }
        void number(long value, int size) {
            reserve(size);
            for (int i = 0; i < size; i++) out.write((int) (value >>> (i * 8)) & 255);
        }
        void optionalText(String s) { number(s == null ? 0 : 1, 1); if (s != null) text(s); }
        void text(String s) {
            if (s == null) throw error("必填字符串为空");
            if (s.length() > MAX_BYTES) throw error("字符串超限");
            try {
                ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(s));
                int length = encoded.remaining();
                number(length, 8); reserve(length);
                while (encoded.hasRemaining()) out.write(encoded.get() & 255);
            } catch (CharacterCodingException e) { throw error("无法编码无效的 Unicode 文本"); }
        }
    }

    private static IllegalArgumentException error(String message) {
        return new IllegalArgumentException("QY：" + message);
    }
}
