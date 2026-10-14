package com.tyl.xiangqi.ndxq.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Standalone regression entry point. Requires the JVM zstd-jni JAR, not the Android AAR. */
public final class QyManualCodecChecks {
    public static void main(String[] args) throws Exception {
        Path fixtures = Path.of(args.length == 0 ? "tools/tests/fixtures/qy" : args[0]);
        for (String name : Arrays.asList("empty", "branches", "black_start")) {
            byte[] raw = Files.readAllBytes(fixtures.resolve(name + ".raw"));
            byte[] compressed = Files.readAllBytes(fixtures.resolve(name + ".qy"));
            QyManualCodec.Document decoded = QyManualCodec.decode(compressed);
            check(Arrays.equals(raw, QyManualCodec.encodeRaw(decoded)), name + " independent wire fixture");
            check(Arrays.equals(raw, QyManualCodec.encodeRaw(QyManualCodec.decode(QyManualCodec.encode(decoded)))), name + " Zstd roundtrip");
            PgnManualUtils.ParsedManual parsed = QyManualUtils.parse(compressed);
            QyManualCodec.Document saved = QyManualCodec.decode(save(parsed));
            sameMetadata(decoded, saved);
            check(tree(decoded, 0).equals(tree(saved, 0)), name + " tree/Option roundtrip");
        }
        byte[] source = Files.readAllBytes(fixtures.resolve("branches.qy"));
        PgnManualUtils.ParsedManual p = QyManualUtils.parse(source);
        check(p.moves.get(0).toEngineStep().equals("h2e2"), "coordinate 70 -> 67");
        check(p.variations.get(1).get(0).engineSteps.equals(Arrays.asList("b9c7", "b0c2")), "nested branch");
        p.comments.set(1, "修改后的注释😀");
        QyManualCodec.Document edited = QyManualCodec.decode(save(p));
        int first = edited.nodes.get(0).children.get(0);
        int second = edited.nodes.get(first).children.get(0);
        check(edited.nodes.get(second).comment.equals("修改后的注释😀"), "edit correct node");
        check(edited.nodes.get(first).comment.equals(""), "Some empty preserved");
        check(edited.date == -1 && edited.result == 254 && edited.typeTag == 255, "unknown fields preserved");

        // Simulate browsing root branch B: the former main line becomes alternative A.
        p = QyManualUtils.parse(source);
        PgnManualUtils.VariationLine formerMain = new PgnManualUtils.VariationLine();
        for (Move move : p.moves) formerMain.engineSteps.add(move.toEngineStep());
        formerMain.comments.addAll(p.comments);
        formerMain.variations.put(1, p.variations.get(1));
        formerMain.label = "A";
        PgnManualUtils.VariationLine selected = p.variations.get(0).get(0);
        p.moves.clear(); for (String step : selected.engineSteps) p.moves.add(Move.fromEngineStep(step));
        p.comments.clear(); p.comments.addAll(selected.comments);
        p.variations.clear(); p.variations.put(0, Collections.singletonList(formerMain));
        p.activeBranchLabels.put(0, "B");
        check(tree(QyManualCodec.decode(source), 0).equals(tree(QyManualCodec.decode(save(p)), 0)), "browse keeps original mainline");
        p.qySource = null;
        check(QyManualUtils.parse(save(p)).moves.get(0).toEngineStep().equals("h2e2"), "new QY uses branch labels");

        byte[] empty = Files.readAllBytes(fixtures.resolve("empty.raw"));
        byte[] bad = empty.clone(); bad[0] = 2; reject(bad, "unknown version");
        bad = empty.clone(); bad[10] = 2; reject(bad, "invalid Option");
        bad = empty.clone(); bad[19] = 1; reject(bad, "invalid root coordinates");
        bad = empty.clone(); bad[18] = (byte) 128; reject(bad, "huge unsigned count");
        reject(Arrays.copyOf(empty, empty.length - 1), "truncation");
        reject(Arrays.copyOf(empty, empty.length + 1), "trailing data");
        bad = new byte[empty.length + 1];
        System.arraycopy(empty, 0, bad, 0, 10); bad[2] = 1; bad[10] = (byte) 0xff;
        System.arraycopy(empty, 10, bad, 11, empty.length - 10); reject(bad, "invalid UTF8");
        QyManualCodec.Document d = QyManualCodec.decode(source);
        d.nodes.get(0).children.add(d.nodes.get(0).children.get(0));
        rejects(() -> QyManualCodec.validate(d), "duplicate edge");
        QyManualCodec.Document orphan = QyManualCodec.decode(source); orphan.nodes.get(0).children.clear();
        rejects(() -> QyManualCodec.validate(orphan), "unreachable node");
        QyManualCodec.Document wrongParent = QyManualCodec.decode(source); wrongParent.nodes.get(4).parent = 3;
        rejects(() -> QyManualCodec.validate(wrongParent), "parent mismatch");
        QyManualCodec.Document illegal = QyManualCodec.decode(source); illegal.nodes.get(4).from = 0;
        rejects(() -> QyManualCodec.validate(illegal), "wrong side/illegal move");
        QyManualCodec.Document fen = QyManualCodec.decode(source); fen.startFen = "bad fen";
        rejects(() -> QyManualCodec.validate(fen), "invalid FEN");
        rejects(() -> QyManualCodec.decode(Arrays.copyOf(source, source.length - 1)), "truncated Zstd");
        byte[] skippable = new byte[source.length + 8];
        skippable[0] = 0x50; skippable[1] = 0x2a; skippable[2] = 0x4d; skippable[3] = 0x18;
        System.arraycopy(source, 0, skippable, 8, source.length);
        check(QyManualUtils.parse(skippable).moves.size() == 3, "Zstd skippable frame prefix");
        QyManualCodec.Document tooDeep = new QyManualCodec.Document();
        tooDeep.nodes.add(new QyManualCodec.Node());
        String[] cycle = {"h0g2", "h9g7", "g2h0", "g7h9"};
        for (int i = 0; i <= QyManualCodec.MAX_DEPTH; i++) {
            Move m = Move.fromEngineStep(cycle[i % 4]);
            QyManualCodec.Node n = new QyManualCodec.Node();
            n.from = m.fromRow * 9 + m.fromCol; n.to = m.toRow * 9 + m.toCol; n.parent = i;
            tooDeep.nodes.get(i).children.add(i + 1); tooDeep.nodes.add(n);
        }
        rejects(() -> QyManualCodec.validate(tooDeep), "depth bound");
        checkNodeLimits(empty);
        System.out.println("QY checks passed");
    }

