package cn.zengsiyuan.musicplayer.cloud;

import java.io.File;
import java.util.Locale;

/**
 * Finds the subtitle that sits next to a video file.
 *
 * <p>A downloader or a hand-made rip usually keeps the text track beside the
 * picture: {@code MV.srt}, {@code MV.zh-CN.ass}, or a {@code Subs/} folder.
 * The player already reads those files locally; this class exists so the
 * backup can send the same file up with the video, and keep the pair together
 * after a restore.</p>
 *
 * <p>Only the four plain-text formats the server accepts are considered —
 * Bilibili's {@code subtitle.json} stays local, as the server would reject it.</p>
 */
final class Sidecar {

    private static final String[] EXTENSIONS = {"srt", "ass", "ssa", "vtt"};
    private static final String[] SUB_DIRS = {"Subs", "subs", "Subtitles", "subtitles"};

    private Sidecar() {
    }

    /** The subtitle belonging to {@code video}, or {@code null}. */
    static File locate(File video) {
        if (video == null) {
            return null;
        }
        File dir = video.getParentFile();
        if (dir == null || !dir.isDirectory()) {
            return null;
        }
        String base = stem(video.getName()).toLowerCase(Locale.ROOT);
        File found = scan(dir, base);
        if (found != null) {
            return found;
        }
        for (String name : SUB_DIRS) {
            File sub = new File(dir, name);
            if (sub.isDirectory()) {
                found = scan(sub, base);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    static boolean isSubtitle(String name) {
        if (name == null) {
            return false;
        }
        String ext = extension(name);
        for (String candidate : EXTENSIONS) {
            if (candidate.equals(ext)) {
                return true;
            }
        }
        return false;
    }

    static String extension(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot <= 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** {@code MV.zh-CN.srt} belongs to {@code MV}; {@code other.srt} does not. */
    private static File scan(File dir, String base) {
        File[] files = dir.listFiles();
        if (files == null) {
            return null;
        }
        File best = null;
        int bestRank = Integer.MAX_VALUE;
        for (File file : files) {
            if (file == null || !file.isFile() || !isSubtitle(file.getName())) {
                continue;
            }
            String name = stem(file.getName()).toLowerCase(Locale.ROOT);
            int rank;
            if (name.equals(base)) {
                rank = 0;
            } else if (name.startsWith(base + ".")) {
                rank = 1;
            } else {
                continue;
            }
            if (rank < bestRank || (rank == bestRank && better(file, best))) {
                best = file;
                bestRank = rank;
            }
        }
        return best;
    }

    /** Prefer Chinese tracks when a rip ships several languages. */
    private static boolean better(File candidate, File current) {
        if (current == null) {
            return true;
        }
        return score(candidate.getName()) < score(current.getName());
    }

    private static int score(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("zh") || lower.contains("chs") || lower.contains("chi")
                || lower.contains("sc") || lower.contains("简")) {
            return 0;
        }
        if (lower.contains("en") || lower.contains("eng")) {
            return 2;
        }
        return 1;
    }

    private static String stem(String name) {
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? name : name.substring(0, dot);
    }
}
