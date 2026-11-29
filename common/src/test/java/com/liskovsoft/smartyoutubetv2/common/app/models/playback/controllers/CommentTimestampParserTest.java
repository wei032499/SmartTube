package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import com.liskovsoft.mediaserviceinterfaces.data.ChatItem;
import com.liskovsoft.mediaserviceinterfaces.data.CommentItem;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class CommentTimestampParserTest {
    @Test
    public void parsesSingleAndMultiLineTimestamps() {
        CommentItem comment = fakeComment("c1", "Bob",
                "0:45 這裡太好笑了\n" +
                "[12:34] That drop was insane!\n" +
                "1:02:15 - 彩蛋在這裡\n" +
                "這行沒有時間戳\n" +
                "2:10 ~ 2:25 連續片段超神\n" +
                "1:23: colon separator\n" +
                "0:00：全形冒號分隔");

        List<ChatItem> items = CommentTimestampParser.parse(comment, 2 * 3600_000L);
        assertEquals(6, items.size());

        assertEquals(45_000L, items.get(0).getOffsetMs());
        assertEquals("這裡太好笑了", items.get(0).getMessage());
        assertEquals("Bob", items.get(0).getAuthorName());

        assertEquals(754_000L, items.get(1).getOffsetMs());
        assertEquals("That drop was insane!", items.get(1).getMessage());

        assertEquals(3_735_000L, items.get(2).getOffsetMs());
        assertEquals("彩蛋在這裡", items.get(2).getMessage());

        assertEquals(130_000L, items.get(3).getOffsetMs());
        assertEquals("連續片段超神", items.get(3).getMessage());

        assertEquals(83_000L, items.get(4).getOffsetMs());
        assertEquals("colon separator", items.get(4).getMessage());

        assertEquals(0L, items.get(5).getOffsetMs());
        assertEquals("全形冒號分隔", items.get(5).getMessage());
    }

    @Test
    public void attachesNextLineWhenTimestampIsAlone() {
        CommentItem comment = fakeComment("c2", "Carol",
                "3:45\n" +
                "這段反應超真實");

        List<ChatItem> items = CommentTimestampParser.parse(comment, 600_000L);
        assertEquals(1, items.size());
        assertEquals(225_000L, items.get(0).getOffsetMs());
        assertEquals("這段反應超真實", items.get(0).getMessage());
    }

    @Test
    public void ignoresInvalidOrOutOfRangeTimestamps() {
        CommentItem comment = fakeComment("c3", "Dan",
                "1:99 invalid seconds\n" +
                "2024:05:12 date not timestamp\n" +
                "9:59 exceeds duration\n" +
                "0:30\n" +
                "0:10 valid text");

        List<ChatItem> items = CommentTimestampParser.parse(comment, 300_000L);
        assertEquals(1, items.size());
        assertEquals(10_000L, items.get(0).getOffsetMs());
        assertEquals("valid text", items.get(0).getMessage());
    }

    @Test
    public void truncatesVeryLongComments() {
        StringBuilder sb = new StringBuilder("0:05 ");
        for (int i = 0; i < 150; i++) {
            sb.append('a');
        }
        List<ChatItem> items = CommentTimestampParser.parse(fakeComment("c4", "Eve", sb.toString()), 60_000L);
        assertEquals(1, items.size());
        assertTrue(items.get(0).getMessage().length() <= 100);
        assertTrue(items.get(0).getMessage().endsWith("…"));
    }

    @Test
    public void parsesOnlyFirstLevelRepliesToParentAuthor() {
        // Direct reply with no @mention -> kept
        List<ChatItem> noMention = CommentTimestampParser.parseReply(
                fakeComment("r0", "Eve", "真的笑死"), "@Bob", 45_600L, 600_000L);
        assertEquals(1, noMention.size());
        assertEquals(45_600L, noMention.get(0).getOffsetMs());
        assertEquals("真的笑死", noMention.get(0).getMessage());

        // Direct reply addressing parent @Bob -> kept, @Bob stripped
        List<ChatItem> toParent = CommentTimestampParser.parseReply(
                fakeComment("r1", "Frank", "@Bob 哈哈哈哈真的笑死"), "@Bob", 45_600L, 600_000L);
        assertEquals(1, toParent.size());
        assertEquals(45_600L, toParent.get(0).getOffsetMs());
        assertEquals("哈哈哈哈真的笑死", toParent.get(0).getMessage());

        // Direct reply addressing parent with own timestamp -> kept, @Bob stripped, uses own timestamp
        List<ChatItem> ownTime = CommentTimestampParser.parseReply(
                fakeComment("r2", "Grace", "@Bob 1:10 後面這段更扯"), "Bob", 45_600L, 600_000L);
        assertEquals(1, ownTime.size());
        assertEquals(70_000L, ownTime.get(0).getOffsetMs());
        assertEquals("後面這段更扯", ownTime.get(0).getMessage());

        // Reply addressing another user (@Alice) -> skipped
        List<ChatItem> toOther = CommentTimestampParser.parseReply(
                fakeComment("r3", "Henry", "@Alice 你說得對"), "@Bob", 45_600L, 600_000L);
        assertTrue(toOther.isEmpty());

        // Reply addressing similar prefix user (@Bob123) -> skipped
        List<ChatItem> toSimilarUser = CommentTimestampParser.parseReply(
                fakeComment("r4", "Ivy", "@Bob123 不同人"), "@Bob", 45_600L, 600_000L);
        assertTrue(toSimilarUser.isEmpty());

        // Mention only with no content -> skipped
        List<ChatItem> mentionOnly = CommentTimestampParser.parseReply(
                fakeComment("r5", "Jack", "@Bob "), "@Bob", 45_600L, 600_000L);
        assertTrue(mentionOnly.isEmpty());

        // Multi-timestamp parent (fallbackOffsetMs = -1): reply without own timestamp skipped, reply with own timestamp kept
        List<ChatItem> multiNoTime = CommentTimestampParser.parseReply(
                fakeComment("r6", "Ken", "謝謝整理時間軸！"), "@Bob", -1L, 600_000L);
        assertTrue(multiNoTime.isEmpty());
        List<ChatItem> multiWithTime = CommentTimestampParser.parseReply(
                fakeComment("r7", "Ken", "2:00 這段超讚"), "@Bob", -1L, 600_000L);
        assertEquals(1, multiWithTime.size());
        assertEquals(120_000L, multiWithTime.get(0).getOffsetMs());
    }

    @Test
    public void parsesLocalizedLikeCounts() {
        assertEquals(0L, CommentTimestampParser.parseLikeCount(null));
        assertEquals(0L, CommentTimestampParser.parseLikeCount(""));
        assertEquals(503L, CommentTimestampParser.parseLikeCount("503"));
        assertEquals(1234L, CommentTimestampParser.parseLikeCount("1,234"));
        assertEquals(1200L, CommentTimestampParser.parseLikeCount("1.2K"));
        assertEquals(1200L, CommentTimestampParser.parseLikeCount("1,2K"));
        assertEquals(12000L, CommentTimestampParser.parseLikeCount("1.2萬"));
        assertEquals(12000L, CommentTimestampParser.parseLikeCount("1.2万"));
        assertEquals(3000L, CommentTimestampParser.parseLikeCount("3千"));
        assertEquals(1_500_000L, CommentTimestampParser.parseLikeCount("1.5M"));
    }

    private static CommentItem fakeComment(String id, String author, String message) {
        return new CommentItem() {
            @Override public String getId() { return id; }
            @Override public String getMessage() { return message; }
            @Override public String getAuthorName() { return author; }
            @Override public String getAuthorPhoto() { return null; }
            @Override public String getPublishedDate() { return null; }
            @Override public String getNestedCommentsKey() { return null; }
            @Override public boolean isLiked() { return false; }
            @Override public String getLikeCount() { return null; }
            @Override public String getReplyCount() { return null; }
            @Override public boolean isEmpty() { return false; }
        };
    }
}
