package com.tyl.xiangqi.ndxq.book;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.system.Os;
import android.util.Log;

import com.tyl.xiangqi.ndxq.BuildConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 本地文件和 SQLite 连接仅由同一个后台线程访问。 */
final class LocalBooks implements AutoCloseable {
    private final Context context;
    private final File importDirectory;
    private final File builtIn;
    private final android.content.SharedPreferences assetState;
    private final Map<String, ObkBook> obkBooks = new LinkedHashMap<>();
    private final Map<String, XqbBook> xqbBooks = new LinkedHashMap<>();

    LocalBooks(Context context) {
        this.context = context;
        File booksDirectory = new File(context.getFilesDir(), "books");
        importDirectory = new File(booksDirectory, "imported");
        builtIn = new File(booksDirectory, "rp/book.obk");
        assetState = context.getSharedPreferences("opening_book_assets", Context.MODE_PRIVATE);
    }

    void prepare() throws Exception {
        if (builtIn.isFile() && assetState.getInt("version", -1) == BuildConfig.VERSION_CODE) return;
        try (InputStream source = context.getAssets().open("books/rp/book.obk")) {
            copyAndInstall(source, builtIn, false);
            assetState.edit().putInt("version", BuildConfig.VERSION_CODE).apply();
        }
    }

    List<BookMove> query(String fen, String selection) throws Exception {
        List<BookMove> moves = new ArrayList<>();
        Exception failure = null;
        boolean opened = false;
        // 导入库按文件名排列，重复着法优先使用导入库中的资料。
        List<File> files = importedFiles();
        if (selection.isEmpty() || OpeningBookRepository.BUILT_IN.equals(selection)) {
            files.add(builtIn);
        }
        if (!selection.isEmpty()) {
            for (int i = files.size() - 1; i >= 0; i--) {
                File file = files.get(i);
                String name = file.equals(builtIn) ? OpeningBookRepository.BUILT_IN : file.getName();
                if (!selection.equals(name)) files.remove(i);
            }
        }
        for (File file : files) {
            try {
                boolean internal = file.equals(builtIn);
                if (internal) prepare();
                String name = internal ? OpeningBookRepository.BUILT_IN : file.getName();
                String path = file.getAbsolutePath();
                if (file.getName().toLowerCase(Locale.ROOT).endsWith(".xqb")) {
                    XqbBook book = xqbBooks.get(path);
                    if (book == null) {
                        book = new XqbBook(file);
                        xqbBooks.put(path, book);
                    }
                    moves.addAll(book.query(fen, name));
                } else {
                    ObkBook book = obkBooks.get(path);
                    if (book == null) {
                        book = new ObkBook();
                        book.configure(path, name, false);
                        if (!book.load()) throw new IOException(book.getLastMessage());
                        obkBooks.put(path, book);
                    }
                    for (ObkBook.Candidate candidate : book.query(fen).candidates) {
                        moves.add(new BookMove(candidate.move, candidate.score,
                                BookMove.winRate(candidate.win, candidate.draw, candidate.lost),
                                candidate.comment, name));
                    }
                }
                opened = true;
            } catch (Exception error) {
                failure = error;
                Log.w("OpeningBook", "读取开局库失败 " + file.getName(), error);
            }
        }
        if (!opened && failure != null) throw failure;
        return moves;
    }

    List<String> names() {
        List<String> names = new ArrayList<>();
        names.add(OpeningBookRepository.BUILT_IN);
        for (File file : importedFiles()) names.add(file.getName());
        return names;
    }

    String importFile(Uri uri) throws Exception {
        String name;
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            name = cursor != null && cursor.moveToFirst() ? cursor.getString(0) : null;
        }
        if (name == null) name = uri.getLastPathSegment();
        if (!isImportName(name)) {
            throw new IOException("请选择 .obk 或 .xqb 文件");
        }
        File target = new File(importDirectory, name);
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法打开所选文件");
            copyAndInstall(in, target, true);
        }
        closeImported(target);
        return name;
    }

    void deleteImported(String name) throws IOException {
        if (!isImportName(name)) throw new IOException("只能删除导入的开局库");
        File file = new File(importDirectory, name);
        closeImported(file);
        if (file.exists() && !file.delete()) throw new IOException("无法删除所选开局库");
    }

    private void closeImported(File file) {
        String path = file.getAbsolutePath();
        ObkBook obk = obkBooks.remove(path);
        if (obk != null) obk.close();
        XqbBook xqb = xqbBooks.remove(path);
        if (xqb != null) xqb.close();
    }

    private static boolean isImportName(String name) {
        return isBookName(name) && name.indexOf('/') < 0 && name.indexOf(92) < 0
                && name.indexOf(0) < 0 && !name.startsWith(".");
    }

    private List<File> importedFiles() {
        File[] files = importDirectory.listFiles(file -> file.isFile() && isBookName(file.getName()));
        List<File> result = new ArrayList<>();
        if (files != null) {
            Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
            result.addAll(Arrays.asList(files));
        }
        return result;
    }

    private static boolean isBookName(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".obk") || lower.endsWith(".xqb");
    }

    private static void copyAndInstall(InputStream in, File target, boolean validate) throws Exception {
        File directory = target.getParentFile();
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("无法创建开局库目录");
        File pending = File.createTempFile("book-", ".tmp", directory);
        try {
            try (FileOutputStream out = new FileOutputStream(pending)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                out.getFD().sync();
            }
            if (validate) {
                if (target.getName().toLowerCase(Locale.ROOT).endsWith(".xqb")) {
                    try (XqbBook ignored = new XqbBook(pending)) {
                        // 构造时检查棋种、版本和表结构。
                    }
                } else {
                    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(pending.getAbsolutePath(),
                            null, SQLiteDatabase.OPEN_READONLY);
                         Cursor cursor = db.rawQuery(
                             "SELECT vkey,vmove,vscore,vwin,vdraw,vlost,vvalid,vmemo FROM bhobk LIMIT 0", null)) {
                        cursor.getCount();
                    }
                }
            }
            // 在同一目录原子替换，校验失败时原文件仍可用。
            Os.rename(pending.getAbsolutePath(), target.getAbsolutePath());
        } finally {
            if (pending.exists() && !pending.delete()) Log.w("OpeningBook", "无法清理导入临时文件");
        }
    }

    @Override public void close() {
        for (ObkBook book : obkBooks.values()) book.close();
        for (XqbBook book : xqbBooks.values()) book.close();
        obkBooks.clear();
        xqbBooks.clear();
    }
}
