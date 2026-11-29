package com.liskovsoft.smartyoutubetv2.tv.ui.widgets.chat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Looper;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Choreographer;
import android.view.View;

import androidx.annotation.Nullable;

import com.liskovsoft.smartyoutubetv2.common.app.models.playback.ui.ChatReceiver;
import com.liskovsoft.smartyoutubetv2.common.prefs.PlayerData;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Lightweight scrolling danmaku overlay for live chat messages (message text only).
 */
public class DanmakuView extends View {
    private static final int MAX_LINES = 8;
    private static final int MAX_ITEMS = 40;
    private static final int MAX_BITMAP_WIDTH = 2048;
    private static final int DANMAKU_ALPHA = 230;
    private static final float DURATION_SEC = 10.0f;
    private static final float TEXT_SIZE_SP = 22f;
    private static final float STROKE_WIDTH_DP = 3f;
    private static final float TOP_MARGIN_DP = 24f;
    private static final float MIN_GAP_DP = 40f;

    private final List<DanmakuItem> mItems = new ArrayList<>();
    private final Paint mFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mBitmapPaint = new Paint();
    private final Choreographer.FrameCallback mFrameCallback = this::onFrame;

    private float mLineHeight;
    private float mTopMargin;
    private float mMinGap;
    private float mTextAscent;
    private float mTextTop;
    private float mTextHeight;
    private int mStrokePad;
    private long mLastFrameNanos;
    private boolean mFrameScheduled;

    private ChatReceiver mChatReceiver;
    private ChatReceiver.Callback mCallback;

    static class DanmakuItem {
        final String text;
        final int line;
        final float width;
        final float speed;
        final float y;
        final int drawY;
        @Nullable
        Bitmap bitmap;
        float x;

        DanmakuItem(String text, int line, float x, float y, float width, float speed) {
            this(text, line, x, y, Math.round(y), width, speed, null);
        }

        DanmakuItem(String text, int line, float x, float y, int drawY, float width, float speed, @Nullable Bitmap bitmap) {
            this.text = text;
            this.line = line;
            this.x = x;
            this.y = y;
            this.drawY = drawY;
            this.width = width;
            this.speed = speed;
            this.bitmap = bitmap;
        }

        void recycle() {
            if (bitmap != null) {
                bitmap.recycle();
                bitmap = null;
            }
        }
    }

    public DanmakuView(Context context) {
        super(context);
        init(context);
    }

