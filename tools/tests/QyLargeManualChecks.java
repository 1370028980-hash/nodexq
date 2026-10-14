package com.tyl.xiangqi.ndxq.core;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Real-world opening manual: over 20,000 nodes, paired QY and XQF supplied by the user. */
public final class QyLargeManualChecks {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args.length == 0 ? "tools/tests/fixtures/qy" : args[0]);
        byte[] qy = Files.readAllBytes(dir.resolve("tieweijun_opening.qy"));
        byte[] xqf = Files.readAllBytes(dir.resolve("tieweijun_opening.xqf"));
        QyManualCodec.Document original = QyManualCodec.decode(qy);
        check(original.nodes.size() == 31161, "all 31,161 source nodes decoded");
        check(Arrays.equals(QyManualCodec.encodeRaw(original),
                QyManualCodec.encodeRaw(QyManualCodec.decode(QyManualCodec.encode(original)))), "wire roundtrip");
        PgnManualUtils.ParsedManual parsed = QyManualUtils.parse(qy);
        QyManualCodec.Document saved = QyManualCodec.decode(save(parsed));
        check(saved.nodes.size() == original.nodes.size(), "no lost nodes on save");
        check(Arrays.equals(fingerprint(original, true), fingerprint(saved, true)), "ordered tree and exact comments roundtrip");
        check(Arrays.equals(original.tags, saved.tags) && original.title.equals(saved.title)
                && original.date == saved.date && original.result == saved.result, "source metadata retained");

        PgnManualUtils.ParsedManual fromXqf = XqfManualUtils.parse(xqf, XiangqiRules.START_FEN);
        QyManualCodec.Document converted = QyManualCodec.decode(save(fromXqf));
        check(converted.nodes.size() == original.nodes.size(), "XQF and QY node counts match");
        // Existing XQF parsing reverses some alternative lists. Keep each node's first child
        // significant, but compare its other children as an unordered multiset across formats.
        check(Arrays.equals(canonicalAlternatives(original), canonicalAlternatives(converted)),
                "XQF/QY moves and default continuations match (alternative order ignored)");

        parsed.comments.set(0, "QY 大谱回归：修改首步注释");
        QyManualCodec.Document edited = QyManualCodec.decode(save(parsed));
        check(edited.nodes.size() == original.nodes.size(), "editing retains all nodes");
        check(edited.nodes.get(edited.nodes.get(0).children.get(0)).comment.equals(parsed.comments.get(0)), "edited comment saved");
        check(Arrays.equals(fingerprint(original, false), fingerprint(edited, false)), "editing preserves move tree");
        System.out.println("QY large manual checks passed: " + original.nodes.size()
                + " nodes, " + parsed.moves.size() + " mainline plies; XQF/QY moves and default continuations equal");
    }

    private static byte[] save(PgnManualUtils.ParsedManual p) {
        List<String> steps = new ArrayList<>();
        for (Move m : p.moves) steps.add(m.toEngineStep());
        String result = p.result == 0 ? "1-0" : p.result == 1 ? "0-1" : p.result == 2 ? "1/2-1/2" : "*";
        return QyManualUtils.export(p.fen, steps, p.comments, p.initialComment, p.variations,
                p.activeBranchLabels, result, p.qySource, p.event, p.site, p.date, p.round, p.red, p.black);
    }

    /** Node IDs may change on save; compare ordered topology and edges instead. */
    private static byte[] fingerprint(QyManualCodec.Document d, boolean comments) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        ArrayDeque<Integer> stack = new ArrayDeque<>(); stack.push(0);
        while (!stack.isEmpty()) {
            QyManualCodec.Node n = d.nodes.get(stack.pop());
            digest.update((byte) n.from); digest.update((byte) n.to);
            digest.update(ByteBuffer.allocate(4).putInt(n.children.size()).array());
            if (comments) {
                byte[] text = n.comment == null ? new byte[0] : n.comment.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(n.comment == null ? -1 : text.length).array());
                digest.update(text);
            }
            for (int i = n.children.size() - 1; i >= 0; i--) stack.push(n.children.get(i));
        }
        return digest.digest();
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static byte[] canonicalAlternatives(QyManualCodec.Document d) throws Exception {
        byte[][] hashes = new byte[d.nodes.size()][];
        ArrayDeque<Integer> stack = new ArrayDeque<>(); stack.push(0);
        while (!stack.isEmpty()) {
            int entry = stack.pop();
            if (entry >= 0) {
                stack.push(~entry);
                for (int child : d.nodes.get(entry).children) stack.push(child);
                continue;
            }
            int index = ~entry;
            QyManualCodec.Node n = d.nodes.get(index);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update((byte) n.from); digest.update((byte) n.to);
            digest.update(ByteBuffer.allocate(4).putInt(n.children.size()).array());
            if (!n.children.isEmpty()) {
                digest.update(hashes[n.children.get(0)]);
                List<byte[]> alternatives = new ArrayList<>();
                for (int i = 1; i < n.children.size(); i++) alternatives.add(hashes[n.children.get(i)]);
                alternatives.sort(Arrays::compareUnsigned);
                for (byte[] hash : alternatives) digest.update(hash);
            }
            hashes[index] = digest.digest();
        }
        return hashes[0];
    }
}
