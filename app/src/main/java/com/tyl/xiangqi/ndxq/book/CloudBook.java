package com.tyl.xiangqi.ndxq.book;

import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CloudBook {
    private static final String ENDPOINT = "http://www.chessdb.cn/chessdb.php";
    private static final Pattern FIELD = Pattern.compile("(?:^|,)([a-z]+):");

    List<BookMove> query(String fen) throws IOException {
        // 使用云库默认的学习模式。learn=0 会让部分招法只返回占位分数和注释。
        URL url = new URL(ENDPOINT + "?action=queryall&board="
                + URLEncoder.encode(fen, "UTF-8"));
        long deadline = SystemClock.elapsedRealtime() + 1800L;
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(850);
        connection.setReadTimeout(850);
        try {
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("云库服务暂不可用");
            }
            try (InputStream in = connection.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (SystemClock.elapsedRealtime() > deadline) throw new IOException("云库查询超时");
                    if (out.size() + count > 128 * 1024) throw new IOException("云库响应过大");
                    out.write(buffer, 0, count);
                }
                return parse(new String(out.toByteArray(), StandardCharsets.UTF_8).trim());
            }
        } finally {
            connection.disconnect();
        }
    }

    private List<BookMove> parse(String response) throws IOException {
        List<BookMove> result = new ArrayList<>();
        if ("unknown".equals(response) || "checkmate".equals(response)
                || "stalemate".equals(response)) return result;
        for (String row : response.split("\\|")) {
            Matcher fields = FIELD.matcher(row);
            String step = "";
            Integer score = null;
            double winRate = Double.NaN;
            String note = "";
            boolean hasField = fields.find();
            while (hasField) {
                String name = fields.group(1);
                int start = fields.end();
                hasField = fields.find();
                String value = row.substring(start, hasField ? fields.start() : row.length()).trim();
                switch (name) {
                    case "move": step = value; break;
                    case "score":
                        try { score = Integer.valueOf(value); } catch (NumberFormatException ignored) {}
                        break;
                    case "winrate":
                        try {
                            double percent = Double.parseDouble(value);
                            if (percent >= 0 && percent <= 100) winRate = percent / 100d;
                        } catch (NumberFormatException ignored) {}
                        break;
                    case "note": note = value; break;
                    default: break;
                }
            }
            if (step.matches("[a-i][0-9][a-i][0-9]")) {
                result.add(new BookMove(step, score, winRate, note, "云库"));
            }
        }
        if (result.isEmpty()) throw new IOException("云库未返回有效数据");
        return result;
    }
}
