package cn.zengsiyuan.musicplayer.video;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Finds and parses subtitle files that live next to a video file.
 *
 * <p>Supported: SubRip (.srt), SubStation Alpha (.ass/.ssa), WebVTT (.vtt) and
 * the JSON subtitle that the Bilibili client stores as {@code subtitle.json}
 * ({"body":[{"from":1.0,"to":3.0,"content":"..."}]}).</p>
 */
final class SubtitleLoader {

    static final class Cue {
        final long startMs;
        final long endMs;
        final String text;

        Cue(long startMs, long endMs, String text) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.text = text;
        }
    }

    private static final Pattern ASS_TAG = Pattern.compile("\\{[^}]*\\}");
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]*>");
    private static final Pattern SRT_TIME = Pattern.compile(
            "(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})");

    private SubtitleLoader() {
    }

    static boolean isSubtitleFile(String name) {
        String ext = extension(name);
        return "srt".equals(ext) || "ass".equals(ext) || "ssa".equals(ext)
                || "vtt".equals(ext) || "json".equals(ext);
    }

    /** Picks the subtitle that belongs to {@code video}, or {@code null}. */
    static File locate(File video) {
        if (video == null) {
            return null;
        }
        File dir = video.getParentFile();
        if (dir == null || !dir.isDirectory()) {
            return null;
        }
        String base = stem(video.getName()).toLowerCase(Locale.ROOT);
        File best = scanDirectory(dir, base);
        if (best != null) {
            return best;
        }
        // some downloaders keep subtitles in a sibling "Subs" folder
        for (String name : new String[]{"Subs", "subs", "Subtitles", "subtitles"}) {
            File sub = new File(dir, name);
            if (sub.isDirectory()) {
                best = scanDirectory(sub, base);
                if (best != null) {
                    return best;
                }
            }
        }
        return null;
    }

    private static File scanDirectory(File dir, String base) {
        File[] files = dir.listFiles();
        if (files == null) {
            return null;
        }
        File best = null;
        int bestRank = Integer.MAX_VALUE;
        for (File file : files) {
            if (file == null || !file.isFile()) {
                continue;
            }
            String name = file.getName();
            if (!isSubtitleFile(name)) {
                continue;
            }
            String s = stem(name).toLowerCase(Locale.ROOT);
            int rank;
            if (s.equals(base)) {
                rank = 0;
            } else if (s.startsWith(base + ".")) {
                // "xxx.zh-CN.ass", "xxx.chs.srt" style siblings
                rank = 1;
            } else if ("subtitle".equals(s) || "danmaku_subtitle".equals(s)) {
                // Bilibili download folder keeps its subtitle as subtitle.json
                rank = 2;
            } else {
                continue;
            }
            if (rank < bestRank || (rank == bestRank && preferred(file, best))) {
                best = file;
                bestRank = rank;
            }
        }
        return best;
    }

    private static boolean preferred(File candidate, File current) {
        if (current == null) {
            return true;
        }
        return weight(candidate) > weight(current);
    }

    private static int weight(File file) {
        String ext = extension(file.getName());
        if ("ass".equals(ext) || "ssa".equals(ext)) {
            return 3;
        }
        if ("srt".equals(ext)) {
            return 2;
        }
        if ("vtt".equals(ext)) {
            return 1;
        }
        return 0;
    }

    static List<Cue> parse(File file) {
        if (file == null || !file.isFile() || file.length() <= 0) {
            return Collections.emptyList();
        }
        String text = readText(file);
        if (text == null || text.length() == 0) {
            return Collections.emptyList();
        }
        String ext = extension(file.getName());
        List<Cue> cues;
        if ("ass".equals(ext) || "ssa".equals(ext)) {
            cues = parseAss(text);
        } else if ("vtt".equals(ext)) {
            cues = parseTimed(text);
        } else if ("json".equals(ext)) {
            cues = parseJson(text);
        } else {
            cues = parseTimed(text);
        }
        Collections.sort(cues, new java.util.Comparator<Cue>() {
            @Override
            public int compare(Cue a, Cue b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        return cues;
    }

    // ------------------------------------------------------------------ ASS

    private static List<Cue> parseAss(String text) {
        List<Cue> out = new ArrayList<>();
        String[] lines = text.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (!line.regionMatches(true, 0, "Dialogue:", 0, 9)) {
                continue;
            }
            String rest = line.substring(9).trim();
            String[] parts = rest.split(",", 10);
            if (parts.length < 10) {
                continue;
            }
            long start = parseAssTime(parts[1]);
            long end = parseAssTime(parts[2]);
            if (start < 0 || end <= start) {
                continue;
            }
            String body = cleanAssText(parts[9]);
            if (body.length() == 0) {
                continue;
            }
            out.add(new Cue(start, end, body));
        }
        return out;
    }

    private static long parseAssTime(String value) {
        if (value == null) {
            return -1;
        }
        String v = value.trim();
        // 0:00:01.20  /  0:00:01.20  /  00:00:01.20
        try {
            int firstColon = v.indexOf(':');
            if (firstColon <= 0) {
                return -1;
            }
            int secondColon = v.indexOf(':', firstColon + 1);
            if (secondColon <= 0) {
                return -1;
            }
            int hours = Integer.parseInt(v.substring(0, firstColon).trim());
            int minutes = Integer.parseInt(v.substring(firstColon + 1, secondColon).trim());
            String secPart = v.substring(secondColon + 1).trim();
            int dot = secPart.indexOf('.');
            int seconds;
            int fraction;
            if (dot >= 0) {
                seconds = Integer.parseInt(secPart.substring(0, dot).trim());
                String frac = secPart.substring(dot + 1).trim();
                while (frac.length() < 2) {
                    frac = frac + "0";
                }
                fraction = Integer.parseInt(frac.substring(0, 2));
            } else {
                seconds = Integer.parseInt(secPart);
                fraction = 0;
            }
            return ((hours * 3600L + minutes * 60L + seconds) * 1000L) + fraction * 10L;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String cleanAssText(String body) {
        String s = ASS_TAG.matcher(body).replaceAll("");
        s = s.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ");
        s = s.replace("\\", "");
        return s.trim();
    }

    // ------------------------------------------------------------ SRT / VTT

    private static List<Cue> parseTimed(String text) {
        List<Cue> out = new ArrayList<>();
        String[] lines = text.replace("\uFEFF", "").split("\\r?\\n");
        long start = -1;
        long end = -1;
        StringBuilder body = new StringBuilder();
        for (String raw : lines) {
            String line = raw.trim();
            Matcher matcher = SRT_TIME.matcher(line);
            if (matcher.find()) {
                if (start >= 0 && body.length() > 0) {
                    addCue(out, start, end, body.toString());
                }
                start = toMillis(matcher.group(1), matcher.group(2), matcher.group(3), matcher.group(4));
                end = toMillis(matcher.group(5), matcher.group(6), matcher.group(7), matcher.group(8));
                body.setLength(0);
                continue;
            }
            if (line.length() == 0) {
                if (start >= 0 && body.length() > 0) {
                    addCue(out, start, end, body.toString());
                    start = -1;
                    body.setLength(0);
                }
                continue;
            }
            if (line.matches("^\\d+$")) {
                continue;
            }
            if (line.startsWith("WEBVTT") || line.startsWith("NOTE") || line.startsWith("STYLE")) {
                continue;
            }
            if (start >= 0) {
                if (body.length() > 0) {
                    body.append('\n');
                }
                body.append(line);
            }
        }
        if (start >= 0 && body.length() > 0) {
            addCue(out, start, end, body.toString());
        }
        return out;
    }

    private static void addCue(List<Cue> out, long start, long end, String raw) {
        String body = HTML_TAG.matcher(raw).replaceAll("").trim();
        if (body.length() == 0) {
            return;
        }
        if (end <= start) {
            end = start + 1500L;
        }
        out.add(new Cue(start, end, body));
    }

    private static long toMillis(String h, String m, String s, String ms) {
        try {
            long hours = Long.parseLong(h);
            long minutes = Long.parseLong(m);
            long seconds = Long.parseLong(s);
            long millis = Long.parseLong(ms);
            if (ms.length() == 1) {
                millis *= 100;
            } else if (ms.length() == 2) {
                millis *= 10;
            }
            return ((hours * 3600L + minutes * 60L + seconds) * 1000L) + millis;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    // ---------------------------------------------------- Bilibili subtitle

    private static List<Cue> parseJson(String text) {
        List<Cue> out = new ArrayList<>();
        try {
            JSONObject root = new JSONObject(text);
            JSONArray body = root.optJSONArray("body");
            if (body == null) {
                return out;
            }
            for (int i = 0; i < body.length(); i++) {
                JSONObject line = body.optJSONObject(i);
                if (line == null) {
                    continue;
                }
                double from = line.optDouble("from", -1);
                double to = line.optDouble("to", -1);
                String content = line.optString("content", "");
                if (from < 0 || content.length() == 0) {
                    continue;
                }
                long start = Math.round(from * 1000d);
                long end = to > from ? Math.round(to * 1000d) : start + 2000L;
                out.add(new Cue(start, end, content.trim()));
            }
        } catch (Throwable ignored) {
            // not a bilibili subtitle
        }
        return out;
    }

    // -------------------------------------------------------------- helpers

    private static String readText(File file) {
        byte[] raw = readBytes(file);
        if (raw == null || raw.length == 0) {
            return null;
        }
        String utf8 = strictDecode(raw, Charset.forName("UTF-8"));
        if (utf8 != null) {
            return utf8;
        }
        String gbk = strictDecode(raw, Charset.forName("GBK"));
        if (gbk != null) {
            return gbk;
        }
        return new String(raw, Charset.forName("UTF-8"));
    }

    private static String strictDecode(byte[] raw, Charset charset) {
        try {
            CharsetDecoder decoder = charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return decoder.decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException e) {
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] readBytes(File file) {
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(file.length(), 4 * 1024 * 1024L));
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    // ignore
                }
            }
        }
    }

    private static String stem(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
