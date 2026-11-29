package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import com.liskovsoft.mediaserviceinterfaces.data.ChatItem;
import com.liskovsoft.mediaserviceinterfaces.data.CommentItem;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts timestamp-anchored danmaku items (e.g. "01:23 funny moment") from regular video comments.
 */
final class CommentTimestampParser {
    private static final int MAX_TEXT_LENGTH = 100;
    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile(
            "(?<!\\d)(?<!\\d[:：])(?:\\[|\\(|【|（)?(?:(\\d{1,2})[:：])?(\\d{1,2})[:：](\\d{2})(?:\\s*[-~～–—]\\s*(?:\\d{1,2}[:：])?\\d{1,2}[:：]\\d{2})?(?:\\]|\\)|】|）)?(?![\\d]|[:：]\\d)"
    );
    private static final Pattern LEADING_SEP = Pattern.compile("^[\\s\\-–—:：|•·]+");
    private static final Pattern TRAILING_SEP = Pattern.compile("[\\s\\-–—:：|•·]+$");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern LIKE_COUNT_PATTERN = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*([KkMmBb千萬万億亿천만])?");

    private CommentTimestampParser() {
    }

    static List<ChatItem> parse(CommentItem comment, long maxDurationMs) {
        if (comment == null || comment.getMessage() == null) {
            return new ArrayList<>();
        }
        return parseText(comment.getId(), comment.getAuthorName(), comment.getMessage(), maxDurationMs);
    }

    private static List<ChatItem> parseText(String id, String authorName, String message, long maxDurationMs) {
        List<ChatItem> result = new ArrayList<>();
        if (message == null) {
            return result;
        }

        String author = authorName != null ? authorName : "";
        String idPrefix = id != null ? id : "";
        String[] lines = message.split("\\r?\\n");

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }

            ParsedLine parsed = parseLine(line, maxDurationMs);
            if (parsed == null) {
                continue;
            }

            String text = parsed.text;
            if (text.isEmpty() && i + 1 < lines.length) {
                String nextLine = lines[i + 1].trim();
                if (!nextLine.isEmpty() && parseLine(nextLine, maxDurationMs) == null) {
                    text = cleanText(nextLine);
                    i++;
                }
            }

            if (text.isEmpty()) {
                continue;
            }

