package com.tyl.xiangqi.ndxq.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Converts QY trees to the application's editable variation model without dropping source fields. */
public final class QyManualUtils {
    private QyManualUtils() {}

    public static PgnManualUtils.ParsedManual parse(byte[] bytes) {
        QyManualCodec.Document d = QyManualCodec.decode(bytes);
        PgnManualUtils.ParsedManual p = new PgnManualUtils.ParsedManual();
        p.qySource = bytes.clone();
        p.qyPosition = d.position;
        p.fen = QyManualCodec.normalizedFen(d.startFen);
        p.hasExplicitFen = true; // A root-only QY is still a complete manual.
        p.title = d.title;
        p.initialComment = text(d.nodes.get(0).comment);
        p.red = text(d.tags[0]); p.black = text(d.tags[1]);
        p.event = text(d.tags[6]); p.site = text(d.tags[7]); p.round = text(d.tags[8]);
        p.date = d.date == 0 ? "" : (d.date >= 0 ? Long.toString(d.date)
                : java.math.BigInteger.valueOf(d.date & Long.MAX_VALUE).setBit(63).toString());
        p.result = d.result >= 1 && d.result <= 3 ? d.result - 1 : 3;
        List<Integer> children = d.nodes.get(0).children;
        if (!children.isEmpty()) {
            char[][] board = XiangqiRules.fromFen(p.fen);
            PgnManualUtils.VariationLine main = readLine(d, children.get(0), board, 0);
            for (String step : main.engineSteps) p.moves.add(Move.fromEngineStep(step));
            p.chineseMoves.addAll(main.chineseMoves); p.comments.addAll(main.comments);
            p.variations.putAll(main.variations);
            readAlternatives(d, children, board, p.variations, 0, 0);
        }
        p.sourceMoveCount = p.moves.size();
        return p;
    }

    private static PgnManualUtils.VariationLine readLine(QyManualCodec.Document d, int index,
                                                        char[][] before, int nesting) {
        checkNesting(nesting);
        PgnManualUtils.VariationLine line = new PgnManualUtils.VariationLine();
        char[][] board = XiangqiRules.copyBoard(before);
        while (true) {
            QyManualCodec.Node n = d.nodes.get(index);
            Move m = n.move();
            line.engineSteps.add(m.toEngineStep());
            line.chineseMoves.add(ChineseNotation.translate(board, m, false));
            line.comments.add(text(n.comment));
            board[m.toRow][m.toCol] = board[m.fromRow][m.fromCol];
            board[m.fromRow][m.fromCol] = ' ';
            readAlternatives(d, n.children, board, line.variations, line.engineSteps.size(), nesting);
            if (n.children.isEmpty()) return line;
            index = n.children.get(0);
        }
    }

    private static void readAlternatives(QyManualCodec.Document d, List<Integer> children,
            char[][] board, Map<Integer, List<PgnManualUtils.VariationLine>> target, int ply, int nesting) {
        if (children.size() < 2) return;
        List<PgnManualUtils.VariationLine> alternatives = new ArrayList<>();
        for (int i = 1; i < children.size(); i++) alternatives.add(readLine(d, children.get(i), board, nesting + 1));
        target.put(ply, alternatives);
    }

    public static byte[] export(String fen, List<String> steps, List<String> comments, String rootComment,
            Map<Integer, List<PgnManualUtils.VariationLine>> variations, Map<Integer, String> activeLabels, String result,
            byte[] source, String event, String site, String date, String round, String red, String black) {
        QyManualCodec.Document original = source == null ? null : QyManualCodec.decode(source);
        QyManualCodec.Document d = new QyManualCodec.Document();
        String normalized = QyManualCodec.normalizedFen(fen);
        d.startFen = normalized.equals(QyManualCodec.normalizedFen(null)) ? null : normalized;
        if (original != null) {
            d.title = original.title;
            System.arraycopy(original.tags, 0, d.tags, 0, d.tags.length);
            d.date = original.date; d.typeTag = original.typeTag; d.ecco = original.ecco;
            d.position = original.position;
            if (normalized.equals(QyManualCodec.normalizedFen(original.startFen))) {
                d.startFen = original.startFen;
                if (d.startFen != null) d.startFen = d.startFen.replaceFirst("^(\\S+\\s+)r(?=\\s|$)", "$1w");
            }
        } else {
            d.tags[0] = optional(red); d.tags[1] = optional(black);
            d.tags[6] = optional(event); d.tags[7] = optional(site); d.tags[8] = optional(round);
            String digits = text(date).replace(".", "").replace("-", "").replace("/", "");
            if (digits.matches("[0-9]{8}")) d.date = Long.parseLong(digits);
        }
        d.result = "1-0".equals(result) ? 1 : "0-1".equals(result) ? 2 : "1/2-1/2".equals(result) ? 3 : 0;
        if (d.result == 0 && original != null && original.result > 3) d.result = original.result;
        QyManualCodec.Node root = new QyManualCodec.Node(); root.comment = optional(rootComment);
        d.nodes.add(root);
        addLine(d, 0, steps, comments, variations, activeLabels, 0);
        // Browsing an alternative changes the UI's active line. Preserve original QY order by
        // matching each edge at its own parent, never by ply number or resulting board alone.
        if (original != null && normalized.equals(QyManualCodec.normalizedFen(original.startFen))) {
            preserveSource(d, original);
        }
        return QyManualCodec.encode(d);
    }

