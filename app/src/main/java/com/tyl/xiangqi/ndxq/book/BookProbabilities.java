package com.tyl.xiangqi.ndxq.book;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** 一个单位为 0.01%，显示、编辑和实际抽签都使用同一组整数权重。 */
public final class BookProbabilities {
    public static final int TOTAL = 10_000;
    public enum Strategy { TOP_SCORE, TOP_WIN_RATE, UNIFORM, CUSTOM }
    public enum Preference { LOCAL_FIRST, CLOUD_FIRST, RANDOM }

    private BookProbabilities() {}

    public static int[] distribution(List<BookMove> moves, Strategy strategy, int[] saved) {
        int[] weights = new int[moves.size()];
        if (strategy == Strategy.CUSTOM && saved != null) {
            return distribute(saved, allIndices(saved.length), TOTAL);
        }
        if (strategy == Strategy.TOP_SCORE || strategy == Strategy.TOP_WIN_RATE) {
            double best = Double.NEGATIVE_INFINITY;
            for (BookMove move : moves) best = Math.max(best, metric(move, strategy));
            if (best > Double.NEGATIVE_INFINITY) {
                for (int i = 0; i < moves.size(); i++) {
                    weights[i] = metric(moves.get(i), strategy) == best ? 1 : 0;
                }
            }
        }
        return distribute(weights, allIndices(weights.length), TOTAL);
    }

    private static double metric(BookMove move, Strategy strategy) {
        if (strategy == Strategy.TOP_SCORE) {
            return move.score == null ? Double.NEGATIVE_INFINITY : move.score;
        }
        return Double.isNaN(move.winRate) ? Double.NEGATIVE_INFINITY : move.winRate;
    }

    public static BookMove choose(List<BookMove> moves, int[] weights, Random random) {
        int ticket = random.nextInt(TOTAL);
        for (int i = 0; i < moves.size(); i++) {
            ticket -= weights[i];
            if (ticket < 0) return moves.get(i);
        }
        return null;
    }

    public static int maxFor(int[] weights, boolean[] locked, int changed) {
        if (locked[changed]) return weights[changed];
        int remaining = TOTAL;
        for (int i = 0; i < weights.length; i++) {
            if (locked[i]) remaining -= weights[i];
        }
        return remaining;
    }

    public static int[] adjust(int[] baseline, boolean[] locked, int changed, int requested) {
        int[] next = baseline.clone();
        int[] others = new int[baseline.length - 1];
        int count = 0;
        for (int i = 0; i < baseline.length; i++) {
            if (i != changed && !locked[i]) others[count++] = i;
        }
        if (locked[changed] || count == 0) return next;
        int available = maxFor(baseline, locked, changed);
        next[changed] = Math.max(0, Math.min(available, requested));
        int[] distribution = distribute(baseline, Arrays.copyOf(others, count), available - next[changed]);
        for (int i = 0; i < count; i++) next[others[i]] = distribution[others[i]];
        return next;
    }

    private static int[] allIndices(int count) {
        int[] indices = new int[count];
        for (int i = 0; i < count; i++) indices[i] = i;
        return indices;
    }

    /** 按原比例分摊，余数优先补给小数部分较大的项，保证总和正好等于预算。 */
    private static int[] distribute(int[] weights, int[] indices, int budget) {
        int[] result = new int[weights.length];
        if (indices.length == 0) return result;
        long total = 0;
        for (int index : indices) total += weights[index];
        long[] remainder = new long[weights.length];
        Integer[] order = new Integer[indices.length];
        int allocated = 0;
        for (int i = 0; i < indices.length; i++) {
            int index = indices[i];
            long numerator = total == 0 ? budget : (long) budget * weights[index];
            long denominator = total == 0 ? indices.length : total;
            result[index] = (int) (numerator / denominator);
            remainder[index] = numerator % denominator;
            allocated += result[index];
            order[i] = index;
        }
        Arrays.sort(order, (a, b) -> Long.compare(remainder[b], remainder[a]));
        for (int i = 0; i < budget - allocated; i++) result[order[i]]++;
        return result;
    }
}
