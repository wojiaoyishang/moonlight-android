package com.limelight.binding.input.touch;

import android.os.Handler;
import android.os.Looper;
import android.view.View;

import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.input.MouseButtonPacket;
import com.limelight.preferences.PreferenceConfiguration;

public class RelativeTouchContext implements TouchContext {
    private int lastTouchX = 0;
    private int lastTouchY = 0;
    private int originalTouchX = 0;
    private int originalTouchY = 0;
    private long originalTouchTime = 0;
    private boolean cancelled;
    private boolean confirmedMove;
    private boolean confirmedDrag;
    private boolean confirmedScroll;
    private double distanceMoved;
    private double xFactor, yFactor;
    private int pointerCount;
    private int maxPointerCountInGesture;
    private final NvConnection conn;
    private final int actionIndex;
    private final int referenceWidth;
    private final int referenceHeight;
    private final View targetView;
    private final PreferenceConfiguration prefConfig;
    private final Handler handler;

    // Indexed by MouseButtonPacket.BUTTON_XXX - 1
    private final Runnable[] buttonUpRunnables = new Runnable[] {
            new Runnable() {
                @Override
                public void run() {
                    conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT);
                }
            },
            new Runnable() {
                @Override
                public void run() {
                    conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_MIDDLE);
                }
            },
            new Runnable() {
                @Override
                public void run() {
                    conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT);
                }
            },
            new Runnable() {
                @Override
                public void run() {
                    conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_X1);
                }
            },
            new Runnable() {
                @Override
                public void run() {
                    conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_X2);
                }
            }
    };

    private final Runnable longPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (cancelled || confirmedMove || confirmedDrag || confirmedScroll ||
                    pointerCount != 1 ||
                    distanceMoved >= TAP_DISTANCE_THRESHOLD ||
                    !isWithinTapBounds(lastTouchX, lastTouchY)) {
                return;
            }

            // 手指按下 300ms 后立即发送完整的右键点击（DOWN + UP）
            // 这样右键菜单会在手指仍然按住时立即弹出
            longPressConsumed = true;
            conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT);
            // 立即发送抬起（或延迟 30ms 让系统有时间处理菜单弹出，更稳定）
            handler.postDelayed(() -> {
                conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT);
            }, 30);
        }
    };

    private static final int TAP_MOVEMENT_THRESHOLD = 20;
    private static final int TAP_DISTANCE_THRESHOLD = 25;
    private static final int TAP_TIME_THRESHOLD = 250;
    private static final int LONG_PRESS_TIME = 300;
    private static final int DOUBLE_TAP_TIME = 100;
    private static final int SCROLL_SPEED_FACTOR = 5;

    private long lastTapTime = 0;
    private int lastTapX = 0;
    private int lastTapY = 0;
    private boolean isPotentialDoubleTap;
    private boolean longPressConsumed;   // 新增：标记是否已触发长按右键

    public RelativeTouchContext(NvConnection conn, int actionIndex,
                                int referenceWidth, int referenceHeight,
                                View view, PreferenceConfiguration prefConfig)
    {
        this.conn = conn;
        this.actionIndex = actionIndex;
        this.referenceWidth = referenceWidth;
        this.referenceHeight = referenceHeight;
        this.targetView = view;
        this.prefConfig = prefConfig;
        this.handler = new Handler(Looper.getMainLooper());
    }

    @Override
    public int getActionIndex()
    {
        return actionIndex;
    }

    private boolean isWithinTapBounds(int touchX, int touchY)
    {
        int xDelta = Math.abs(touchX - originalTouchX);
        int yDelta = Math.abs(touchY - originalTouchY);
        return xDelta <= TAP_MOVEMENT_THRESHOLD &&
                yDelta <= TAP_MOVEMENT_THRESHOLD;
    }

    private byte getMouseButtonIndex()
    {
        if (actionIndex == 1) {
            return MouseButtonPacket.BUTTON_RIGHT;
        }
        else {
            return MouseButtonPacket.BUTTON_LEFT;
        }
    }

    @Override
    public boolean touchDownEvent(int eventX, int eventY, long eventTime, boolean isNewFinger)
    {
        xFactor = referenceWidth / (double)targetView.getWidth();
        yFactor = referenceHeight / (double)targetView.getHeight();

        originalTouchX = lastTouchX = eventX;
        originalTouchY = lastTouchY = eventY;

        if (isNewFinger) {
            maxPointerCountInGesture = pointerCount;
            originalTouchTime = eventTime;
            cancelled = confirmedDrag = confirmedMove = confirmedScroll = false;
            distanceMoved = 0;
            isPotentialDoubleTap = false;
            longPressConsumed = false;        // 重置长按标记

            if (actionIndex == 0) {
                long timeDelta = eventTime - lastTapTime;
                if (timeDelta < DOUBLE_TAP_TIME) {
                    isPotentialDoubleTap = true;
                }

                // 只有不是潜在双击时才启动长按检测
                // （保证快速双击第二下即使按住超过300ms也仍是左键双击）
                if (!isPotentialDoubleTap) {
                    handler.removeCallbacks(longPressRunnable);
                    handler.postDelayed(longPressRunnable, LONG_PRESS_TIME);
                }
            }
        }
        return true;
    }

    @Override
    public void touchUpEvent(int eventX, int eventY, long eventTime)
    {
        handler.removeCallbacks(longPressRunnable);   // 清理定时器

        if (cancelled) {
            return;
        }

        // 如果已经触发了长按右键，则松手时什么都不发送
        if (longPressConsumed) {
            longPressConsumed = false;
            return;
        }

        long duration = eventTime - originalTouchTime;
        boolean noMove = isWithinTapBounds(eventX, eventY) && distanceMoved < TAP_DISTANCE_THRESHOLD;

        if (confirmedDrag) {
            conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT);
        } else if (noMove && actionIndex + 1 == maxPointerCountInGesture) {
            byte clickButton;
            if (isPotentialDoubleTap) {
                clickButton = MouseButtonPacket.BUTTON_LEFT;
            } else {
                clickButton = getMouseButtonIndex();   // 短按正常点击（主指左键、副指右键）
            }

            conn.sendMouseButtonDown(clickButton);
            Runnable buttonUpRunnable = buttonUpRunnables[clickButton - 1];
            handler.removeCallbacks(buttonUpRunnable);
            handler.postDelayed(buttonUpRunnable, 100);

            if (clickButton == MouseButtonPacket.BUTTON_LEFT && duration <= LONG_PRESS_TIME) {
                lastTapTime = eventTime;
                lastTapX = eventX;
                lastTapY = eventY;
            }
        }
    }

    private void checkForConfirmedMove(int eventX, int eventY) {
        if (confirmedMove || confirmedDrag) {
            return;
        }
        if (!isWithinTapBounds(eventX, eventY)) {
            confirmedMove = true;
            handler.removeCallbacks(longPressRunnable);
            return;
        }
        distanceMoved += Math.sqrt(Math.pow(eventX - lastTouchX, 2) + Math.pow(eventY - lastTouchY, 2));
        if (distanceMoved >= TAP_DISTANCE_THRESHOLD) {
            confirmedMove = true;
            handler.removeCallbacks(longPressRunnable);
        }
    }

    private void checkForConfirmedScroll() {
        confirmedScroll = (actionIndex == 0 && pointerCount == 2 && confirmedMove);
    }

    @Override
    public boolean touchMoveEvent(int eventX, int eventY, long eventTime)
    {
        if (cancelled) {
            return true;
        }

        if (eventX != lastTouchX || eventY != lastTouchY)
        {
            checkForConfirmedMove(eventX, eventY);
            checkForConfirmedScroll();

            if (actionIndex == 0) {
                if (isPotentialDoubleTap && confirmedMove && !confirmedDrag) {
                    conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_LEFT);
                    confirmedDrag = true;
                }

                int deltaX = eventX - lastTouchX;
                int deltaY = eventY - lastTouchY;

                deltaX = (int) Math.round((double) Math.abs(deltaX) * xFactor);
                deltaY = (int) Math.round((double) Math.abs(deltaY) * yFactor);

                if (eventX < lastTouchX) deltaX = -deltaX;
                if (eventY < lastTouchY) deltaY = -deltaY;

                if (pointerCount == 2) {
                    if (confirmedScroll) {
                        conn.sendMouseHighResScroll((short)(deltaY * SCROLL_SPEED_FACTOR));
                    }
                } else {
                    if (prefConfig.absoluteMouseMode) {
                        conn.sendMouseMoveAsMousePosition(
                                (short) deltaX,
                                (short) deltaY,
                                (short) targetView.getWidth(),
                                (short) targetView.getHeight());
                    }
                    else {
                        conn.sendMouseMove((short) (deltaX*prefConfig.mouseTouchPadSensitityX*0.01f),
                                (short) (deltaY*prefConfig.mouseTouchPadSensitityY*0.01f));
                    }
                }

                if (deltaX != 0) lastTouchX = eventX;
                if (deltaY != 0) lastTouchY = eventY;
            }
            else {
                lastTouchX = eventX;
                lastTouchY = eventY;
            }
        }
        return true;
    }

    @Override
    public void cancelTouch() {
        cancelled = true;
        handler.removeCallbacks(longPressRunnable);
        if (confirmedDrag) {
            conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT);
        }
        if (longPressConsumed) {
            // 长按已触发，取消时补发抬起（防止按钮卡住）
            conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_RIGHT);
            longPressConsumed = false;
        }
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setPointerCount(int pointerCount) {
        this.pointerCount = pointerCount;
        if (pointerCount > maxPointerCountInGesture) {
            maxPointerCountInGesture = pointerCount;
        }
        // 多指出现时取消长按
        if (pointerCount > 1 && actionIndex == 0) {
            handler.removeCallbacks(longPressRunnable);
        }
    }
}