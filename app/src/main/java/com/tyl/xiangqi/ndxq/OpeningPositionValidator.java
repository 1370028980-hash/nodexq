package com.tyl.xiangqi.ndxq;

import com.tyl.xiangqi.ndxq.core.XiangqiRules;

final class OpeningPositionValidator {
    private OpeningPositionValidator() {}

    static String validatePieces(char[][] board) {
        if (!kingInPalace(board, 'K', 7) || !kingInPalace(board, 'k', 0)) {
            return "将/帅位置不对！";
        }
        for (char piece : "rnbakcpRNBAKCP".toCharArray()) {
            if (XiangqiRules.countPiece(board, piece) > XiangqiRules.maxPieceCount(piece)) {
                return XiangqiRules.pieceName(piece) + "数量超过上限！";
            }
        }
        return null;
    }

    private static boolean kingInPalace(char[][] board, char king, int firstRow) {
        if (XiangqiRules.countPiece(board, king) != 1) return false;
        for (int row = firstRow; row < firstRow + 3; row++) {
            for (int col = 3; col <= 5; col++) {
                if (board[row][col] == king) return true;
            }
        }
        return false;
    }

    static String validateForPlay(char[][] board, boolean redToMove) {
        String invalid = validatePieces(board);
        if (invalid != null) return invalid;

        boolean[][] homePawns = new boolean[2][9];
        for (int row = 0; row < 10; row++) {
            for (int col = 0; col < 9; col++) {
                char piece = board[row][col];
                boolean red = XiangqiRules.isRed(piece);
                int rank = red ? 9 - row : row;
                if (!reachable(piece, rank, col)) {
                    return XiangqiRules.pieceName(piece) + "的位置不合法";
                }
                if ((piece == 'P' || piece == 'p') && rank < 5) {
                    boolean[] files = homePawns[red ? 0 : 1];
                    if (files[col]) return "同一方未过河的兵/卒不能处于同一列";
                    files[col] = true;
                }
            }
        }
        if (XiangqiRules.isInCheck(board, !redToMove)) {
            return "双方将帅不能照面，且等待走棋的一方不能已被将军";
        }
        if (XiangqiRules.generateLegalMoves(board, redToMove).isEmpty()) {
            return "先行方无合法招法，请调整局面或先手";
        }
        return null;
    }

    private static boolean reachable(char piece, int rank, int col) {
        switch (Character.toLowerCase(piece)) {
            case 'a':
                return (rank == 1 && col == 4)
                        || ((rank == 0 || rank == 2) && (col == 3 || col == 5));
            case 'b':
                return (rank == 2 && col % 4 == 0)
                        || ((rank == 0 || rank == 4) && (col == 2 || col == 6));
            case 'p':
                return rank >= 5 || (rank >= 3 && col % 2 == 0);
            default:
                return true;
        }
    }
}
