package cn.zengsiyuan.musicplayer.mv;

import android.content.Context;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Sidecar lyrics for the now-playing screen.
 *
 * <p>The app itself only understands subtitle tracks for videos, so an audio
 * file never showed a single line of text. This loader looks for a file with the
 * same base name next to the song ({@code song.lrc}, {@code song.srt}) and turns
 * it into a time-indexed list the player can highlight while it plays.</p>
 */
public final class Lyrics {

    public static final Lyrics EMPTY = new Lyrics(new long[0], new String[0], "");

    private static final long MAX_BYTES = 1024L * 1024L;
    private static final String[] EXTENSIONS = {"lrc", "LRC", "srt", "SRT", "txt", "TXT"};

    public final long[] times;
    public final String[] texts;
    /** File name the lyrics came from, empty when nothing was found. */
    public final String source;

    private Lyrics(long[] times, String[] texts, String source) {
        this.times = times;
        this.texts = texts;
        this.source = source;
    }

    public boolean hasText() {
        return times.length > 0;
    }

    /** Index of the line that should be highlighted at {@code positionMs}. */
    public int index(long positionMs) {
        if (times.length == 0) {
            return -1;
        }
        int low = 0;
        int high = times.length - 1;
        int found = -1;
        while (low <= high) {
            int mid = (low + high) >>> 1;
            if (times[mid] <= positionMs) {
                found = mid;
                low = mid + 1;
            } else {
                high = mid - 1;
            }
        }
        return found;
    }

    // ------------------------------------------------------------------- load

    public static Lyrics load(Context context, String uriString) {
        File file = sidecar(context, uriString);
        if (file == null) {
            return EMPTY;
        }
        String raw = read(file);
        if (raw == null || raw.trim().isEmpty()) {
            return EMPTY;
        }
        String name = file.getName().toLowerCase(java.util.Locale.ROOT);
        Lyrics parsed = name.endsWith(".srt") ? parseSrt(raw, file.getName())
                : parseLrc(raw, file.getName());
        return parsed;
    }

    private static File sidecar(Context context, String uriString) {
        if (uriString == null || uriString.isEmpty()) {
            return null;
        }
        String path = null;
        try {
            path = MetaStore.resolvePath(context, uriString);
        } catch (Throwable ignored) {
            path = null;
        }
        if (path == null || path.isEmpty()) {
            try {
                Uri uri = Uri.parse(uriString);
                if ("file".equals(uri.getScheme())) {
                    path = uri.getPath();
                }
            } catch (Throwable ignored) {
                // not a file uri
            }
        }
        if (path == null || path.isEmpty() || path.startsWith("content:")) {
            return null;
        }
        File audio = new File(path);
        File dir = audio.getParentFile();
        if (dir == null || !dir.isDirectory()) {
            return null;
        }
        String name = audio.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        for (String extension : EXTENSIONS) {
            File candidate = new File(dir, base + "." + extension);
            if (candidate.isFile() && candidate.length() > 0 && candidate.length() < MAX_BYTES) {
                return candidate;
            }
        }
        return null;
    }

    private static String read(File file) {
        try {
            InputStream in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                if (out.size() > MAX_BYTES) {
                    break;
                }
            }
            in.close();
            byte[] data = out.toByteArray();
            return decode(data);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** UTF-8 when it is valid, GB18030 otherwise — Chinese lyric files are a mix. */
    private static String decode(byte[] data) {
        try {
            return Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException ignored) {
            try {
                return new String(data, Charset.forName("GB18030"));
            } catch (Throwable second) {
                return new String(data);
            }
        } catch (Throwable ignored) {
            return new String(data);
        }
    }

    // ------------------------------------------------------------------ parse

    private static Lyrics parseLrc(String raw, String source) {
        List<long[]> stamps = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        long offset = 0L;

        String[] rows = raw.split("\r\n|\n|\r");
        for (String row : rows) {
            String line = row.trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("[offset:")) {
                offset = number(line.substring(8, Math.max(8, line.length() - 1)), 0L);
                continue;
            }
            List<Long> found = new ArrayList<>();
            int cursor = 0;
            while (cursor < line.length() && line.charAt(cursor) == '[') {
                int close = line.indexOf(']', cursor);
                if (close < 0) {
                    break;
                }
                String tag = line.substring(cursor + 1, close);
                long stamp = tagToMillis(tag);
                if (stamp < 0) {
                    break;
                }
                found.add(stamp);
                cursor = close + 1;
            }
            if (found.isEmpty()) {
                continue;
            }
            String text = line.substring(cursor).trim();
            for (Long stamp : found) {
                stamps.add(new long[]{stamp + offset, lines.size()});
                lines.add(text);
            }
        }
        return build(stamps, lines, source);
    }

