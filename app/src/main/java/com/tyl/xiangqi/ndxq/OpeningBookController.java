package com.tyl.xiangqi.ndxq;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.Toast;

import com.tyl.xiangqi.ndxq.book.BookMove;
import com.tyl.xiangqi.ndxq.book.BookProbabilities;
import com.tyl.xiangqi.ndxq.book.BookProbabilities.Preference;
import com.tyl.xiangqi.ndxq.book.BookProbabilities.Strategy;
import com.tyl.xiangqi.ndxq.book.OpeningBookRepository;
import com.tyl.xiangqi.ndxq.book.OpeningBookRepository.Callback;
import com.tyl.xiangqi.ndxq.book.OpeningBookRepository.Result;
import com.tyl.xiangqi.ndxq.book.OpeningBookRepository.Source;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Random;

final class OpeningBookController {
    static final int LOCAL_TAB = 3;
    static final int CLOUD_TAB = 4;
    static final int REQUEST_IMPORT = 2704;
    private static final long MOVE_QUERY_TIMEOUT_MS = 1900L;

    private final MainActivity host;
    private final Random random = new Random();
    private OpeningBookRepository repository;
    private SharedPreferences preferences;
    private SharedPreferences weights;
    final OpeningBookPanel panel;

    OpeningBookController(MainActivity host) {
        this.host = host;
        panel = new OpeningBookPanel(host, this);
    }

    void start() {
        preferences = host.getSharedPreferences("opening_book", MainActivity.MODE_PRIVATE);
        weights = host.getSharedPreferences("opening_book_probabilities", MainActivity.MODE_PRIVATE);
        repository = new OpeningBookRepository(host);
        if (enabled(Source.LOCAL)) repository.warmUp();
    }

    void close() {
        if (repository != null) repository.close();
    }

    static boolean isBookTab(int index) {
        return index == LOCAL_TAB || index == CLOUD_TAB;
    }

    boolean supportsTab() {
        return host.selfAnalysisMode || host.isCustomDifficultySession();
    }

    boolean isWithinDuelBookLimit() {
        return host.currentPly < host.currentDifficulty().outBookRounds * 2;
    }

    boolean enabled(Source source) {
        return source == Source.LOCAL ? preferences.getBoolean("local", true)
                : preferences.getBoolean("cloud", false);
    }

    Preference preference() {
        return Preference.values()[host.clamp(preferences.getInt("priority", 0), 0, 2)];
    }

    Strategy strategy() {
        return Strategy.values()[host.clamp(preferences.getInt("strategy", 2), 0, 3)];
    }

    String localSelection() {
        return preferences.getString("local_selection", "");
    }

    void saveSettings(boolean local, boolean cloud, int priority, int strategy, String selection) {
        boolean localChanged = local != enabled(Source.LOCAL) || !selection.equals(localSelection());
        boolean cloudChanged = cloud != enabled(Source.CLOUD);
        preferences.edit().putBoolean("local", local).putBoolean("cloud", cloud)
                .putInt("priority", priority).putInt("strategy", strategy)
                .putString("local_selection", selection).apply();
        panel.settingsChanged(localChanged, cloudChanged);
    }

    void deleteImported(String name, Callback<Boolean> callback) {
        repository.deleteImported(name, error -> {
            if (error != null) {
                Toast.makeText(host, "删除失败：" + error.getMessage(), Toast.LENGTH_LONG).show();
                callback.complete(false);
                return;
            }
            if (name.equals(localSelection())) preferences.edit().remove("local_selection").apply();
            panel.settingsChanged(true, false);
            callback.complete(true);
        });
    }

    void names(Callback<List<String>> callback) {
        repository.names(callback);
    }

