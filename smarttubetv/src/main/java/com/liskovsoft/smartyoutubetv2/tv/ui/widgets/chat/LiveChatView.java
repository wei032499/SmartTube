package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.chat;

import android.content.Context;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import androidx.annotation.Nullable;
import com.bumptech.glide.Glide;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.ChatReceiver;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerTweaksData;
import com.liskovsoft.smartyoutubetv2.tv.util.ViewUtil;
import com.stfalcon.chatkit.messages.MessagesListAdapter;

public class LiveChatView extends com.stfalcon.chatkit.messages.MessagesList {
    private static final String SENDER_ID = LiveChatView.class.getSimpleName();
    private ChatReceiver mChatReceiver;
    private ChatReceiver.Callback mCallback;
    private MessagesListAdapter<ChatItemMessage> mAdapter;

    public LiveChatView(Context context) {
        super(context);
    }

    public LiveChatView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public LiveChatView(Context context, @Nullable AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
    }

    @Override
    public void requestLayout() {
        super.requestLayout();
        setFocusable(false);
    }

    public void setChatReceiver(ChatReceiver chatReceiver) {
        boolean enabled = chatReceiver != null && !chatReceiver.isDanmakuOnly() && PlayerData.instance(getContext()).isLiveChatEnabled();

        if (!enabled) {
            if (mChatReceiver != null && mCallback != null) {
                mChatReceiver.removeCallback(mCallback);
            }
            mChatReceiver = null;
            mCallback = null;

            if (mAdapter != null) {
                mAdapter.clear();
            }

            setVisibility(View.GONE);
            return;
        }

        if (mChatReceiver == chatReceiver && getVisibility() == View.VISIBLE) {
            alignChat();
            return;
        }

        if (mChatReceiver != null && mCallback != null) {
            mChatReceiver.removeCallback(mCallback);
        }

        if (mAdapter != null) {
            mAdapter.clear();
        }

        mChatReceiver = chatReceiver;

        alignChat();

        setVisibility(View.VISIBLE);

        if (mAdapter == null) {
            mAdapter = new MessagesListAdapter<>(SENDER_ID, (imageView, url, payload) ->
                    Glide.with(getContext())
                            .load(url)
                            .apply(ViewUtil.glideOptions())
                            .circleCrop() // resize image
                            .into(imageView));
            mAdapter.setMaxItemsCount(20);
            setAdapter(mAdapter);
        }

        mCallback = chatItem -> mAdapter.addToStart(ChatItemMessage.from(chatItem), true);
        mChatReceiver.setCallback(mCallback);
    }

    private void alignChat() {
        int gravity = Gravity.RIGHT;

        if (PlayerTweaksData.instance(getContext()).isChatPlacedLeft()) {
            gravity = Gravity.LEFT;
        }

        ViewGroup parent = (ViewGroup) getParent();
        ((FrameLayout.LayoutParams) parent.getLayoutParams()).gravity = gravity;
        parent.requestLayout();
    }
}