    private static long tagToMillis(String tag) {
        int colon = tag.indexOf(':');
        if (colon <= 0) {
            return -1L;
        }
        String minutes = tag.substring(0, colon);
        String rest = tag.substring(colon + 1);
        String seconds;
        String fraction = "";
        int dot = rest.indexOf('.');
        if (dot < 0) {
            dot = rest.indexOf(':');
        }
        if (dot >= 0) {
            seconds = rest.substring(0, dot);
            fraction = rest.substring(dot + 1);
        } else {
            seconds = rest;
        }
        if (!isDigits(minutes) || !isDigits(seconds)) {
            return -1L;
        }
        long sec = Long.parseLong(seconds);
        long millis = 0L;
        if (!fraction.isEmpty() && isDigits(fraction)) {
            if (fraction.length() == 1) {
                millis = Long.parseLong(fraction) * 100L;
            } else if (fraction.length() == 2) {
                millis = Long.parseLong(fraction) * 10L;
            } else {
                millis = Long.parseLong(fraction.substring(0, 3));
            }
        }
        return Long.parseLong(minutes) * 60000L + sec * 1000L + millis;
    }

    private static Lyrics parseSrt(String raw, String source) {
        List<long[]> stamps = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        String[] rows = raw.split("\r\n|\n|\r");
        for (int i = 0; i < rows.length; i++) {
            String row = rows[i].trim();
            if (!row.contains("-->")) {
                continue;
            }
            int arrow = row.indexOf("-->");
            long start = srtTime(row.substring(0, arrow).trim());
            if (start < 0) {
                continue;
            }
            StringBuilder text = new StringBuilder();
            for (int j = i + 1; j < rows.length; j++) {
                String body = rows[j].trim();
                if (body.isEmpty()) {
                    break;
                }
                if (text.length() > 0) {
                    text.append('\n');
                }
                text.append(stripTags(body));
                i = j;
            }
            stamps.add(new long[]{start, lines.size()});
            lines.add(text.toString());
        }
        return build(stamps, lines, source);
    }

    private static long srtTime(String value) {
        // 00:00:01,000
        String clean = value.replace('.', ',').trim();
        String[] parts = clean.split(":");
        if (parts.length != 3) {
            return -1L;
        }
        try {
            int hours = Integer.parseInt(parts[0].trim());
            int minutes = Integer.parseInt(parts[1].trim());
            String secPart = parts[2];
            int comma = secPart.indexOf(',');
            int seconds;
            int millis = 0;
            if (comma >= 0) {
                seconds = Integer.parseInt(secPart.substring(0, comma).trim());
                String frac = secPart.substring(comma + 1).trim();
                if (!frac.isEmpty()) {
                    millis = Integer.parseInt(frac.length() > 3 ? frac.substring(0, 3) : frac);
                }
            } else {
                seconds = Integer.parseInt(secPart.trim());
            }
            return hours * 3600000L + minutes * 60000L + seconds * 1000L + millis;
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    private static String stripTags(String value) {
        return value.replaceAll("<[^>]*>", "").replace("{\\an8}", "").trim();
    }

    private static Lyrics build(List<long[]> stamps, final List<String> lines, String source) {
        if (stamps.isEmpty()) {
            return new Lyrics(new long[0], new String[0], source);
        }
        Collections.sort(stamps, new Comparator<long[]>() {
            @Override
            public int compare(long[] a, long[] b) {
                return a[0] < b[0] ? -1 : (a[0] > b[0] ? 1 : 0);
            }
        });
        List<Long> outTimes = new ArrayList<>();
        List<String> outTexts = new ArrayList<>();
        long last = Long.MIN_VALUE;
        for (long[] stamp : stamps) {
            String text = lines.get((int) stamp[1]);
            if (text == null) {
                text = "";
            }
            if (stamp[0] == last && !outTexts.isEmpty()) {
                // several stamps for the same moment: merge the text
                int index = outTexts.size() - 1;
                if (!text.isEmpty()) {
                    String previous = outTexts.get(index);
                    outTexts.set(index, previous.isEmpty() ? text : previous + "\n" + text);
                }
                continue;
            }
            last = stamp[0];
            outTimes.add(stamp[0]);
            outTexts.add(text);
        }
        long[] times = new long[outTimes.size()];
        for (int i = 0; i < times.length; i++) {
            times[i] = outTimes.get(i);
        }
        return new Lyrics(times, outTexts.toArray(new String[0]), source);
    }

    private static boolean isDigits(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static long number(String value, long fallback) {
        try {
            return Long.parseLong(value.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
