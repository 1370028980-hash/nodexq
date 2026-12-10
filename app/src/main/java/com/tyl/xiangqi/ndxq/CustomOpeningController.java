package com.tyl.xiangqi.ndxq;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputFilter;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.tyl.xiangqi.ndxq.core.Move;
import com.tyl.xiangqi.ndxq.core.XiangqiRules;
import com.tyl.xiangqi.ndxq.ui.ChessBoardView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class CustomOpeningController {
    interface Start { void fromFen(String fen); }

    private final MainActivity host;

    CustomOpeningController(MainActivity host) {
        this.host = host;
    }

    private SharedPreferences preferences() {
        return host.getSharedPreferences("custom_openings", Context.MODE_PRIVATE);
    }

    private static final class Position {
        final String id;
        final String name;
        final String fen;

        Position(String id, String name, String fen) {
            this.id = id;
            this.name = name;
            this.fen = fen;
        }
    }

    void showPicker(Start start, Runnable resume, String resumeLabel) {
        List<Position> positions = readPositions();
        LinearLayout content = column();
        content.setPadding(host.dp(14), host.dp(8), host.dp(14), host.dp(12));
        ScrollView scroll = new ScrollView(host);
        scroll.addView(content);
        AlertDialog dialog = new AlertDialog.Builder(host).setTitle("自定义开局")
                .setView(scroll).setNegativeButton("关闭", null).create();
        if (resume != null) {
            Button resumeButton = button(resumeLabel);
            resumeButton.setOnClickListener(view -> {
                dialog.dismiss();
                resume.run();
            });
            content.addView(resumeButton);
        }
        if (positions.isEmpty()) {
            TextView empty = new TextView(host);
            empty.setText("还没有保存的局面");
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, host.dp(16), 0, host.dp(12));
            content.addView(empty);
        }
        Runnable reopen = () -> showPicker(start, resume, resumeLabel);
        Button add = button("新建局面");
        add.setTextColor(host.highlightTextColor());
        host.setRoundedBackground(add, host.highlightColor(), 8, android.graphics.Color.TRANSPARENT);
        add.setOnClickListener(view -> {
            dialog.dismiss();
            showEditor(null, reopen);
        });
        content.addView(add, new LinearLayout.LayoutParams(-1, host.dp(46)));

        for (Position position : positions) {
            LinearLayout row = new LinearLayout(host);
            row.setGravity(Gravity.CENTER_VERTICAL);
            Button item = button(position.name);
            item.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            item.setOnClickListener(view -> {
                dialog.dismiss();
                start.fromFen(position.fen);
            });
            row.addView(item, new LinearLayout.LayoutParams(0, -2, 1f));
            Button edit = button("编辑");
            edit.setOnClickListener(view -> {
                dialog.dismiss();
                showEditor(position, reopen);
            });
            row.addView(edit, new LinearLayout.LayoutParams(-2, -2));
            Button delete = button("删除");
            delete.setOnClickListener(view -> new AlertDialog.Builder(host)
                    .setMessage("删除局面「" + position.name + "」？")
                    .setNegativeButton("取消", null).setPositiveButton("删除", (confirm, which) -> {
                        List<Position> updated = readPositions();
                        int index = indexOf(updated, position.id);
                        if (index >= 0) updated.remove(index);
                        writePositions(updated);
                        dialog.dismiss();
                        reopen.run();
                    }).show());
            row.addView(delete, new LinearLayout.LayoutParams(-2, -2));
            content.addView(row);
        }
        dialog.show();
    }

    private void showEditor(Position existing, Runnable reopen) {
        Dialog dialog = new Dialog(host);
        dialog.setTitle(existing == null ? "新建局面" : "编辑局面");
        ScrollView scroll = new ScrollView(host);
        scroll.setFillViewport(true);
        LinearLayout content = column();
        content.setPadding(host.dp(6), host.dp(4), host.dp(6), host.dp(8));
        scroll.addView(content);
        ChessBoardView board = new ChessBoardView(host, false);
        host.applyCurrentSkinToBoard(board, false);
        board.setBoardFromFen(existing == null ? MainActivity.START_FEN : existing.fen);
        board.setEditMode(true);
        board.setShowCoordinate(true);
        ManualEditorController editor = new ManualEditorController(host, board,
                () -> board.setReversed(!board.isReversed()), save -> {
                    if (!save) {
                        dialog.dismiss();
                        return;
                    }
                    String error = OpeningPositionValidator.validateForPlay(board.copyBoard(), board.isRedToMove());
                    if (error != null) {
                        new AlertDialog.Builder(host).setMessage(error).setPositiveButton("确认", null).show();
                        return;
                    }
                    showNameDialog(existing, board.getFen(), dialog);
                });
        board.setOnLongClickListener(view -> {
            showClipboardMenu(board, editor);
            return true;
        });
        board.setListener(new ChessBoardView.Listener() {
            @Override public void onMoveMade(Move move, char moved, char captured, String fen, boolean red) {}
            @Override public void onMessage(String message) {}
            @Override public void onEditBoardChanged() { editor.onBoardChanged(); }
        });
        content.addView(board, new LinearLayout.LayoutParams(-1, -2));
        content.addView(editor.buildPanel(), new LinearLayout.LayoutParams(-1, -2));
        dialog.setContentView(scroll);
        dialog.setOnDismissListener(ignored -> {
            if (!host.isFinishing() && !host.isDestroyed()) reopen.run();
        });
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setLayout(-1, -1);
    }

    private void showNameDialog(Position existing, String fen, Dialog editor) {
        EditText name = new EditText(host);
        name.setSingleLine(true);
        name.setHint("局面名称");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(50)});
        if (existing != null) name.setText(existing.name);
        AlertDialog naming = new AlertDialog.Builder(host).setTitle("保存局面")
                .setView(name).setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        naming.setOnShowListener(ignored -> naming.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String title = name.getText().toString().trim();
                    if (title.isEmpty()) {
                        name.setError("请输入局面名称");
                        return;
                    }
                    List<Position> positions = readPositions();
                    String id = existing == null ? UUID.randomUUID().toString() : existing.id;
                    for (Position other : positions) {
                        if (!other.id.equals(id) && title.equals(other.name)) {
                            name.setError("已有同名局面");
                            return;
                        }
                    }
                    Position updated = new Position(id, title, fen);
                    int index = indexOf(positions, id);
                    if (index < 0) positions.add(updated);
                    else positions.set(index, updated);
                    writePositions(positions);
                    naming.dismiss();
                    editor.dismiss();
                }));
        naming.show();
    }

    private void showClipboardMenu(ChessBoardView board, ManualEditorController editor) {
        new AlertDialog.Builder(host).setItems(new String[]{"复制局面", "粘贴局面"}, (dialog, which) -> {
            if (which == 0) host.copyToClipboard("局面 FEN", board.getFen());
            else pastePosition(board, editor);
        }).show();
    }

    private void pastePosition(ChessBoardView board, ManualEditorController editor) {
        ClipboardManager clipboard = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData data = clipboard == null ? null : clipboard.getPrimaryClip();
        if (data == null || data.getItemCount() == 0 || data.getItemAt(0).getText() == null) {
            toast("剪贴板中没有局面 FEN");
            return;
        }
        String text = data.getItemAt(0).getText().toString().trim();
        if (text.toLowerCase(Locale.ROOT).startsWith("fen ")) text = text.substring(4).trim();
        String[] fields = text.split("\\s+");
        try {
            if (fields.length != 1 && fields.length != 2 && fields.length != 6) {
                throw new IllegalArgumentException();
            }
            String fullFen = host.normalizeFen(text);
            if (fields.length >= 2 && !fields[1].matches("(?i)[wbr]")) {
                throw new IllegalArgumentException();
            }
            XiangqiRules.fromFen(fullFen);
            board.setBoardFromFen(fullFen);
            editor.onBoardChanged();
        } catch (IllegalArgumentException error) {
            toast("剪贴板中的局面 FEN 格式不正确");
        }
    }

    private List<Position> readPositions() {
        List<Position> positions = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(preferences().getString("positions", "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id");
                String name = item.optString("name");
                String fen = item.optString("fen");
                if (!id.isEmpty() && !name.isEmpty() && !fen.isEmpty()) {
                    positions.add(new Position(id, name, fen));
                }
            }
        } catch (JSONException error) {
            host.appendLog("无法读取自定义局面：" + error.getMessage() + "。\n");
        }
        return positions;
    }

    private void writePositions(List<Position> positions) {
        JSONArray array = new JSONArray();
        try {
            for (Position position : positions) {
                array.put(new JSONObject().put("id", position.id).put("name", position.name)
                        .put("fen", position.fen));
            }
        } catch (JSONException error) {
            throw new IllegalStateException(error);
        }
        preferences().edit().putString("positions", array.toString()).apply();
    }

    private int indexOf(List<Position> positions, String id) {
        for (int i = 0; i < positions.size(); i++) {
            if (positions.get(i).id.equals(id)) return i;
        }
        return -1;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private Button button(String text) {
        Button button = new Button(host);
        button.setText(text);
        button.setAllCaps(false);
        return button;
    }

    private void toast(String message) {
        Toast.makeText(host, message, Toast.LENGTH_SHORT).show();
    }
}
