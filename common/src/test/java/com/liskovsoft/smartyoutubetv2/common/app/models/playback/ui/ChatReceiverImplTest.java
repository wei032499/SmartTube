package com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui;

import com.liskovsoft.mediaserviceinterfaces.data.ChatItem;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class ChatReceiverImplTest {
    @Test
    public void dispatchesToMultipleCallbacksAndRemovesIndependently() {
        ChatReceiverImpl receiver = new ChatReceiverImpl();
        List<ChatItem> sideChatItems = new ArrayList<>();
        List<ChatItem> danmakuItems = new ArrayList<>();

        ChatReceiver.Callback sideChatCb = sideChatItems::add;
        ChatReceiver.Callback danmakuCb = danmakuItems::add;

        receiver.setCallback(sideChatCb);
        receiver.setCallback(danmakuCb);

        ChatItem first = fakeChatItem();
        receiver.addChatItem(first);
        assertEquals(1, sideChatItems.size());
        assertEquals(1, danmakuItems.size());

        receiver.removeCallback(sideChatCb);
        ChatItem second = fakeChatItem();
        receiver.addChatItem(second);
        assertEquals(1, sideChatItems.size());
        assertEquals(2, danmakuItems.size());
    }

    private static ChatItem fakeChatItem() {
        return (ChatItem) Proxy.newProxyInstance(
                ChatItem.class.getClassLoader(),
                new Class<?>[]{ChatItem.class},
                (proxy, method, args) -> null
        );
    }
}
