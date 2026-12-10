package com.tyl.xiangqi.ndxq;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import com.tyl.xiangqi.ndxq.book.BookMove;
import com.tyl.xiangqi.ndxq.book.BookProbabilities;
import com.tyl.xiangqi.ndxq.book.BookProbabilities.Strategy;
import com.tyl.xiangqi.ndxq.book.OpeningBookRepository;
import com.tyl.xiangqi.ndxq.book.OpeningBookRepository.Result;
import com.tyl.xiangqi.ndxq.book.OpeningBookRepository.Source;
import com.tyl.xiangqi.ndxq.core.ChineseNotation;
import com.tyl.xiangqi.ndxq.core.Move;
import com.tyl.xiangqi.ndxq.core.XiangqiRules;
import com.tyl.xiangqi.ndxq.ui.ChessBoardView;
import com.tyl.xiangqi.ndxq.ui.UiTheme;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class OpeningBookPanel {
    private final MainActivity host;
    private final OpeningBookController controller;
    private Source selectedSource = Source.LOCAL;
    private LinearLayout table;
    private TextView localTab;
    private TextView cloudTab;
    private Button editButton;
    private int bookTextColor;
    private String fen;
    private char[][] board;
    private Result local;
    private Result cloud;
    private int generation;
    private final Runnable load = this::loadPosition;

    OpeningBookPanel(MainActivity host, OpeningBookController controller) {
        this.host = host;
        this.controller = controller;
    }

    View build() {
        LinearLayout root = column();
        // 库招文字以已有全局底色为准，皮肤背图不会透到文字下方。
        int background = host.globalRootBackgroundColor();
        bookTextColor = UiTheme.textForColor(background);
        root.setBackgroundColor(background);
        root.addView(host.buildManualNavigationBar(), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, host.dp(32)));
        LinearLayout sources = new LinearLayout(host);
        localTab = host.tabText("本地开局库");
        cloudTab = host.tabText("云库");
        sources.addView(localTab, new LinearLayout.LayoutParams(0, host.dp(32), 1f));
        sources.addView(cloudTab, new LinearLayout.LayoutParams(0, host.dp(32), 1f));
        localTab.setOnClickListener(view -> select(Source.LOCAL));
        cloudTab.setOnClickListener(view -> select(Source.CLOUD));
        root.addView(sources);
        editButton = new Button(host);
        editButton.setText("修改本局面不同招法的选取概率");
        editButton.setTextSize(12);
        editButton.setTextColor(bookTextColor);
        editButton.setBackgroundTintList(null);
        editButton.setMinHeight(0);
        styleOutlinedAction(editButton, 36);
        editButton.setPadding(host.dp(8), host.dp(2), host.dp(8), host.dp(2));
        editButton.setOnClickListener(view -> showProbabilityEditor());
        root.addView(editButton, new LinearLayout.LayoutParams(-1, -2));
        ScrollView scroll = new ScrollView(host);
        host.keepNestedScrollGestures(scroll);
        table = column();
        scroll.addView(table);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        refreshPosition();
        return root;
    }

    void detach() {
        table = null;
        localTab = null;
        cloudTab = null;
        editButton = null;
    }

    void clear() {
        detach();
        generation++;
        host.handler.removeCallbacks(load);
        fen = null;
        board = null;
        local = null;
        cloud = null;
    }

    void refreshPosition() {
        if (table == null || host.boardView == null) return;
        String current = OpeningBookController.position(host.boardView.getFen());
        if (!current.equals(fen)) {
            fen = current;
            board = XiangqiRules.fromFen(fen);
            requestResults(true, true);
        } else {
            render();
        }
    }

    void settingsChanged(boolean localChanged, boolean cloudChanged) {
        if (fen != null && (localChanged || cloudChanged)) requestResults(localChanged, cloudChanged);
        else render();
    }

    private void requestResults(boolean refreshLocal, boolean refreshCloud) {
        generation++;
        host.handler.removeCallbacks(load);
        if (refreshLocal || local == null) local = controller.cached(Source.LOCAL, fen);
        if (refreshCloud || cloud == null) cloud = controller.cached(Source.CLOUD, fen);
        render();
        if (local == null || cloud == null) host.handler.postDelayed(load, 140L);
    }

    private void loadPosition() {
        final int ticket = generation;
        final String requestedFen = fen;
        if (local == null) controller.query(Source.LOCAL, requestedFen, result -> {
            if (ticket != generation) return;
            local = result;
            render();
        });
        if (cloud == null) controller.query(Source.CLOUD, requestedFen, result -> {
            if (ticket != generation) return;
            cloud = result;
            render();
        });
    }

    private void select(Source source) {
        selectedSource = source;
        render();
    }

    private List<BookMove> pool(Strategy strategy) {
        return OpeningBookController.candidates(local, cloud, controller.preference(),
                Collections.emptyList(), strategy);
    }

    private void render() {
        if (table == null) return;
        host.styleTab(localTab, selectedSource == Source.LOCAL);
        host.styleTab(cloudTab, selectedSource == Source.CLOUD);
        localTab.setTextColor(bookTextColor);
        cloudTab.setTextColor(bookTextColor);
        Strategy strategy = controller.strategy();
        List<BookMove> pool = pool(strategy);
        boolean loaded = local != null && cloud != null;
        boolean canEdit = loaded && pool(Strategy.CUSTOM).size() > 1;
        editButton.setEnabled(canEdit);
        editButton.setAlpha(canEdit ? 1f : 0.75f);
        table.removeAllViews();
        if (!controller.enabled(selectedSource)) {
            TextView disabled = bookLabel("此开局库未启用，点此打开开局库设置");
            disabled.setOnClickListener(view -> showSettings());
            table.addView(disabled);
            return;
        }
        Result selected = selectedSource == Source.LOCAL ? local : cloud;
        if (selected == null) {
            table.addView(bookLabel("正在查询开局库…"));
            return;
        }
        if (selected.failed) {
            TextView retry = bookLabel("查询失败，点此重试");
            retry.setOnClickListener(view -> {
                controller.retry(selectedSource, fen);
                requestResults(selectedSource == Source.LOCAL, selectedSource == Source.CLOUD);
            });
            table.addView(retry);
            return;
        }
        if (selected.moves.isEmpty()) {
            table.addView(bookLabel("当前局面没有库招"));
            return;
        }
        if (!host.selfAnalysisMode && !controller.isWithinDuelBookLimit()) {
            table.addView(bookLabel("本局已超出难度的用库回合，以下为用库时的选取概率。"));
        }
        if (selectedSource == Source.LOCAL && controller.localSelection().isEmpty()) {
            table.addView(bookLabel("同招优先取导入库，多个导入库按文件名排序。同招共享概率。"));
        }
        if (loaded && (local.failed || cloud.failed)) {
            table.addView(bookLabel("另一来源查询失败，概率按当前可用招法计算。"));
        }
        table.addView(row("招法", "分数", "注释", "概率", true));
        int[] values = controller.distribution(fen, pool, strategy);
        Map<String, Integer> byStep = new HashMap<>();
        for (int i = 0; i < pool.size(); i++) byStep.put(pool.get(i).step, values[i]);
        Set<String> seen = new HashSet<>();
        String displayedFen = fen;
        for (BookMove entry : selected.moves) {
            if (!seen.add(entry.bookName + "/" + entry.step)) continue;
            String note = entry.note.isEmpty() ? "—" : entry.note;
            if (selectedSource == Source.LOCAL) note = entry.bookName + "\n" + note;
            Integer probability = byStep.get(entry.step);
            String notation = ChineseNotation.translate(board, entry.step, false);
            String score = entry.score == null ? (selectedSource == Source.CLOUD ? "??" : "—")
                    : entry.score.toString();
            String chance = loaded ? percent(probability == null ? 0 : probability) : "…";
            View moveRow = row(notation, score, note, chance, false);
            styleOutlinedAction(moveRow, 32);
            moveRow.setFocusable(true);
            moveRow.setOnClickListener(view -> playBookMove(view, displayedFen, entry.step));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = host.dp(2);
            table.addView(moveRow, params);
        }
    }

    private void styleOutlinedAction(View view, int minHeightDp) {
        int ink = bookTextColor;
        int border = Color.argb(95, Color.red(ink), Color.green(ink), Color.blue(ink));
        int ripple = Color.argb(36, Color.red(ink), Color.green(ink), Color.blue(ink));
        GradientDrawable outline = new GradientDrawable();
        outline.setColor(Color.TRANSPARENT);
        outline.setCornerRadius(host.dp(5));
        outline.setStroke(host.dp(1), border);

        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(host.dp(5));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), outline, mask));
        view.setMinimumHeight(host.dp(minHeightDp));
    }

    private void playBookMove(View row, String displayedFen, String step) {
        ChessBoardView current = host.boardView;
        if (table == null || row.getParent() != table || current == null
                || current.isEditMode() || !current.isInputEnabled()
                || !displayedFen.equals(OpeningBookController.position(current.getFen()))) return;
        Move move = Move.fromEngineStep(step);
        char piece = current.copyBoard()[move.fromRow][move.fromCol];
        if (XiangqiRules.isPiece(piece) && XiangqiRules.isRed(piece) == current.isRedToMove()) {
            current.playMove(move);
        }
    }

    private View row(String move, String score, String note, String probability, boolean header) {
        LinearLayout row = new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addCell(row, move, 1.15f, header);
        addCell(row, score, 0.75f, header);
        addCell(row, note, 1.8f, header);
        addCell(row, probability, 1.0f, header);
        return row;
    }

    private void addCell(LinearLayout row, String text, float weight, boolean header) {
        TextView cell = bookLabel(text);
        cell.setTextSize(12);
        cell.setPadding(host.dp(4), host.dp(2), host.dp(4), host.dp(2));
        if (header) cell.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        row.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight));
    }

    void showSettings() {
        LinearLayout form = column();
        form.setPadding(host.dp(16), host.dp(8), host.dp(16), host.dp(8));
        form.addView(label("该设置影响评测，自选，分析模式时使用的开局库。"));
        CheckBox local = new CheckBox(host);
        local.setText("使用本地开局库（含内置）");
        local.setChecked(controller.enabled(Source.LOCAL));
        form.addView(local);
        form.addView(label("查询的本地库"));
        Spinner book = new Spinner(host);
        ArrayAdapter<String> bookAdapter = new ArrayAdapter<>(host, android.R.layout.simple_spinner_item);
        bookAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        book.setAdapter(bookAdapter);
        form.addView(book);
        Button manage = new Button(host);
        manage.setText("管理导入的开局库");
        form.addView(manage);
        List<String> bookNames = new ArrayList<>();
        Runnable refreshBooks = () -> controller.names(names -> {
            int current = book.getSelectedItemPosition();
            String selection = current >= 0 && current < bookNames.size()
                    ? bookNames.get(current) : controller.localSelection();
            bookNames.clear();
            bookNames.add("");
            bookNames.addAll(names);
            bookAdapter.clear();
            bookAdapter.add("全部本地库");
            bookAdapter.addAll(names);
            book.setSelection(Math.max(0, bookNames.indexOf(selection)));
            manage.setEnabled(names.size() > 1);
        });
        manage.setEnabled(false);
        manage.setOnClickListener(view -> showImportedBooks(refreshBooks));
        refreshBooks.run();
        CheckBox cloud = new CheckBox(host);
        cloud.setText("使用云库");
        cloud.setChecked(controller.enabled(Source.CLOUD));
        form.addView(cloud);
        form.addView(label("招法来源"));
        Spinner priority = spinner("本地库优先", "云库优先", "随机");
        priority.setSelection(controller.preference().ordinal());
        form.addView(priority);
        form.addView(label("选取策略"));
        Spinner strategy = spinner("最高分随机", "最高胜率随机", "完全随机", "自定义概率");
        strategy.setSelection(controller.strategy().ordinal());
        form.addView(strategy);
        form.addView(label("随机来源合并两边候选并去重。"));
        ScrollView scroll = new ScrollView(host);
        scroll.addView(form);
        Runnable save = () -> {
            int selected = book.getSelectedItemPosition();
            String selection = selected >= 0 && selected < bookNames.size()
                    ? bookNames.get(selected) : controller.localSelection();
            controller.saveSettings(local.isChecked(), cloud.isChecked(),
                    priority.getSelectedItemPosition(), strategy.getSelectedItemPosition(), selection);
        };
        new AlertDialog.Builder(host).setTitle("开局库设置").setView(scroll)
                .setNeutralButton("导入 obk/xqb", (dialog, which) -> {
                    save.run();
                    controller.openImportPicker();
                })
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> save.run()).show();
    }

    private void showImportedBooks(Runnable refreshSettings) {
        controller.names(names -> {
            List<String> imported = new ArrayList<>(names);
            imported.remove(OpeningBookRepository.BUILT_IN);
            if (imported.isEmpty()) return;
            String[] items = imported.toArray(new String[0]);
            new AlertDialog.Builder(host).setTitle("选择要删除的开局库")
                    .setItems(items, (list, index) -> {
                        String name = items[index];
                        new AlertDialog.Builder(host).setMessage("删除导入的开局库「" + name + "」？")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("删除", (dialog, which) ->
                                        controller.deleteImported(name, deleted -> {
                                            if (deleted) refreshSettings.run();
                                        }))
                                .show();
                    }).setNegativeButton("关闭", null).show();
        });
    }

    private Spinner spinner(String... values) {
        Spinner spinner = new Spinner(host);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(host, android.R.layout.simple_spinner_item, values);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        return spinner;
    }

    private void showProbabilityEditor() {
        List<BookMove> pool = pool(Strategy.CUSTOM);
        if (local == null || cloud == null || pool.size() < 2) return;
        String editingFen = fen;
        ProbabilityEditor editor = new ProbabilityEditor(editingFen, pool, board);
        String saveLabel = controller.strategy() == Strategy.CUSTOM ? "保存" : "保存并启用自定义";
        new AlertDialog.Builder(host).setTitle("修改本局面选取概率").setView(editor.view)
                .setNegativeButton("取消", null)
                .setPositiveButton(saveLabel,
                        (dialog, which) -> controller.saveProbabilities(editingFen, pool, editor.values))
                .show();
    }

    private final class ProbabilityEditor {
        final ScrollView view = new ScrollView(host);
        final SeekBar[] bars;
        final TextView[] labels;
        final boolean[] locked;
        final CheckBox[] locks;
        int[] values;
        int[] baseline;

        ProbabilityEditor(String fen, List<BookMove> moves, char[][] board) {
            values = controller.distribution(fen, moves, Strategy.CUSTOM);
            bars = new SeekBar[moves.size()];
            labels = new TextView[moves.size()];
            locked = new boolean[moves.size()];
            locks = new CheckBox[moves.size()];
            LinearLayout rows = column();
            rows.setPadding(host.dp(10), host.dp(6), host.dp(10), host.dp(6));
            view.addView(rows);
            rows.addView(label("拖动时保留固定项，点百分比可精确输入。一键等概率会解除固定。"));
            Button equal = new Button(host);
            equal.setText("一键等概率");
            equal.setOnClickListener(view -> {
                values = BookProbabilities.distribution(moves, Strategy.UNIFORM, null);
                for (CheckBox lock : locks) lock.setChecked(false);
                baseline = null;
                updateBars();
            });
            rows.addView(equal);
            for (int i = 0; i < moves.size(); i++) {
                addProbabilityRow(rows, i, ChineseNotation.translate(board, moves.get(i).step, false));
            }
            updateBars();
        }

        private void addProbabilityRow(LinearLayout rows, int index, String move) {
            LinearLayout row = new LinearLayout(host);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = label(move);
            row.addView(name, new LinearLayout.LayoutParams(host.dp(72), -2));
            SeekBar bar = new SeekBar(host);
            bars[index] = bar;
            bar.setContentDescription(move + "选取概率");
            bar.setMax(BookProbabilities.TOTAL);
            row.addView(bar, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView value = label("");
            labels[index] = value;
            value.setGravity(Gravity.CENTER);
            value.setMinHeight(host.dp(40));
            value.setOnClickListener(view -> enterExactValue(index, move));
            row.addView(value, new LinearLayout.LayoutParams(host.dp(66), -2));
            CheckBox lock = new CheckBox(host);
            locks[index] = lock;
            lock.setContentDescription("固定" + move + "的概率");
            lock.setOnCheckedChangeListener((button, checked) -> {
                locked[index] = checked;
                baseline = null;
                updateBars();
            });
            row.addView(lock);
            rows.addView(row, new LinearLayout.LayoutParams(-1, -2));
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onStartTrackingTouch(SeekBar seekBar) { baseline = values; }
                @Override public void onStopTrackingTouch(SeekBar seekBar) { baseline = null; }
                @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (!fromUser) return;
                    values = BookProbabilities.adjust(baseline == null ? values : baseline,
                            locked, index, progress);
                    updateBars();
                }
            });
        }

        private void enterExactValue(int index, String move) {
            if (!bars[index].isEnabled()) return;
            EditText input = new EditText(host);
            input.setSingleLine(true);
            input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            input.setText(percent(values[index]).replace("%", ""));
            input.setSelectAllOnFocus(true);
            int maximum = BookProbabilities.maxFor(values, locked, index);
            AlertDialog dialog = new AlertDialog.Builder(host).setTitle(move + "的概率")
                    .setMessage("可输入 0 至 " + percent(maximum))
                    .setView(input).setNegativeButton("取消", null).setPositiveButton("应用", null).create();
            dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener(view -> {
                        try {
                            int requested = new BigDecimal(input.getText().toString().trim())
                                    .movePointRight(2).intValueExact();
                            if (requested < 0 || requested > maximum) throw new NumberFormatException();
                            values = BookProbabilities.adjust(values, locked, index, requested);
                            updateBars();
                            dialog.dismiss();
                        } catch (ArithmeticException | NumberFormatException error) {
                            input.setError("请输入范围内的数值，最多两位小数");
                        }
                    }));
            dialog.show();
        }

        private void updateBars() {
            int free = 0;
            for (boolean value : locked) if (!value) free++;
            for (int i = 0; i < bars.length; i++) {
                bars[i].setEnabled(free > 1 && !locked[i]);
                if (bars[i].getProgress() != values[i]) bars[i].setProgress(values[i]);
                String value = percent(values[i]);
                if (!value.contentEquals(labels[i].getText())) labels[i].setText(value);
            }
        }
    }

    private static String percent(int weight) {
        if (weight % 100 == 0) return (weight / 100) + "%";
        int fraction = weight % 100;
        return (weight / 100) + (fraction < 10 ? ".0" : ".") + fraction + "%";
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView bookLabel(String text) {
        TextView view = label(text);
        view.setTextColor(bookTextColor);
        return view;
    }

    private TextView label(String text) {
        TextView view = new TextView(host);
        view.setText(text);
        view.setTextSize(13);
        view.setPadding(host.dp(4), host.dp(3), host.dp(4), host.dp(3));
        return view;
    }
}