    void openImportPicker() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);
        picker.setType("*/*");
        try {
            host.startActivityForResult(picker, REQUEST_IMPORT);
        } catch (android.content.ActivityNotFoundException error) {
            Toast.makeText(host, "当前设备无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    void importFile(Uri file) {
        Toast.makeText(host, "正在导入开局库…", Toast.LENGTH_SHORT).show();
        repository.importFile(file, (name, error) -> {
            if (error == null) {
                Toast.makeText(host, "已导入 " + name, Toast.LENGTH_SHORT).show();
                panel.settingsChanged(true, false);
            } else {
                Toast.makeText(host, "导入失败：" + error.getMessage(), Toast.LENGTH_LONG).show();
            }
            panel.showSettings();
        });
    }

    Result cached(Source source, String fen) {
        return enabled(source) ? repository.cached(source, fen, localSelection()) : OpeningBookRepository.EMPTY;
    }

    void retry(Source source, String fen) {
        repository.clearFailedResult(source, fen, localSelection());
    }

    void query(Source source, String fen, Callback<Result> callback) {
        if (enabled(source)) repository.query(source, fen, localSelection(), callback);
        else callback.complete(OpeningBookRepository.EMPTY);
    }

    static String position(String fen) {
        String[] parts = fen.trim().split("\\s+", 3);
        return parts[0] + " " + parts[1];
    }

    void chooseMove(String fen, List<String> banned, Callback<BookMove> callback) {
        if (!enabled(Source.LOCAL) && !enabled(Source.CLOUD)) {
            callback.complete(null);
            return;
        }
        new MoveRequest(position(fen), banned, callback).start();
    }

    private final class MoveRequest {
        final String fen;
        final List<String> banned;
        final Callback<BookMove> callback;
        final Preference order = preference();
        final Strategy selectionStrategy = strategy();
        final String queriedLocalBook = localSelection();
        final int queriedLocalRevision = repository.localRevision();
        Result local;
        Result cloud;
        boolean finished;
        final Runnable timedOut = this::finish;

        MoveRequest(String fen, List<String> banned, Callback<BookMove> callback) {
            this.fen = fen;
            this.banned = banned;
            this.callback = callback;
        }

        void start() {
            host.handler.postDelayed(timedOut, MOVE_QUERY_TIMEOUT_MS);
            query(Source.LOCAL, fen, result -> {
                receive(Source.LOCAL, result);
                if (order != Preference.LOCAL_FIRST || finished) return;
                if (!playable(result, banned, selectionStrategy).isEmpty()) finish();
                else query(Source.CLOUD, fen, other -> receive(Source.CLOUD, other));
            });
            if (order != Preference.LOCAL_FIRST) {
                query(Source.CLOUD, fen, result -> {
                    receive(Source.CLOUD, result);
                    if (order == Preference.CLOUD_FIRST && !playable(result, banned, selectionStrategy).isEmpty()) finish();
                });
            }
        }

        void receive(Source source, Result result) {
            if (finished) return;
            if (source == Source.LOCAL) local = result;
            else cloud = result;
            if (local != null && cloud != null) finish();
        }

        void finish() {
            if (finished) return;
            finished = true;
            host.handler.removeCallbacks(timedOut);
            if (queriedLocalRevision != repository.localRevision()
                    || !queriedLocalBook.equals(localSelection())) {
                callback.complete(null);
                return;
            }
            if (!enabled(Source.LOCAL)) local = null;
            if (!enabled(Source.CLOUD)) cloud = null;
            List<BookMove> pool = candidates(local, cloud, order, banned, selectionStrategy);
            callback.complete(pool.isEmpty() ? null
                    : BookProbabilities.choose(pool, distribution(fen, pool, selectionStrategy), random));
        }
    }

    private static List<BookMove> playable(Result result, List<String> banned, Strategy strategy) {
        if (result == null || result.moves.isEmpty()) return Collections.emptyList();
        List<BookMove> playable = new ArrayList<>();
        for (BookMove move : result.moves) {
            if (banned.contains(move.step)) continue;
            if (strategy == Strategy.TOP_SCORE && move.score == null) continue;
            if (strategy == Strategy.TOP_WIN_RATE && move.score == null && Double.isNaN(move.winRate)) continue;
            playable.add(move);
        }
        return playable;
    }

    static List<BookMove> candidates(Result local, Result cloud, Preference order, List<String> banned, Strategy strategy) {
        List<BookMove> localMoves = playable(local, banned, strategy);
        List<BookMove> cloudMoves = playable(cloud, banned, strategy);
        LinkedHashMap<String, BookMove> unique = new LinkedHashMap<>();
        if (order != Preference.CLOUD_FIRST || cloudMoves.isEmpty()) {
            for (BookMove move : localMoves) if (!unique.containsKey(move.step)) unique.put(move.step, move);
        }
        if (order != Preference.LOCAL_FIRST || localMoves.isEmpty()) {
            for (BookMove move : cloudMoves) if (!unique.containsKey(move.step)) unique.put(move.step, move);
        }
        return new ArrayList<>(unique.values());
    }

    int[] distribution(String fen, List<BookMove> pool, Strategy strategy) {
        int[] saved = null;
        if (strategy == Strategy.CUSTOM) {
            String stored = weights.getString(fen, null);
            if (stored != null) {
                try {
                    JSONObject values = new JSONObject(stored);
                    saved = new int[pool.size()];
                    for (int i = 0; i < pool.size(); i++) {
                        saved[i] = host.clamp(values.optInt(pool.get(i).step), 0, BookProbabilities.TOTAL);
                    }
                } catch (JSONException ignored) {}
            }
        }
        return BookProbabilities.distribution(pool, strategy, saved);
    }

    void saveProbabilities(String fen, List<BookMove> pool, int[] probability) {
        JSONObject values = new JSONObject();
        try {
            for (int i = 0; i < pool.size(); i++) values.put(pool.get(i).step, probability[i]);
        } catch (JSONException error) {
            throw new IllegalStateException(error);
        }
        weights.edit().putString(fen, values.toString()).apply();
        preferences.edit().putInt("strategy", Strategy.CUSTOM.ordinal()).apply();
        panel.settingsChanged(false, false);
    }
}