    private static void checkNodeLimits(byte[] empty) {
        // A broad tree exercises the traversal's depth-bounded board snapshot scheduling.
        QyManualCodec.Document wide = new QyManualCodec.Document();
        wide.nodes.add(new QyManualCodec.Node());
        for (int i = 1; i < QyManualCodec.MAX_NODES; i++) {
            QyManualCodec.Node n = new QyManualCodec.Node();
            n.from = 70; n.to = 67; n.parent = 0;
            wide.nodes.get(0).children.add(i); wide.nodes.add(n);
        }
        byte[] raw = QyManualCodec.encodeRaw(wide);
        check(QyManualCodec.decodeRaw(raw).nodes.size() == QyManualCodec.MAX_NODES, "inclusive node limit");
        byte[] over = empty.clone();
        long count = QyManualCodec.MAX_NODES + 1L;
        for (int i = 0; i < 8; i++) over[11 + i] = (byte) (count >>> (i * 8));
        try { QyManualCodec.decodeRaw(over); }
        catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("节点数量 " + count)
                    && expected.getMessage().contains("上限 " + QyManualCodec.MAX_NODES)
                    && expected.getMessage().contains("偏移 11"), "actionable limit error");
            return;
        }
        throw new AssertionError("Expected rejection above node limit");
    }

    private static byte[] save(PgnManualUtils.ParsedManual p) {
        List<String> steps = new ArrayList<>(); for (Move move : p.moves) steps.add(move.toEngineStep());
        String result = p.result == 0 ? "1-0" : p.result == 1 ? "0-1" : p.result == 2 ? "1/2-1/2" : "*";
        return QyManualUtils.export(p.fen, steps, p.comments, p.initialComment, p.variations,
                p.activeBranchLabels, result, p.qySource, p.event, p.site, p.date, p.round, p.red, p.black);
    }
    private static void sameMetadata(QyManualCodec.Document a, QyManualCodec.Document b) {
        check(a.title.equals(b.title) && java.util.Objects.equals(a.startFen, b.startFen)
                && Arrays.equals(a.tags, b.tags) && a.result == b.result && a.date == b.date
                && a.position == b.position && java.util.Objects.equals(a.typeTag, b.typeTag)
                && java.util.Objects.equals(a.ecco, b.ecco), "metadata equality");
    }
    private static String tree(QyManualCodec.Document d, int i) {
        QyManualCodec.Node n = d.nodes.get(i);
        StringBuilder out = new StringBuilder("[" + n.from + "," + n.to + "," +
                (n.comment == null ? "None" : "Some(" + n.comment.length() + ":" + n.comment + ")"));
        for (int child : n.children) out.append(tree(d, child));
        return out.append("]").toString();
    }
    private static void reject(byte[] bytes, String message) { rejects(() -> QyManualCodec.decodeRaw(bytes), message); }
    private static void rejects(Runnable action, String message) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected rejection: " + message);
    }
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
