package com.liskovsoft.smartyoutubetv2.tv.ui.playback.actions;

import android.content.Context;
import com.liskovsoft.smartyoutubetv2.tv.R;

/**
 * An action for toggling live chat danmaku overlay.
 */
public class DanmakuAction extends TwoStateAction {
    public DanmakuAction(Context context) {
        super(context, R.id.action_danmaku, R.drawable.action_danmaku, false);

        String[] labels = new String[2];
        labels[INDEX_OFF] = context.getString(R.string.open_danmaku);
        labels[INDEX_ON] = context.getString(R.string.open_danmaku);
        setLabels(labels);
    }
}
