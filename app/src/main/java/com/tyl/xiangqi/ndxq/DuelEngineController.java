package com.tyl.xiangqi.ndxq;

import com.tyl.xiangqi.ndxq.core.Move;
import com.tyl.xiangqi.ndxq.engine.PikafishEngine;

import java.util.Collections;

/** 正式人机对弈的自动出招、开局库选着和引擎回调协调。 */
final class DuelEngineController {
    private final MainActivity host;

    DuelEngineController(MainActivity host) {
        this.host = host;
    }

    void maybeAutoMove() {
        if (!canAutoMove()) return;
        if (host.currentPly != host.engineMoves.size() || host.autoMoveInProgress) return;
        if (host.boardView.isRedToMove() != host.enginePlaysRed) return;
        host.handler.postDelayed(() -> {
            if (!canAutoMove()) return;
            if (host.boardView.isRedToMove() == host.enginePlaysRed && !host.autoMoveInProgress) {
                computerMove();
            }
        }, 300L);
    }

    private boolean canAutoMove() {
        return !host.pushModeActive && !host.selfAnalysisMode && host.gameScreenVisible
                && host.boardView != null && !host.boardView.isEditMode()
                && host.currentPly == host.engineMoves.size()
                && !(host.evaluationMode && host.evaluationNavigationLocked)
                && !(host.completedDuelGame && !host.postGameSandboxActive)
                && !(host.gameOver && !host.completedDuelGame)
                && !host.isRescoring && !host.drawOfferInProgress;
    }

    private void computerMove() {
        if (!canAutoMove() || host.autoMoveInProgress) return;
        if (host.analysisMode) host.pauseManualAnalysisForComputerTurn();
        host.autoMoveInProgress = true;
        host.engineThinking = true;
        host.updatePlayerLabels();
        host.latestGameInfo = null;
        final DifficultyProfile profile = host.currentDifficulty();
        final String difficultyName = host.currentDifficultyDisplayName();
        final int generation = ++host.operationGeneration;
        final String positionKey = host.currentPositionKey();
        final boolean redToMove = host.boardView.isRedToMove();
        if (host.openingBooks.isWithinDuelBookLimit()) {
            host.openingBooks.chooseMove(host.boardView.getFen(), Collections.emptyList(), bookMove -> {
                if (generation != host.operationGeneration || host.boardView == null
                        || !positionKey.equals(host.currentPositionKey())) return;
                if (!canAutoMove()) {
                    clearThinking();
                    return;
                }
                if (bookMove != null) {
                    clearThinking();
                    host.pendingMoveScoreRed = host.lastKnownScore();
                    host.pendingMoveMatePly = host.lastKnownMatePly();
                    host.appendLog("[开局库] " + bookMove.bookName + " 走 " + bookMove.step + "。\n");
                    if (host.boardView.playMove(Move.fromEngineStep(bookMove.step))) return;
                    host.pendingMoveScoreRed = null;
                    host.pendingMoveMatePly = 0;
                    host.autoMoveInProgress = true;
                    host.engineThinking = true;
                    host.updatePlayerLabels();
                }
                search(profile, difficultyName, generation, positionKey, redToMove);
            });
        } else {
            search(profile, difficultyName, generation, positionKey, redToMove);
        }
    }

    private void clearThinking() {
        host.autoMoveInProgress = false;
        host.engineThinking = false;
        host.updatePlayerLabels();
    }

    private void search(DifficultyProfile profile, String difficultyName, int generation,
                        String positionKey, boolean redToMove) {
        host.updateQingyunDrawRule();
        host.appendLog("[" + difficultyName + "] " + profile.limit.goCommand() + " 开始。\n");

        host.gameEngine.requestBestMoveWithInfo(host.baseFen, host.movesUpToCurrentPly(),
                profile.limit, new PikafishEngine.AnalysisCallback() {
                    @Override public void onInfo(final PikafishEngine.EngineInfo info,
                                                 final String rawLine) {
                        host.handler.post(() -> {
                            if (generation != host.operationGeneration
                                    || !positionKey.equals(host.currentPositionKey())) return;
                            host.latestGameInfo = host.copyInfo(info);
                            long now = System.currentTimeMillis();
                            if (now - host.lastAnalysisLogAt >= 700L) {
                                host.lastAnalysisLogAt = now;
                                host.appendLog("[" + difficultyName + "] "
                                        + host.compactInfo(info) + "\n");
                            }
                        });
                    }

                    @Override public void onBestMove(final String bestMove, final String rawInfo) {
                        host.handler.post(() -> {
                            if (generation != host.operationGeneration
                                    || !positionKey.equals(host.currentPositionKey())) return;
                            clearThinking();
                            String step = host.normalizeStep(bestMove);
                            if (step.length() < 4) {
                                host.fallbackLegalMove(difficultyName + "未返回有效着法");
                                return;
                            }
                            Integer score = host.latestGameInfo == null
                                    || !host.latestGameInfo.hasScore ? null
                                    : host.redScoreFromInfo(host.latestGameInfo, redToMove);
                            int matePly = host.latestGameInfo != null && host.latestGameInfo.mateScore
                                    ? Math.abs(host.latestGameInfo.score) : 0;
                            host.playEngineStep(step, difficultyName, score, matePly);
                        });
                    }

                    @Override public void onError(final String message) {
                        host.handler.post(() -> {
                            if (generation != host.operationGeneration) return;
                            clearThinking();
                            host.appendLog("[" + difficultyName + "失败] " + message + "\n");
                            host.fallbackLegalMove(difficultyName + "引擎占位回退");
                        });
                    }
                });
    }
}
