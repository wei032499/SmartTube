package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.chat;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class DanmakuViewTest {
    @Test
    public void allocatesLanesWithoutOverlapOrCatchUp() {
        List<DanmakuView.DanmakuItem> items = new ArrayList<>();
        float viewWidth = 1000f;
        float minGap = 40f;

        // Empty -> lane 0
        assertEquals(0, DanmakuView.findAvailableLane(items, 3, viewWidth, 150f, minGap));

        // Item on lane 0 still entering right edge -> skips to lane 1
        items.add(new DanmakuView.DanmakuItem("hello", 0, 900f, 30f, 200f, 150f));
        assertEquals(1, DanmakuView.findAvailableLane(items, 3, viewWidth, 150f, minGap));

        // Item on lane 1 cleared right edge, slower than new item -> would catch up before exit -> skips to lane 2
        // tail = 600 + 200 = 800; timeToExit = 800 / 100 = 8s; new head = 1000 - 200 * 8 < 40
        items.add(new DanmakuView.DanmakuItem("slow", 1, 600f, 60f, 200f, 100f));
        assertEquals(2, DanmakuView.findAvailableLane(items, 3, viewWidth, 200f, minGap));

        // Item on lane 2 cleared right edge and fast enough not to be caught -> reuses lane 2
        // tail = 200 + 100 = 300; timeToExit = 300 / 150 = 2s; new head = 1000 - 150 * 2 = 700 >= 40
        items.add(new DanmakuView.DanmakuItem("fast", 2, 200f, 90f, 100f, 150f));
        assertEquals(2, DanmakuView.findAvailableLane(items, 3, viewWidth, 150f, minGap));

        // All 3 lanes blocked -> returns -1
        items.add(new DanmakuView.DanmakuItem("block2", 2, 950f, 90f, 100f, 150f));
        assertEquals(-1, DanmakuView.findAvailableLane(items, 3, viewWidth, 200f, minGap));
    }

    @Test
    public void sanitizesSpeedMultiplier() {
        assertEquals(0.5f, DanmakuView.sanitizeSpeed(0.5f), 0.0001f);
        assertEquals(2.0f, DanmakuView.sanitizeSpeed(2.0f), 0.0001f);
        assertEquals(1.0f, DanmakuView.sanitizeSpeed(0f), 0.0001f);
        assertEquals(1.0f, DanmakuView.sanitizeSpeed(-1.5f), 0.0001f);
        assertEquals(1.0f, DanmakuView.sanitizeSpeed(Float.NaN), 0.0001f);
        assertEquals(1.0f, DanmakuView.sanitizeSpeed(Float.POSITIVE_INFINITY), 0.0001f);
    }

    @Test
    public void computesClampedFrameDeltaSeconds() {
        assertEquals(0f, DanmakuView.computeDeltaSec(0L, 16_666_666L), 0.0001f);
        assertEquals(0f, DanmakuView.computeDeltaSec(20_000_000L, 10_000_000L), 0.0001f);
        assertEquals(1f / 60f, DanmakuView.computeDeltaSec(1_000_000_000L, 1_016_666_667L), 0.0001f);
        assertEquals(0.05f, DanmakuView.computeDeltaSec(1_000_000_000L, 2_000_000_000L), 0.0001f);
    }
}
