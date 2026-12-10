package com.tyl.xiangqi.ndxq.book;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.tyl.xiangqi.ndxq.core.Move;
import com.tyl.xiangqi.ndxq.core.XiangqiRules;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 常规象棋 XQB v1，只读。局面键和落点镜像与 xqbook 的 FenToKey / MirrorMove 一致。 */
final class XqbBook implements AutoCloseable {
    private static final String PIECES = " RNBAKCP rnbakcp";
    private static final String MOVE_COLUMNS = "move,score,win,draw,lost,valid,memo";

    private final SQLiteDatabase database;

    XqbBook(File file) {
        database = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
        try {
            boolean version = false;
            boolean xiangqi = false;
            try (Cursor cursor = database.rawQuery(
                    "SELECT name,value FROM information WHERE name IN ('version','type')", null)) {
                while (cursor.moveToNext()) {
                    if ("version".equals(cursor.getString(0))) version = "1".equals(cursor.getString(1));
                    if ("type".equals(cursor.getString(0))) xiangqi = "xiangqi".equals(cursor.getString(1));
                }
            }
            if (!version || !xiangqi) throw new IllegalArgumentException("仅支持象棋 XQB v1");
            try (Cursor cursor = database.rawQuery("SELECT id,key," + MOVE_COLUMNS + " FROM book LIMIT 0", null)) {
                cursor.getCount();
            }
        } catch (RuntimeException error) {
            database.close();
            throw error;
        }
    }

    List<BookMove> query(String fen, String name) {
        char[][] board = XiangqiRules.fromFen(fen);
        boolean rotate = !XiangqiRules.redToMoveFromFen(fen);
        int[][] codes = new int[10][9];
        for (int row = 0; row < 10; row++) {
            for (int col = 0; col < 9; col++) {
                char piece = rotate ? board[9 - row][8 - col] : board[row][col];
                if (rotate && piece != ' ') piece ^= 0x20;
                codes[row][col] = piece == ' ' ? -1 : PIECES.indexOf(piece);
            }
        }
        boolean mirror = shouldMirror(codes);
        List<BookMove> moves = new ArrayList<>();
        try (Cursor cursor = database.rawQuery("SELECT " + MOVE_COLUMNS
                + " FROM book WHERE key=X'" + encodeKey(codes, mirror) + "' AND valid=1 ORDER BY id", null)) {
            while (cursor.moveToNext()) {
                String step = decodeMove(cursor.getInt(0), rotate, mirror);
                if (step == null) continue;
                moves.add(new BookMove(step, cursor.isNull(1) ? null : cursor.getInt(1),
                        BookMove.winRate(cursor.getLong(2), cursor.getLong(3), cursor.getLong(4)),
                        cursor.getString(6), name));
            }
        }
        return moves;
    }

    private static boolean shouldMirror(int[][] codes) {
        for (int[] row : codes) {
            for (int col = 0; col < 4; col++) {
                if (row[col] != row[8 - col]) return row[8 - col] > row[col];
            }
        }
        return false;
    }

    private static String encodeKey(int[][] codes, boolean mirror) {
        byte[] bytes = new byte[(90 * 5 + 7) / 8];
        int bitIndex = 0;
        for (int[] row : codes) {
            for (int col = 0; col < 9; col++) {
                int code = row[mirror ? 8 - col : col];
                if (code < 0) {
                    bitIndex++;
                    continue;
                }
                int packed = 16 | code;
                for (int bit = 4; bit >= 0; bit--, bitIndex++) {
                    bytes[bitIndex / 8] |= ((packed >> bit) & 1) << (7 - bitIndex % 8);
                }
            }
        }
        StringBuilder hex = new StringBuilder();
        String digits = "0123456789ABCDEF";
        for (int i = 0; i < (bitIndex + 7) / 8; i++) {
            hex.append(digits.charAt((bytes[i] & 0xff) >> 4));
            hex.append(digits.charAt(bytes[i] & 15));
        }
        return hex.toString();
    }

    private static String decodeMove(int move, boolean rotate, boolean mirror) {
        if (move < 0 || move > 0xffff) return null;
        int fromRow = move >> 12;
        int fromCol = (move >> 8) & 15;
        int toRow = (move >> 4) & 15;
        int toCol = move & 15;
        if (!XiangqiRules.inBoard(fromRow, fromCol) || !XiangqiRules.inBoard(toRow, toCol)) return null;
        if (rotate) {
            fromRow = 9 - fromRow;
            toRow = 9 - toRow;
        }
        if (rotate != mirror) {
            fromCol = 8 - fromCol;
            toCol = 8 - toCol;
        }
        return new Move(fromRow, fromCol, toRow, toCol).toEngineStep();
    }

    @Override public void close() {
        database.close();
    }
}
