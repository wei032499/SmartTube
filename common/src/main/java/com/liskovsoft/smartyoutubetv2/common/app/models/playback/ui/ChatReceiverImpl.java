package com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui;

import com.liskovsoft.mediaserviceinterfaces.data.ChatItem;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class ChatReceiverImpl implements ChatReceiver {
    private final List<Callback> mCallbacks = new CopyOnWriteArrayList<>();
    private final boolean mDanmakuOnly;

    public ChatReceiverImpl() {
        this(false);
    }

    public ChatReceiverImpl(boolean danmakuOnly) {
        mDanmakuOnly = danmakuOnly;
    }

    @Override
    public boolean isDanmakuOnly() {
        return mDanmakuOnly;
    }

    @Override
    public void addChatItem(ChatItem chatItem) {
        for (Callback callback : mCallbacks) {
            callback.onChatItem(chatItem);
        }
    }

    @Override
    public void setCallback(Callback callback) {
        if (callback == null) {
            mCallbacks.clear();
        } else if (!mCallbacks.contains(callback)) {
            mCallbacks.add(callback);
        }
    }

    @Override
    public void removeCallback(Callback callback) {
        if (callback != null) {
            mCallbacks.remove(callback);
        }
    }
}
