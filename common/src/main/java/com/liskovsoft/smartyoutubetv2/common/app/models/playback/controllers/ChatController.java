package com.liskovsoft.smartyoutubetv2.common.app.models.playback.controllers;

import android.os.SystemClock;

import com.liskovsoft.mediaserviceinterfaces.LiveChatService;
import com.liskovsoft.mediaserviceinterfaces.data.ChatItem;
import com.liskovsoft.mediaserviceinterfaces.data.ChatReplayPage;
import com.liskovsoft.mediaserviceinterfaces.data.CommentGroup;
import com.liskovsoft.mediaserviceinterfaces.data.CommentItem;
import com.liskovsoft.mediaserviceinterfaces.data.MediaItemMetadata;
import com.liskovsoft.sharedutils.helpers.Helpers;
import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.sharedutils.mylogger.Log;
import com.liskovsoft.sharedutils.rx.RxHelper;
import com.liskovsoft.smartyoutubetv2.common.R;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.BasePlayerController;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.manager.PlayerUI;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.ChatReceiver;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.ChatReceiverImpl;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.OptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.UiOptionItem;
import com.liskovsoft.smartyoutubetv2.common.app.presenters.AppDialogPresenter;
import com.liskovsoft.smartyoutubetv2.common.utils.Utils;
import com.liskovsoft.youtubeapi.service.YouTubeServiceManager;
import io.reactivex.disposables.Disposable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class ChatController extends BasePlayerController {
    private static final String TAG = ChatController.class.getSimpleName();
    /**
     * NOTE: Don't remove duplicates! They contain different chars.
     */
    private static final String[] BLACK_LIST = {". XYZ", ". ХYZ", "⠄XYZ", "⠄ХYZ", "Ricardo Merlino", "⠄СОM", ".COM", ".СОM", ". COM"};
    private static final float[] DANMAKU_SPEEDS = {0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f};
    private static final long VOD_TICK_MS = 250L;
    private static final long VOD_START_DELAY_MS = 500L;
    private static final long REPLAY_PREFETCH_AHEAD_MS = 15_000L;
    private static final long REPLAY_EMPTY_BACKOFF_MS = 3_000L;
    private static final long SEEK_BACKWARD_THRESHOLD_MS = 1_000L;
    private static final long SEEK_FORWARD_THRESHOLD_MS = 5_000L;
    private static final int FAST_COMMENT_PAGES = 5;
    private static final int MAX_COMMENT_PAGES = 20;
    private static final long COMMENT_PAGE_DELAY_MS = 500L;
    private static final int MAX_REPLY_PAGES_PER_COMMENT = 2;
    private static final int MAX_REPLIES_PER_COMMENT = 10;
    private static final int MAX_TOTAL_REPLY_REQUESTS = 30;
    private static final long REPLY_FETCH_DELAY_MS = 400L;
    private static final long REPLY_STAGGER_MS = 600L;
    private static final long REPLY_PRIORITY_LOOKBACK_MS = 2_000L;
    private static final int MAX_REPLAY_BUFFER_TRIM = 400;
    private static final Comparator<ChatItem> BY_OFFSET_MS = (a, b) -> Long.compare(a.getOffsetMs(), b.getOffsetMs());

    private enum VodSource {
        NONE, REPLAY, COMMENTS
    }

    private static final class ReplyTask {
        final String parentId;
        final String parentAuthor;
        final String key;
        final long sortOffsetMs;
        final long fallbackOffsetMs;
        final int pagesLoaded;
        final List<CommentItem> collectedReplies;

        ReplyTask(String parentId, String parentAuthor, String key, long sortOffsetMs, long fallbackOffsetMs,
                  int pagesLoaded, List<CommentItem> collectedReplies) {
            this.parentId = parentId;
            this.parentAuthor = parentAuthor;
            this.key = key;
            this.sortOffsetMs = sortOffsetMs;
            this.fallbackOffsetMs = fallbackOffsetMs;
            this.pagesLoaded = pagesLoaded;
            this.collectedReplies = collectedReplies;
        }
    }

    private LiveChatService mChatService;
    private Disposable mChatAction;
    private Disposable mVodAction;
    private Disposable mReplyAction;
    private ChatReceiver mChatReceiver;
    private String mLiveChatKey;
    private String mCommentsKey;
    private String mVideoId;
    private long mVideoDurationMs;

    private VodSource mVodSource = VodSource.NONE;
    private final List<ChatItem> mVodBuffer = new ArrayList<>();
    private final Set<String> mCommentDedup = new HashSet<>();
    private int mVodCursor;
    private long mLastVodPosMs = -1L;
    private boolean mVodExplicitToggle;

    private String mReplayInitialKey;
    private String mReplayNextKey;
    private String mReplaySeekKey;
    private boolean mReplaySwitchedAll;
    private boolean mReplayLoading;
    private boolean mReplayHadItems;
    private int mReplayEmptyPages;
    private long mReplayLastFetchMs;
    private int mCommentsPagesLoaded;
    private String mPendingCommentsNextKey;
    private final Deque<ReplyTask> mReplyQueue = new ArrayDeque<>();
    private int mReplyRequestsSent;
    private boolean mReplyLoading;

    private final Runnable mVodTick = this::onVodTick;
    private final Runnable mStartVodDanmakuDelayed = () -> {
        if (mLiveChatKey == null && mVideoId != null && getPlayerData().isDanmakuEnabled()) {
            startVodDanmaku(false);
        }
    };
    private final Runnable mFetchNextCommentsPage = () -> {
        String key = mPendingCommentsNextKey;
        mPendingCommentsNextKey = null;
        if (mVodSource == VodSource.COMMENTS && getPlayerData().isDanmakuEnabled()) {
            fetchCommentsPage(key);
        }
    };
    private final Runnable mFetchNextReply = this::processNextReplyTask;

    @Override
    public void onInit() {
        mChatService = YouTubeServiceManager.instance().getLiveChatService();
    }

    @Override
    public void onMetadata(MediaItemMetadata metadata) {
        disposeActions();

        if (getPlayer() == null) {
            return;
        }

        mLiveChatKey = metadata != null ? metadata.getLiveChatKey() : null;
        mCommentsKey = metadata != null ? metadata.getCommentsKey() : null;
        mVideoId = metadata != null ? metadata.getVideoId() : null;
        mVideoDurationMs = metadata != null ? metadata.getDurationMs() : 0;

        if (mLiveChatKey != null) {
            getPlayer().setButtonState(R.id.action_chat, getPlayerData().isLiveChatEnabled() ? PlayerUI.BUTTON_ON : PlayerUI.BUTTON_OFF);
            getPlayer().setButtonState(R.id.action_danmaku, getPlayerData().isDanmakuEnabled() ? PlayerUI.BUTTON_ON : PlayerUI.BUTTON_OFF);

            if (getPlayerData().isLiveChatEnabled() || getPlayerData().isDanmakuEnabled()) {
                openLiveChat();
            }
        } else if (mVideoId != null) {
            getPlayer().setButtonState(R.id.action_danmaku, getPlayerData().isDanmakuEnabled() ? PlayerUI.BUTTON_ON : PlayerUI.BUTTON_OFF);

            if (getPlayerData().isDanmakuEnabled()) {
                Utils.postDelayed(mStartVodDanmakuDelayed, VOD_START_DELAY_MS);
            }
        }
    }

    private void openLiveChat() {
        disposeActions();

        if (mLiveChatKey == null || getPlayer() == null) {
            return;
        }

        mChatReceiver = new ChatReceiverImpl();
        getPlayer().setChatReceiver(mChatReceiver);

        mChatAction = mChatService.openLiveChatObserve(mLiveChatKey)
                .subscribe(
                        chatItem -> {
                            Log.d(TAG, chatItem.getMessage());
                            if (checkItem(chatItem) && mChatReceiver != null) {
                                mChatReceiver.addChatItem(chatItem);
                            }
                        },
                        error -> {
                            Log.e(TAG, error.getMessage());
                            error.printStackTrace();
                        },
                        () -> Log.e(TAG, "Live chat session has been closed")
                );
    }

    @Override
    public void onButtonClicked(int buttonId, int buttonState) {
        if (buttonId == R.id.action_chat) {
            if (mLiveChatKey != null) {
                enableLiveChat(buttonState != PlayerUI.BUTTON_ON);
            }
        } else if (buttonId == R.id.action_danmaku) {
            if (mLiveChatKey != null || mVideoId != null) {
                enableDanmaku(buttonState != PlayerUI.BUTTON_ON, true);
            } else {
                MessageHelpers.showMessage(getContext(), R.string.comments_disabled);
            }
        }
    }

    @Override
    public void onButtonLongClicked(int buttonId, int buttonState) {
        if (buttonId == R.id.action_chat) {
            String chatCategoryTitle = getContext().getString(R.string.open_chat);

            AppDialogPresenter settingsPresenter = AppDialogPresenter.instance(getContext());

            List<OptionItem> options = new ArrayList<>();

            options.add(UiOptionItem.from(getContext().getString(R.string.option_disabled),
                    optionItem -> {
                        enableLiveChat(false);
                        settingsPresenter.closeDialog();
                    },
                    !getPlayerData().isLiveChatEnabled()));

            options.add(UiOptionItem.from(getContext().getString(R.string.chat_left),
                    optionItem -> {
                        placeChatLeft(true);
                        enableLiveChat(true);
                        settingsPresenter.closeDialog();
                    },
                    getPlayerData().isLiveChatEnabled() && isChatPlacedLeft()));

            options.add(UiOptionItem.from(getContext().getString(R.string.chat_right),
                    optionItem -> {
                        placeChatLeft(false);
                        enableLiveChat(true);
                        settingsPresenter.closeDialog();
                    },
                    getPlayerData().isLiveChatEnabled() && !isChatPlacedLeft()));

            settingsPresenter.appendRadioCategory(chatCategoryTitle, options);

            settingsPresenter.showDialog(chatCategoryTitle);
        } else if (buttonId == R.id.action_danmaku) {
            String danmakuSpeedTitle = getContext().getString(R.string.danmaku_speed);
            AppDialogPresenter settingsPresenter = AppDialogPresenter.instance(getContext());

            List<OptionItem> options = new ArrayList<>();
            boolean danmakuEnabled = getPlayerData().isDanmakuEnabled();
            float currentSpeed = getPlayerData().getDanmakuSpeed();

            options.add(UiOptionItem.from(getContext().getString(R.string.option_disabled),
                    optionItem -> {
                        enableDanmaku(false, true);
                        settingsPresenter.closeDialog();
                    },
                    !danmakuEnabled));

            for (float speed : DANMAKU_SPEEDS) {
                options.add(UiOptionItem.from(speed + "x",
                        optionItem -> {
                            getPlayerData().setDanmakuSpeed(speed);
                            enableDanmaku(true, true);
                            settingsPresenter.closeDialog();
                        },
                        danmakuEnabled && Helpers.floatEquals(currentSpeed, speed)));
            }

            settingsPresenter.appendRadioCategory(danmakuSpeedTitle, options);

            settingsPresenter.showDialog(danmakuSpeedTitle);
        }
    }

    @Override
    public void onSeekEnd() {
        if (mVodSource != VodSource.NONE && getPlayer() != null) {
            long posMs = Math.max(0L, getPlayer().getPositionMs());
            if (mLastVodPosMs < 0 || Math.abs(posMs - mLastVodPosMs) >= SEEK_BACKWARD_THRESHOLD_MS) {
                handleVodSeek(posMs);
            }
        }
    }

    @Override
    public void onEngineReleased() {
        disposeActions();
    }

    @Override
    public void onFinish() {
        disposeActions();
    }

    private void disposeActions() {
        if (RxHelper.isAnyActionRunning(mChatAction)) {
            RxHelper.disposeActions(mChatAction);
        }
        disposeVodDanmaku();
        detachChatReceiver();
    }

    private void detachChatReceiver() {
        if (mChatReceiver != null) {
            mChatReceiver = null;
            if (getPlayer() != null) {
                getPlayer().setChatReceiver(null);
            }
        }
    }

    private void disposeVodDanmaku() {
        Utils.removeCallbacks(mVodTick);
        Utils.removeCallbacks(mStartVodDanmakuDelayed);
        Utils.removeCallbacks(mFetchNextCommentsPage);
        Utils.removeCallbacks(mFetchNextReply);
        RxHelper.disposeActions(mVodAction, mReplyAction);
        mVodSource = VodSource.NONE;
        mVodBuffer.clear();
        mCommentDedup.clear();
        mReplyQueue.clear();
        mVodCursor = 0;
        mLastVodPosMs = -1L;
        mVodExplicitToggle = false;
        mReplayInitialKey = null;
        mReplayNextKey = null;
        mReplaySeekKey = null;
        mReplaySwitchedAll = false;
        mReplayLoading = false;
        mReplayHadItems = false;
        mReplayEmptyPages = 0;
        mReplayLastFetchMs = 0L;
        mCommentsPagesLoaded = 0;
        mPendingCommentsNextKey = null;
        mReplyRequestsSent = 0;
        mReplyLoading = false;
    }

    private void startVodDanmaku(boolean userTriggered) {
        disposeVodDanmaku();

        if (mVideoId == null || getPlayer() == null) {
            return;
        }

        mVodExplicitToggle = userTriggered;
        mChatReceiver = new ChatReceiverImpl(true);
        getPlayer().setChatReceiver(mChatReceiver);

        final String videoId = mVideoId;
        mVodAction = mChatService.getLiveChatReplayKeyObserve(videoId)
                .subscribe(
                        replayKey -> {
                            if (!Helpers.equals(videoId, mVideoId) || !getPlayerData().isDanmakuEnabled()) {
                                return;
                            }
                            if (replayKey != null && !replayKey.isEmpty()) {
                                startReplayMode(replayKey);
                            } else {
                                startTimestampCommentsMode();
                            }
                        },
                        error -> {
                            Log.e(TAG, "Failed to get live chat replay key: " + error.getMessage());
                            if (Helpers.equals(videoId, mVideoId) && getPlayerData().isDanmakuEnabled()) {
                                startTimestampCommentsMode();
                            }
                        },
                        () -> {
                            if (mVodSource == VodSource.NONE && Helpers.equals(videoId, mVideoId) && getPlayerData().isDanmakuEnabled()) {
                                startTimestampCommentsMode();
                            }
                        }
                );
    }

    private void startReplayMode(String replayKey) {
        mVodSource = VodSource.REPLAY;
        mReplayInitialKey = replayKey;
        mReplayNextKey = null;
        mReplaySeekKey = null;
        mReplaySwitchedAll = false;
        mReplayHadItems = false;
        mReplayEmptyPages = 0;
        long posMs = Math.max(0L, getPlayer() != null ? getPlayer().getPositionMs() : 0L);
        mLastVodPosMs = posMs;
        fetchReplayPage(replayKey, posMs, true, true);
        scheduleVodTick();
    }

    private void fetchReplayPage(String key, long offsetMs, boolean switchToAll, boolean isSeekOrInit) {
        if (key == null) {
            return;
        }
        RxHelper.disposeActions(mVodAction);
        mReplayLoading = true;
        final String videoId = mVideoId;

        mVodAction = mChatService.getLiveChatReplayPageObserve(key, offsetMs, switchToAll)
                .subscribe(
                        page -> {
                            mReplayLoading = false;
                            if (!Helpers.equals(videoId, mVideoId) || mVodSource != VodSource.REPLAY || !getPlayerData().isDanmakuEnabled()) {
                                return;
                            }
                            onReplayPageLoaded(page, key, switchToAll, isSeekOrInit);
                        },
                        error -> {
                            mReplayLoading = false;
                            mReplayLastFetchMs = SystemClock.uptimeMillis();
                            mReplayEmptyPages++;
                            Log.e(TAG, "Failed to fetch live chat replay page: " + error.getMessage());
                        },
                        () -> {
                            if (mReplayLoading) {
                                mReplayLoading = false;
                                mReplayNextKey = null;
                            }
                        }
                );
    }

    private void onReplayPageLoaded(ChatReplayPage page, String requestedKey, boolean switchToAll, boolean isSeekOrInit) {
        if (switchToAll) {
            mReplaySwitchedAll = true;
        }
        if (page.getSeekContinuation() != null) {
            mReplaySeekKey = page.getSeekContinuation();
        }
        String nextKey = page.getNextContinuation();
        mReplayNextKey = Helpers.equals(nextKey, requestedKey) ? null : nextKey;

        long posMs = Math.max(0L, getPlayer() != null ? getPlayer().getPositionMs() : 0L);
        List<ChatItem> incoming = page.getItems();
        int added = 0;

        if (isSeekOrInit) {
            mVodBuffer.clear();
            if (incoming != null) {
                for (ChatItem item : incoming) {
                    if (checkItem(item) && item.getOffsetMs() >= 0) {
                        mVodBuffer.add(item);
                        added++;
                    }
                }
            }
            Collections.sort(mVodBuffer, BY_OFFSET_MS);
            mVodCursor = findFirstIndexAtOrAfter(mVodBuffer, Math.max(0L, posMs - 500L));
            mLastVodPosMs = posMs;
        } else {
            long lastExistingOffset = mVodBuffer.isEmpty() ? -1L : mVodBuffer.get(mVodBuffer.size() - 1).getOffsetMs();
            String lastExistingId = mVodBuffer.isEmpty() ? null : mVodBuffer.get(mVodBuffer.size() - 1).getId();
            if (incoming != null) {
                for (ChatItem item : incoming) {
                    if (checkItem(item) && item.getOffsetMs() >= 0
                            && (item.getOffsetMs() > lastExistingOffset
                            || (item.getOffsetMs() == lastExistingOffset && !Helpers.equals(item.getId(), lastExistingId)))) {
                        mVodBuffer.add(item);
                        added++;
                    }
                }
            }
            if (added > 0) {
                Collections.sort(mVodBuffer, BY_OFFSET_MS);
                if (mVodCursor > MAX_REPLAY_BUFFER_TRIM) {
                    int trim = mVodCursor - 50;
                    mVodBuffer.subList(0, trim).clear();
                    mVodCursor -= trim;
                }
            }
        }

        if (added == 0) {
            mReplayEmptyPages++;
            mReplayLastFetchMs = SystemClock.uptimeMillis();
            if (isSeekOrInit && !mReplayHadItems && mVodBuffer.isEmpty() && mReplayNextKey == null) {
                startTimestampCommentsMode();
            }
        } else {
            mReplayHadItems = true;
            mReplayEmptyPages = 0;
        }
    }

    private void startTimestampCommentsMode() {
        if (mCommentsKey == null) {
            if (mVodExplicitToggle) {
                MessageHelpers.showMessage(getContext(), R.string.danmaku_unavailable);
            }
            return;
        }

        mVodSource = VodSource.COMMENTS;
        mCommentsPagesLoaded = 0;
        mCommentDedup.clear();
        mVodBuffer.clear();
        mVodCursor = 0;
        mLastVodPosMs = -1L;

        fetchCommentsPage(mCommentsKey);
        scheduleVodTick();
    }

    private void fetchCommentsPage(String commentsKey) {
        if (commentsKey == null || mCommentsPagesLoaded >= MAX_COMMENT_PAGES) {
            if (mVodBuffer.isEmpty() && mVodExplicitToggle) {
                MessageHelpers.showMessage(getContext(), R.string.danmaku_unavailable);
            }
            return;
        }

        mCommentsPagesLoaded++;
        final String videoId = mVideoId;
        RxHelper.disposeActions(mVodAction);

        mVodAction = getCommentsService().getCommentsObserve(commentsKey)
                .subscribe(
                        commentGroup -> {
                            if (!Helpers.equals(videoId, mVideoId) || mVodSource != VodSource.COMMENTS || !getPlayerData().isDanmakuEnabled()) {
                                return;
                            }
                            onCommentsPageLoaded(commentGroup, commentsKey);
                        },
                        error -> Log.e(TAG, "Failed to load comments for danmaku: " + error.getMessage())
                );
    }

    private void onCommentsPageLoaded(CommentGroup commentGroup, String requestedKey) {
        if (commentGroup == null) {
            return;
        }

        long maxDurationMs = getEffectiveDurationMs();
        List<CommentItem> comments = commentGroup.getComments();
        List<ChatItem> batch = new ArrayList<>();

        if (comments != null) {
            for (CommentItem comment : comments) {
                List<ChatItem> parsed = CommentTimestampParser.parse(comment, maxDurationMs);
                if (parsed.isEmpty()) {
                    continue;
                }
                batch.addAll(parsed);
                if (!comment.isEmpty() && comment.getNestedCommentsKey() != null) {
                    long firstOffsetMs = parsed.get(0).getOffsetMs();
                    long fallbackOffsetMs = parsed.size() == 1 ? firstOffsetMs : -1L;
                    enqueueReplyTask(new ReplyTask(
                            comment.getId(), comment.getAuthorName(), comment.getNestedCommentsKey(),
                            firstOffsetMs, fallbackOffsetMs, 0, new ArrayList<>()));
                }
            }
        }

        mergeCommentDanmaku(batch);

        String nextKey = commentGroup.getNextCommentsKey();
        if (nextKey != null && !Helpers.equals(nextKey, requestedKey) && mCommentsPagesLoaded < MAX_COMMENT_PAGES) {
            if (mCommentsPagesLoaded < FAST_COMMENT_PAGES) {
                fetchCommentsPage(nextKey);
            } else {
                mPendingCommentsNextKey = nextKey;
                Utils.removeCallbacks(mFetchNextCommentsPage);
                Utils.postDelayed(mFetchNextCommentsPage, COMMENT_PAGE_DELAY_MS);
            }
        } else if (mVodBuffer.isEmpty() && mVodExplicitToggle) {
            MessageHelpers.showMessage(getContext(), R.string.danmaku_unavailable);
        }
    }

    private void enqueueReplyTask(ReplyTask task) {
        if (mReplyRequestsSent + mReplyQueue.size() >= MAX_TOTAL_REPLY_REQUESTS) {
            return;
        }
        mReplyQueue.addLast(task);
        if (!mReplyLoading) {
            Utils.removeCallbacks(mFetchNextReply);
            Utils.postDelayed(mFetchNextReply, REPLY_FETCH_DELAY_MS);
        }
    }

    private void processNextReplyTask() {
        if (mReplyLoading || mVodSource != VodSource.COMMENTS || !getPlayerData().isDanmakuEnabled()) {
            return;
        }
        if (mReplyRequestsSent >= MAX_TOTAL_REPLY_REQUESTS || mReplyQueue.isEmpty()) {
            return;
        }

        long posMs = Math.max(0L, getPlayer() != null ? getPlayer().getPositionMs() : 0L);
        ReplyTask task = pollNextReplyTask(posMs);
        if (task == null || task.key == null) {
            return;
        }

        mReplyLoading = true;
        mReplyRequestsSent++;
        final String videoId = mVideoId;
        RxHelper.disposeActions(mReplyAction);

        mReplyAction = getCommentsService().getCommentsObserve(task.key)
                .subscribe(
                        replyGroup -> {
                            mReplyLoading = false;
                            if (!Helpers.equals(videoId, mVideoId) || mVodSource != VodSource.COMMENTS || !getPlayerData().isDanmakuEnabled()) {
                                return;
                            }
                            onRepliesLoaded(replyGroup, task);
                        },
                        error -> {
                            mReplyLoading = false;
                            Log.e(TAG, "Failed to load comment replies for danmaku: " + error.getMessage());
                            if (Helpers.equals(videoId, mVideoId) && mVodSource == VodSource.COMMENTS && !task.collectedReplies.isEmpty()) {
                                finalizeReplyTask(task);
                            }
                            scheduleNextReplyIfNeeded();
                        },
                        () -> {
                            if (mReplyLoading) {
                                mReplyLoading = false;
                                if (Helpers.equals(videoId, mVideoId) && mVodSource == VodSource.COMMENTS && !task.collectedReplies.isEmpty()) {
                                    finalizeReplyTask(task);
                                }
                                scheduleNextReplyIfNeeded();
                            }
                        }
                );
    }

    private ReplyTask pollNextReplyTask(long posMs) {
        long minUpcoming = Math.max(0L, posMs - REPLY_PRIORITY_LOOKBACK_MS);
        ReplyTask best = null;
        for (ReplyTask candidate : mReplyQueue) {
            if (candidate.sortOffsetMs >= minUpcoming) {
                if (best == null || candidate.sortOffsetMs < best.sortOffsetMs) {
                    best = candidate;
                }
            }
        }
        if (best != null) {
            mReplyQueue.remove(best);
            return best;
        }
        return mReplyQueue.pollFirst();
    }

    private void onRepliesLoaded(CommentGroup replyGroup, ReplyTask task) {
        String nextKey = null;
        if (replyGroup != null) {
            List<CommentItem> replies = replyGroup.getComments();
            if (replies != null) {
                for (CommentItem reply : replies) {
                    if (reply == null || reply.getMessage() == null
                            || (task.parentId != null && Helpers.equals(task.parentId, reply.getId()))) {
                        continue;
                    }
                    task.collectedReplies.add(reply);
                }
            }
            nextKey = replyGroup.getNextCommentsKey();
        }

        int nextPagesLoaded = task.pagesLoaded + 1;
        if (nextKey != null && !Helpers.equals(nextKey, task.key)
                && nextPagesLoaded < MAX_REPLY_PAGES_PER_COMMENT
                && mReplyRequestsSent + mReplyQueue.size() < MAX_TOTAL_REPLY_REQUESTS) {
            mReplyQueue.addLast(new ReplyTask(
                    task.parentId, task.parentAuthor, nextKey, task.sortOffsetMs, task.fallbackOffsetMs,
                    nextPagesLoaded, task.collectedReplies));
        } else {
            finalizeReplyTask(task);
        }

        scheduleNextReplyIfNeeded();
    }

    private void finalizeReplyTask(ReplyTask task) {
        if (task.collectedReplies.isEmpty()) {
            return;
        }

        Collections.sort(task.collectedReplies, (a, b) -> Long.compare(
                CommentTimestampParser.parseLikeCount(b.getLikeCount()),
                CommentTimestampParser.parseLikeCount(a.getLikeCount())));

        long maxDurationMs = getEffectiveDurationMs();
        List<ChatItem> batch = new ArrayList<>();
        int emittedReplies = 0;

        for (CommentItem reply : task.collectedReplies) {
            if (emittedReplies >= MAX_REPLIES_PER_COMMENT) {
                break;
            }
            long fallbackOffset = -1L;
            if (task.fallbackOffsetMs >= 0) {
                fallbackOffset = task.fallbackOffsetMs + (emittedReplies + 1) * REPLY_STAGGER_MS;
                if (maxDurationMs > 0 && fallbackOffset > maxDurationMs) {
                    fallbackOffset = maxDurationMs;
                }
            }
            List<ChatItem> parsed = CommentTimestampParser.parseReply(reply, task.parentAuthor, fallbackOffset, maxDurationMs);
            if (!parsed.isEmpty()) {
                batch.addAll(parsed);
                emittedReplies++;
            }
        }

        mergeCommentDanmaku(batch);
    }

    private void scheduleNextReplyIfNeeded() {
        if (!mReplyLoading && !mReplyQueue.isEmpty() && mReplyRequestsSent < MAX_TOTAL_REPLY_REQUESTS
                && mVodSource == VodSource.COMMENTS && getPlayerData().isDanmakuEnabled()) {
            Utils.removeCallbacks(mFetchNextReply);
            Utils.postDelayed(mFetchNextReply, REPLY_FETCH_DELAY_MS);
        }
    }

    private void mergeCommentDanmaku(List<ChatItem> items) {
        int added = 0;
        for (ChatItem item : items) {
            if (!checkItem(item)) {
                continue;
            }
            String dedupKey = item.getOffsetMs() + "\0" + item.getMessage();
            if (mCommentDedup.add(dedupKey)) {
                mVodBuffer.add(item);
                added++;
            }
        }

        if (added > 0) {
            Collections.sort(mVodBuffer, BY_OFFSET_MS);
            long posMs = Math.max(0L, getPlayer() != null ? getPlayer().getPositionMs() : 0L);
            if (mLastVodPosMs > 0) {
                mVodCursor = findFirstIndexAfter(mVodBuffer, mLastVodPosMs);
            } else {
                mLastVodPosMs = posMs;
                mVodCursor = findFirstIndexAtOrAfter(mVodBuffer, Math.max(0L, posMs - 500L));
            }
        }
    }

    private void scheduleVodTick() {
        Utils.removeCallbacks(mVodTick);
        if (mVodSource != VodSource.NONE && getPlayerData().isDanmakuEnabled()) {
            Utils.postDelayed(mVodTick, VOD_TICK_MS);
        }
    }

    private void onVodTick() {
        if (mVodSource == VodSource.NONE || getPlayer() == null || !getPlayerData().isDanmakuEnabled()) {
            return;
        }

        long posMs = Math.max(0L, getPlayer().getPositionMs());

        if (getPlayer().isPlaying()) {
            if (mLastVodPosMs >= 0 && (posMs < mLastVodPosMs - SEEK_BACKWARD_THRESHOLD_MS || posMs > mLastVodPosMs + SEEK_FORWARD_THRESHOLD_MS)) {
                handleVodSeek(posMs);
            } else {
                if (mLastVodPosMs < 0) {
                    mVodCursor = findFirstIndexAtOrAfter(mVodBuffer, Math.max(0L, posMs - 500L));
                }

                while (mVodCursor < mVodBuffer.size() && mVodBuffer.get(mVodCursor).getOffsetMs() <= posMs) {
                    ChatItem item = mVodBuffer.get(mVodCursor++);
                    if (mChatReceiver != null) {
                        mChatReceiver.addChatItem(item);
                    }
                }

                mLastVodPosMs = posMs;
            }

            if (mVodSource == VodSource.REPLAY && !mReplayLoading && mReplayNextKey != null) {
                long bufferEndMs = mVodBuffer.isEmpty() ? -1L : mVodBuffer.get(mVodBuffer.size() - 1).getOffsetMs();
                boolean needMore = mVodBuffer.isEmpty() || (bufferEndMs - posMs < REPLAY_PREFETCH_AHEAD_MS);
                boolean backoffOk = mReplayEmptyPages == 0 || (SystemClock.uptimeMillis() - mReplayLastFetchMs >= REPLAY_EMPTY_BACKOFF_MS);
                if (needMore && backoffOk) {
                    fetchReplayPage(mReplayNextKey, -1L, false, false);
                }
            }
        }

        scheduleVodTick();
    }

    private void handleVodSeek(long posMs) {
        if (getPlayer() != null) {
            mChatReceiver = new ChatReceiverImpl(true);
            getPlayer().setChatReceiver(mChatReceiver);
        }

        mLastVodPosMs = posMs;

        if (mVodSource == VodSource.COMMENTS) {
            mVodCursor = findFirstIndexAtOrAfter(mVodBuffer, Math.max(0L, posMs - 500L));
        } else if (mVodSource == VodSource.REPLAY) {
            boolean inBuffer = !mVodBuffer.isEmpty()
                    && posMs >= mVodBuffer.get(0).getOffsetMs()
                    && posMs <= mVodBuffer.get(mVodBuffer.size() - 1).getOffsetMs();
            if (inBuffer) {
                mVodCursor = findFirstIndexAtOrAfter(mVodBuffer, Math.max(0L, posMs - 500L));
            } else {
                String seekKey = mReplaySeekKey != null ? mReplaySeekKey : mReplayInitialKey;
                mReplayEmptyPages = 0;
                fetchReplayPage(seekKey, posMs, !mReplaySwitchedAll, true);
            }
        }
    }

    private long getEffectiveDurationMs() {
        long playerDuration = getPlayer() != null ? getPlayer().getDurationMs() : 0L;
        return playerDuration > 0 ? playerDuration : mVideoDurationMs;
    }

    private static int findFirstIndexAtOrAfter(List<ChatItem> items, long targetMs) {
        int lo = 0;
        int hi = items.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (items.get(mid).getOffsetMs() < targetMs) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private static int findFirstIndexAfter(List<ChatItem> items, long targetMs) {
        int lo = 0;
        int hi = items.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (items.get(mid).getOffsetMs() <= targetMs) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private boolean checkItem(ChatItem chatItem) {
        if (chatItem == null || chatItem.getAuthorName() == null) {
            return false;
        }

        String authorName = chatItem.getAuthorName();

        for (String spammer : BLACK_LIST) {
            if (authorName.toLowerCase().contains(spammer.toLowerCase())) {
                return false;
            }
        }

        return true;
    }

    private void updateLiveChatState() {
        if (getPlayerData().isLiveChatEnabled() || getPlayerData().isDanmakuEnabled()) {
            if (RxHelper.isAnyActionRunning(mChatAction) && mChatReceiver != null) {
                if (getPlayer() != null) {
                    getPlayer().setChatReceiver(mChatReceiver);
                }
            } else {
                openLiveChat();
            }
        } else {
            disposeActions();
        }
    }

    private void enableLiveChat(boolean enabled) {
        getPlayerData().setLiveChatEnabled(enabled);
        updateLiveChatState();

        if (mLiveChatKey != null && getPlayer() != null) {
            getPlayer().setButtonState(R.id.action_chat, enabled ? PlayerUI.BUTTON_ON : PlayerUI.BUTTON_OFF);
        }
    }

    private void enableDanmaku(boolean enabled, boolean userTriggered) {
        getPlayerData().setDanmakuEnabled(enabled);

        if (mLiveChatKey != null) {
            updateLiveChatState();
        } else if (mVideoId != null) {
            if (enabled) {
                if (mVodSource == VodSource.NONE && !RxHelper.isAnyActionRunning(mVodAction)) {
                    startVodDanmaku(userTriggered);
                }
            } else {
                disposeVodDanmaku();
                detachChatReceiver();
            }
        }

        if ((mLiveChatKey != null || mVideoId != null) && getPlayer() != null) {
            getPlayer().setButtonState(R.id.action_danmaku, enabled ? PlayerUI.BUTTON_ON : PlayerUI.BUTTON_OFF);
        }
    }

    private void placeChatLeft(boolean left) {
        if (mLiveChatKey != null) {
            getPlayerTweaksData().setChatPlacedLeft(left);
        } else {
            getPlayerTweaksData().setCommentsPlacedLeft(left);
        }
    }

    private boolean isChatPlacedLeft() {
        return mLiveChatKey != null ? getPlayerTweaksData().isChatPlacedLeft() : getPlayerTweaksData().isCommentsPlacedLeft();
    }
}