    private static void addLine(QyManualCodec.Document d, int parent, List<String> steps,
            List<String> comments, Map<Integer, List<PgnManualUtils.VariationLine>> variations,
            Map<Integer, String> activeLabels, int nesting) {
        checkNesting(nesting);
        for (int i = 0; i <= steps.size(); i++) {
            int next = -1;
            Map<Integer, Integer> ranks = new HashMap<>();
            if (i < steps.size()) {
                String step = steps.get(i);
                if (step == null || !step.matches("[a-i][0-9][a-i][0-9]")) throw new IllegalArgumentException("QY：无效着法 " + step);
                Move m = Move.fromEngineStep(step);
                if (d.nodes.size() >= QyManualCodec.MAX_NODES) throw new IllegalArgumentException("QY：节点超过支持上限");
                QyManualCodec.Node n = new QyManualCodec.Node();
                n.from = m.fromRow * 9 + m.fromCol; n.to = m.toRow * 9 + m.toCol;
                n.parent = parent; n.comment = optional(i < comments.size() ? comments.get(i) : null);
                next = d.nodes.size(); d.nodes.add(n); d.nodes.get(parent).children.add(next);
                String active = activeLabels.get(i);
                ranks.put(next, labelRank(active == null ? "A" : active));
            }
            List<PgnManualUtils.VariationLine> alternatives = variations.get(i);
            if (alternatives != null) for (PgnManualUtils.VariationLine line : alternatives) {
                int first = d.nodes.size();
                addLine(d, parent, line.engineSteps, line.comments, line.variations, line.activeBranchLabels, nesting + 1);
                if (first < d.nodes.size()) ranks.put(first, labelRank(line.label));
            }
            Collections.sort(d.nodes.get(parent).children,
                    (a, b) -> Integer.compare(rank(ranks, a), rank(ranks, b)));
            if (next >= 0) parent = next;
        }
    }

    private static void preserveSource(QyManualCodec.Document current, QyManualCodec.Document original) {
        ArrayDeque<int[]> pairs = new ArrayDeque<>(); pairs.push(new int[]{0, 0});
        while (!pairs.isEmpty()) {
            int[] pair = pairs.pop();
            QyManualCodec.Node n = current.nodes.get(pair[0]), old = original.nodes.get(pair[1]);
            if (text(n.comment).equals(text(old.comment))) n.comment = old.comment;
            Map<Integer, Integer> ranks = new HashMap<>();
            Map<Integer, ArrayDeque<int[]>> edges = new HashMap<>();
            for (int i = 0; i < old.children.size(); i++) {
                int child = old.children.get(i);
                QyManualCodec.Node edge = original.nodes.get(child);
                int key = edge.from * 90 + edge.to;
                ArrayDeque<int[]> matches = edges.get(key);
                if (matches == null) { matches = new ArrayDeque<>(); edges.put(key, matches); }
                matches.add(new int[]{child, i});
            }
            for (int child : n.children) {
                QyManualCodec.Node c = current.nodes.get(child);
                ArrayDeque<int[]> matches = edges.get(c.from * 90 + c.to);
                if (matches != null && !matches.isEmpty()) {
                    int[] match = matches.remove();
                    ranks.put(child, match[1]); pairs.push(new int[]{child, match[0]});
                }
            }
            Collections.sort(n.children, (a, b) -> Integer.compare(rank(ranks, a), rank(ranks, b)));
        }
    }

    private static void checkNesting(int depth) {
        if (depth > QyManualCodec.MAX_BRANCH_DEPTH) throw new IllegalArgumentException("QY：嵌套分支超过支持上限");
    }
    private static int rank(Map<Integer, Integer> ranks, int index) {
        Integer value = ranks.get(index);
        return value == null ? Integer.MAX_VALUE : value;
    }
    private static int labelRank(String label) {
        if (label == null || label.isEmpty() || label.length() > 6) return Integer.MAX_VALUE;
        int result = 0;
        for (int i = 0; i < label.length(); i++) {
            char c = label.charAt(i);
            if (c < 'A' || c > 'Z') return Integer.MAX_VALUE;
            result = result * 26 + c - 'A' + 1;
        }
        return result;
    }
    private static String text(String s) { return s == null ? "" : s; }
    private static String optional(String s) { return s == null || s.isEmpty() ? null : s; }
}