            result.add(new TimestampChatItem(idPrefix + "_" + i, text, author, parsed.offsetMs));
        }

        return result;
    }

    /**
     * Converts a first-level reply directly addressing the parent commenter into danmaku.
     * Skips deeper replies targeting other users (leading @otherUser).
     * Uses the reply's own timestamp(s) if present; otherwise anchors to fallbackOffsetMs.
     */
    static List<ChatItem> parseReply(CommentItem reply, String parentAuthor, long fallbackOffsetMs, long maxDurationMs) {
        if (reply == null || reply.getMessage() == null) {
            return new ArrayList<>();
        }

        String stripped = stripDirectParentMention(reply.getMessage(), parentAuthor);
        if (stripped == null) {
            return new ArrayList<>();
        }

        List<ChatItem> ownTimed = parseText(reply.getId(), reply.getAuthorName(), stripped, maxDurationMs);
        if (!ownTimed.isEmpty()) {
            return ownTimed;
        }

        List<ChatItem> result = new ArrayList<>();
        if (fallbackOffsetMs < 0 || (maxDurationMs > 0 && fallbackOffsetMs > maxDurationMs)) {
            return result;
        }

        String raw = stripped.replace('\r', ' ').replace('\n', ' ').trim();
        String text = cleanText(raw);
        if (text.isEmpty()) {
            return result;
        }

        String author = reply.getAuthorName() != null ? reply.getAuthorName() : "";
        String id = reply.getId() != null ? reply.getId() : "";
        result.add(new TimestampChatItem(id, text, author, fallbackOffsetMs));
        return result;
    }

    /**
     * Returns the message with leading @parentAuthor removed if it directly addresses the parent commenter
     * (or has no leading @mention). Returns null if it targets another user (@otherUser).
     */
    static String stripDirectParentMention(String message, String parentAuthor) {
        if (message == null) {
            return null;
        }
        String trimmed = message.trim();
        if (!trimmed.startsWith("@")) {
            return trimmed;
        }
        if (parentAuthor == null || parentAuthor.trim().isEmpty()) {
            return null;
        }
        String normalizedParent = parentAuthor.trim();
        if (!normalizedParent.startsWith("@")) {
            normalizedParent = "@" + normalizedParent;
        }
        if (trimmed.length() < normalizedParent.length()
                || !trimmed.regionMatches(true, 0, normalizedParent, 0, normalizedParent.length())) {
            return null;
        }
        if (trimmed.length() == normalizedParent.length()) {
            return "";
        }
        char next = trimmed.charAt(normalizedParent.length());
        if (!Character.isWhitespace(next) && next != ':' && next != '：' && next != ',' && next != '，') {
            return null;
        }
        return trimmed.substring(normalizedParent.length()).trim();
    }

    static long parseLikeCount(String likeCount) {
        if (likeCount == null) {
            return 0L;
        }
        String compact = likeCount.replace(' ', ' ').trim();
        if (compact.isEmpty()) {
            return 0L;
        }
        Matcher matcher = LIKE_COUNT_PATTERN.matcher(compact);
        if (!matcher.find()) {
            return 0L;
        }
        String numStr = matcher.group(1);
        String suffix = matcher.group(2);
        try {
            if (suffix == null) {
                return Long.parseLong(numStr.replace(",", "").replace(".", ""));
            }
            double value = Double.parseDouble(numStr.replace(',', '.'));
            long mult;
            switch (suffix) {
                case "K":
                case "k":
                case "千":
                case "천":
                    mult = 1_000L;
                    break;
                case "萬":
                case "万":
                case "만":
                    mult = 10_000L;
                    break;
                case "M":
                case "m":
                    mult = 1_000_000L;
                    break;
                case "億":
                case "亿":
                    mult = 100_000_000L;
                    break;
                case "B":
                case "b":
                    mult = 1_000_000_000L;
                    break;
                default:
                    mult = 1L;
            }
            return Math.round(value * mult);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static ParsedLine parseLine(String line, long maxDurationMs) {
        Matcher matcher = TIMESTAMP_PATTERN.matcher(line);
        while (matcher.find()) {
            long offsetMs = parseOffsetMs(matcher.group(1), matcher.group(2), matcher.group(3));
            if (offsetMs < 0) {
                continue;
            }
            if (maxDurationMs > 0 && offsetMs > maxDurationMs) {
                continue;
            }

            String before = line.substring(0, matcher.start()).trim();
            String after = line.substring(matcher.end()).trim();
            String combined = before.isEmpty() ? after : (after.isEmpty() ? before : before + " " + after);
            return new ParsedLine(offsetMs, cleanText(combined));
        }
        return null;
    }

    private static long parseOffsetMs(String hoursStr, String minsStr, String secsStr) {
        try {
            int secs = Integer.parseInt(secsStr);
            int mins = Integer.parseInt(minsStr);
            if (secs >= 60) {
                return -1;
            }
            if (hoursStr != null) {
                int hours = Integer.parseInt(hoursStr);
                if (mins >= 60 || hours >= 24) {
                    return -1;
                }
                return ((hours * 3600L) + (mins * 60L) + secs) * 1000L;
            }
            return ((mins * 60L) + secs) * 1000L;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String cleanText(String raw) {
        String text = LEADING_SEP.matcher(raw).replaceFirst("");
        text = TRAILING_SEP.matcher(text).replaceFirst("");
        text = MULTI_SPACE.matcher(text).replaceAll(" ").trim();
        if (text.length() > MAX_TEXT_LENGTH) {
            text = text.substring(0, MAX_TEXT_LENGTH - 1).trim() + "…";
        }
        return text;
    }

    private static final class ParsedLine {
        final long offsetMs;
        final String text;

        ParsedLine(long offsetMs, String text) {
            this.offsetMs = offsetMs;
            this.text = text;
        }
    }

    private static final class TimestampChatItem implements ChatItem {
        private final String mId;
        private final String mMessage;
        private final String mAuthorName;
        private final long mOffsetMs;

        TimestampChatItem(String id, String message, String authorName, long offsetMs) {
            mId = id;
            mMessage = message;
            mAuthorName = authorName;
            mOffsetMs = offsetMs;
        }

        @Override
        public String getId() {
            return mId;
        }

        @Override
        public String getMessage() {
            return mMessage;
        }

        @Override
        public String getAuthorName() {
            return mAuthorName;
        }

        @Override
        public String getAuthorPhoto() {
            return null;
        }

        @Override
        public long getOffsetMs() {
            return mOffsetMs;
        }
    }
}
