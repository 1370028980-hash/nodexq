package com.tyl.xiangqi.ndxq.book;

public final class BookMove {
    public final String step;
    public final Integer score;
    public final double winRate;
    public final String note;
    public final String bookName;

    BookMove(String step, Integer score, double winRate, String note, String bookName) {
        this.step = step;
        this.score = score;
        this.winRate = winRate;
        this.note = note == null ? "" : note;
        this.bookName = bookName;
    }

    static double winRate(long win, long draw, long loss) {
        if (win < 0 || draw < 0 || loss < 0) return Double.NaN;
        double total = (double) win + draw + loss;
        return total > 0 ? win / total : Double.NaN;
    }
}
