package com.tyl.xiangqi.ndxq.book;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.LruCache;

import com.tyl.xiangqi.ndxq.core.Move;
import com.tyl.xiangqi.ndxq.core.XiangqiRules;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 主线程管理请求和缓存，数据库与网络分别在后台查询。 */
public final class OpeningBookRepository {
    public interface Callback<T> { void complete(T value); }

    public static final String BUILT_IN = "内置";

    public enum Source { LOCAL, CLOUD }

    public static final class Result {
        public final List<BookMove> moves;
        public final boolean failed;

        Result(List<BookMove> moves, boolean failed) {
            this.moves = Collections.unmodifiableList(moves);
            this.failed = failed;
        }
    }

    public static final Result EMPTY = new Result(Collections.emptyList(), false);
    private static final Result FAILED = new Result(Collections.emptyList(), true);

    private static final class CachedResult {
        final Result result;
        final long expiresAt;

        CachedResult(Result result, long expiresAt) {
            this.result = result;
            this.expiresAt = expiresAt;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService localWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService cloudWorker = new ThreadPoolExecutor(2, 2, 0,
            TimeUnit.SECONDS, new ArrayBlockingQueue<>(3));
    private final LocalBooks local;
    private final CloudBook cloud = new CloudBook();
    private final LruCache<String, CachedResult> cache = new LruCache<>(96);
    private final Map<String, List<Callback<Result>>> pending = new HashMap<>();
    private int localRevision;
    private volatile boolean closed;

    public OpeningBookRepository(Context context) {
        local = new LocalBooks(context.getApplicationContext());
    }

    public void warmUp() {
        localWorker.execute(() -> {
            try {
                local.prepare();
            } catch (Exception error) {
                Log.w("OpeningBook", "内置库准备失败", error);
            }
        });
    }

    public Result cached(Source source, String fen, String selection) {
        CachedResult stored = cache.get(cacheKey(source, fen, selection));
        return stored != null && stored.expiresAt > SystemClock.elapsedRealtime() ? stored.result : null;
    }

    public int localRevision() {
        return localRevision;
    }

    public void clearFailedResult(Source source, String fen, String selection) {
        String key = cacheKey(source, fen, selection);
        CachedResult stored = cache.get(key);
        if (stored != null && stored.result.failed) cache.remove(key);
    }

    private String cacheKey(Source source, String fen, String selection) {
        return source == Source.LOCAL ? "L" + localRevision + ":" + fen + ":" + selection : "C:" + fen;
    }

    public void query(Source source, String fen, String selection, Callback<Result> callback) {
        if (closed) return;
        String key = cacheKey(source, fen, selection);
        Result stored = cached(source, fen, selection);
        if (stored != null) {
            callback.complete(stored);
            return;
        }
        List<Callback<Result>> listeners = pending.get(key);
        if (listeners != null) {
            listeners.add(callback);
            return;
        }
        listeners = new ArrayList<>();
        listeners.add(callback);
        pending.put(key, listeners);
        ExecutorService worker = source == Source.LOCAL ? localWorker : cloudWorker;
        try {
            worker.execute(() -> {
                if (closed) return;
                Result result = load(source, fen, selection);
                main.post(() -> deliver(key, source, result));
            });
        } catch (RejectedExecutionException ignored) {
            deliver(key, source, FAILED);
        }
    }

    private Result load(Source source, String fen, String selection) {
        try {
            List<BookMove> raw = source == Source.LOCAL ? local.query(fen, selection) : cloud.query(fen);
            char[][] board = XiangqiRules.fromFen(fen);
            boolean red = XiangqiRules.redToMoveFromFen(fen);
            List<BookMove> legal = new ArrayList<>();
            for (BookMove entry : raw) {
                Move move = Move.fromEngineStep(entry.step);
                char piece = board[move.fromRow][move.fromCol];
                if (XiangqiRules.isPiece(piece) && XiangqiRules.isRed(piece) == red
                        && XiangqiRules.isLegalMove(board, move)) legal.add(entry);
            }
            return new Result(legal, false);
        } catch (Exception error) {
            Log.w("OpeningBook", "查询" + source + "失败", error);
            return FAILED;
        }
    }

    private void deliver(String key, Source source, Result result) {
        if (closed) return;
        long ttl = result.failed ? 1800L : source == Source.CLOUD ? 300_000L : Long.MAX_VALUE;
        long expiresAt = ttl == Long.MAX_VALUE ? ttl : SystemClock.elapsedRealtime() + ttl;
        cache.put(key, new CachedResult(result, expiresAt));
        List<Callback<Result>> listeners = pending.remove(key);
        if (listeners != null) for (Callback<Result> callback : listeners) callback.complete(result);
    }

    public void names(Callback<List<String>> callback) {
        if (closed) return;
        localWorker.execute(() -> {
            if (closed) return;
            List<String> names = local.names();
            main.post(() -> { if (!closed) callback.complete(names); });
        });
    }

    public interface ImportCallback {
        void finished(String name, Exception error);
    }

    public void importFile(Uri uri, ImportCallback callback) {
        if (closed) return;
        localWorker.execute(() -> {
            if (closed) return;
            String name = null;
            Exception error = null;
            try {
                name = local.importFile(uri);
            } catch (Exception failure) {
                error = failure;
            }
            String importedName = name;
            Exception importError = error;
            main.post(() -> {
                if (closed) return;
                if (importError == null) localRevision++;
                callback.finished(importedName, importError);
            });
        });
    }

    public void deleteImported(String name, Callback<Exception> callback) {
        if (closed) return;
        localWorker.execute(() -> {
            Exception error = null;
            try {
                local.deleteImported(name);
            } catch (Exception failure) {
                error = failure;
            }
            Exception deleteError = error;
            main.post(() -> {
                if (closed) return;
                if (deleteError == null) localRevision++;
                callback.complete(deleteError);
            });
        });
    }

    public void close() {
        closed = true;
        pending.clear();
        main.removeCallbacksAndMessages(null);
        cloudWorker.shutdownNow();
        localWorker.execute(local::close);
        localWorker.shutdown();
    }
}