    public DanmakuView(Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public DanmakuView(Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        setFocusable(false);
        setClickable(false);

        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        float textSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TEXT_SIZE_SP, dm);
        float strokeWidthPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, STROKE_WIDTH_DP, dm);
        mTopMargin = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, TOP_MARGIN_DP, dm);
        mMinGap = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, MIN_GAP_DP, dm);

        mFillPaint.setColor(Color.WHITE);
        mFillPaint.setTextSize(textSizePx);
        mFillPaint.setTypeface(Typeface.DEFAULT_BOLD);
        mFillPaint.setStyle(Paint.Style.FILL);

        mStrokePaint.setColor(Color.BLACK);
        mStrokePaint.setTextSize(textSizePx);
        mStrokePaint.setTypeface(Typeface.DEFAULT_BOLD);
        mStrokePaint.setStyle(Paint.Style.STROKE);
        mStrokePaint.setStrokeWidth(strokeWidthPx);
        mStrokePaint.setStrokeJoin(Paint.Join.ROUND);
        mStrokePaint.setStrokeCap(Paint.Cap.ROUND);

        mBitmapPaint.setAlpha(DANMAKU_ALPHA);
        mBitmapPaint.setFilterBitmap(false);
        mBitmapPaint.setAntiAlias(false);

        Paint.FontMetrics fm = mFillPaint.getFontMetrics();
        mTextAscent = -fm.ascent;
        mTextTop = -fm.top;
        mTextHeight = fm.bottom - fm.top;
        mLineHeight = (fm.descent - fm.ascent) * 1.35f;
        mStrokePad = (int) Math.ceil(strokeWidthPx * 0.5f) + 1;
    }

    public void setChatReceiver(ChatReceiver chatReceiver) {
        boolean enabled = chatReceiver != null && PlayerData.instance(getContext()).isDanmakuEnabled();

        if (!enabled) {
            detachReceiver();
            clear();
            setVisibility(View.GONE);
            return;
        }

        if (mChatReceiver == chatReceiver && getVisibility() == View.VISIBLE) {
            return;
        }

        detachReceiver();
        clear();

        mChatReceiver = chatReceiver;
        setVisibility(View.VISIBLE);

        mCallback = chatItem -> {
            if (chatItem == null || chatItem.getMessage() == null) {
                return;
            }
            String text = chatItem.getMessage().replace('\n', ' ').trim();
            if (text.isEmpty()) {
                return;
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                addDanmaku(text);
            } else {
                post(() -> addDanmaku(text));
            }
        };
        mChatReceiver.setCallback(mCallback);
    }

    private void detachReceiver() {
        if (mChatReceiver != null && mCallback != null) {
            mChatReceiver.removeCallback(mCallback);
        }
        mChatReceiver = null;
        mCallback = null;
    }

    public void addDanmaku(String text) {
        if (getVisibility() != View.VISIBLE || mItems.size() >= MAX_ITEMS) {
            return;
        }

        int viewWidth = getWidth();
        int viewHeight = getHeight();
        if (viewWidth <= 0 || viewHeight <= 0) {
            return;
        }

        float textWidth = mFillPaint.measureText(text);
        float itemWidth = textWidth + mStrokePad * 2;
        float speed = (viewWidth + itemWidth) / DURATION_SEC;
        int maxLines = Math.max(1, Math.min(MAX_LINES, (int) ((viewHeight * 0.5f - mTopMargin) / mLineHeight)));

        // shortcut: drops excess messages when all lanes are full during chat floods; add queue/layering if needed
        int lane = findAvailableLane(mItems, maxLines, viewWidth, speed, mMinGap);
        if (lane < 0) {
            return;
        }

        float baselineY = mTopMargin + lane * mLineHeight + mTextAscent;
        int drawY = Math.round(baselineY - mTextTop - mStrokePad);
        Bitmap bitmap = renderTextBitmap(text, textWidth);
        mItems.add(new DanmakuItem(text, lane, viewWidth, baselineY, drawY, itemWidth, speed, bitmap));
        scheduleNextFrame();
    }

    @Nullable
    private Bitmap renderTextBitmap(String text, float textWidth) {
        int bmpW = (int) Math.ceil(textWidth) + mStrokePad * 2;
        int bmpH = (int) Math.ceil(mTextHeight) + mStrokePad * 2;
        if (bmpW <= 0 || bmpH <= 0 || bmpW > MAX_BITMAP_WIDTH) {
            return null;
        }
        try {
            Bitmap bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            float baselineY = mStrokePad + mTextTop;
            canvas.drawText(text, mStrokePad, baselineY, mStrokePaint);
            canvas.drawText(text, mStrokePad, baselineY, mFillPaint);
            return bitmap;
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    /**
     * Picks the first lane whose trailing item has cleared the right edge and won't be caught before exiting left.
     */
    static int findAvailableLane(List<DanmakuItem> activeItems, int maxLines, float viewWidth, float newSpeed, float minGap) {
        DanmakuItem[] rightmostPerLane = new DanmakuItem[maxLines];

        for (DanmakuItem item : activeItems) {
            if (item.line >= 0 && item.line < maxLines) {
                DanmakuItem prev = rightmostPerLane[item.line];
                if (prev == null || (item.x + item.width) > (prev.x + prev.width)) {
                    rightmostPerLane[item.line] = item;
                }
            }
        }

        for (int line = 0; line < maxLines; line++) {
            DanmakuItem last = rightmostPerLane[line];
            if (last == null) {
                return line;
            }
            float tail = last.x + last.width;
            if (tail + minGap > viewWidth) {
                continue;
            }
            float timeToExit = last.speed > 0 ? tail / last.speed : 0f;
            if (viewWidth - newSpeed * timeToExit >= minGap) {
                return line;
            }
        }

        return -1;
    }

    static float sanitizeSpeed(float speed) {
        return !Float.isInfinite(speed) && speed > 0f ? speed : 1.0f;
    }

    static float computeDeltaSec(long lastFrameNanos, long frameTimeNanos) {
        if (lastFrameNanos == 0 || frameTimeNanos <= lastFrameNanos) {
            return 0f;
        }
        return Math.min(0.05f, (frameTimeNanos - lastFrameNanos) / 1_000_000_000f);
    }

    private void scheduleNextFrame() {
        if (!mFrameScheduled && !mItems.isEmpty()) {
            mFrameScheduled = true;
            Choreographer.getInstance().postFrameCallback(mFrameCallback);
        }
    }

    private void cancelNextFrame() {
        if (mFrameScheduled) {
            Choreographer.getInstance().removeFrameCallback(mFrameCallback);
            mFrameScheduled = false;
        }
        mLastFrameNanos = 0;
    }

    private void onFrame(long frameTimeNanos) {
        mFrameScheduled = false;

        if (mItems.isEmpty() || getVisibility() != View.VISIBLE) {
            mLastFrameNanos = 0;
            return;
        }

        float dt = computeDeltaSec(mLastFrameNanos, frameTimeNanos);
        mLastFrameNanos = frameTimeNanos;

        if (dt > 0f) {
            float speedScale = sanitizeSpeed(PlayerData.instance(getContext()).getDanmakuSpeed());
            Iterator<DanmakuItem> it = mItems.iterator();
            while (it.hasNext()) {
                DanmakuItem item = it.next();
                item.x -= item.speed * speedScale * dt;
                if (item.x + item.width < 0) {
                    it.remove();
                    item.recycle();
                }
            }
        }

        invalidate();

        if (!mItems.isEmpty()) {
            scheduleNextFrame();
        } else {
            mLastFrameNanos = 0;
        }
    }

    public void clear() {
        cancelNextFrame();
        for (DanmakuItem item : mItems) {
            item.recycle();
        }
        mItems.clear();
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        for (DanmakuItem item : mItems) {
            int drawX = Math.round(item.x);
            if (item.bitmap != null) {
                canvas.drawBitmap(item.bitmap, drawX, item.drawY, mBitmapPaint);
            } else {
                float textX = drawX + mStrokePad;
                canvas.drawText(item.text, textX, item.y, mStrokePaint);
                canvas.drawText(item.text, textX, item.y, mFillPaint);
            }
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        detachReceiver();
        clear();
    }
}
