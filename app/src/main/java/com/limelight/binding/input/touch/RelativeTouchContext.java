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
    private final Runnable[] buttonUpRunnables = new Runnable[]{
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

            // 长按触发右键点击（按下+抬起）
            longPressConsumed = true;
            conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_RIGHT);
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
    private boolean longPressConsumed;

    public RelativeTouchContext(NvConnection conn, int actionIndex,
                                int referenceWidth, int referenceHeight,
                                View view, PreferenceConfiguration prefConfig) {
        this.conn = conn;
        this.actionIndex = actionIndex;
        this.referenceWidth = referenceWidth;
        this.referenceHeight = referenceHeight;
        this.targetView = view;
        this.prefConfig = prefConfig;
        this.handler = new Handler(Looper.getMainLooper());
    }

    @Override
    public int getActionIndex() {
        return actionIndex;
    }

    private boolean isWithinTapBounds(int touchX, int touchY) {
        int xDelta = Math.abs(touchX - originalTouchX);
        int yDelta = Math.abs(touchY - originalTouchY);
        return xDelta <= TAP_MOVEMENT_THRESHOLD &&
                yDelta <= TAP_MOVEMENT_THRESHOLD;
    }

    private byte getMouseButtonIndex() {
        if (actionIndex == 1) {
            return MouseButtonPacket.BUTTON_RIGHT;
        } else {
            return MouseButtonPacket.BUTTON_LEFT;
        }
    }

    @Override
    public boolean touchDownEvent(int eventX, int eventY, long eventTime, boolean isNewFinger) {
        xFactor = referenceWidth / (double) targetView.getWidth();
        yFactor = referenceHeight / (double) targetView.getHeight();

        originalTouchX = lastTouchX = eventX;
        originalTouchY = lastTouchY = eventY;

        if (isNewFinger) {
            maxPointerCountInGesture = pointerCount;
            originalTouchTime = eventTime;
            cancelled = confirmedDrag = confirmedMove = confirmedScroll = false;
            distanceMoved = 0;
            longPressConsumed = false;

            if (actionIndex == 0) {
                long timeDelta = eventTime - lastTapTime;
                if (timeDelta < DOUBLE_TAP_TIME) {
                    // 在100ms内快速按下第二次，直接进入拖拽状态
                    isPotentialDoubleTap = true;
                    confirmedDrag = true;  // 立即确认拖拽
                    confirmedMove = true;  // 标记为已移动，避免长按

                    // 立即发送鼠标左键按下，开始拖拽
                    conn.sendMouseButtonDown(MouseButtonPacket.BUTTON_LEFT);

                    // 取消任何待处理的抬起任务
                    handler.removeCallbacks(buttonUpRunnables[MouseButtonPacket.BUTTON_LEFT - 1]);
                } else {
                    isPotentialDoubleTap = false;
                    handler.removeCallbacks(longPressRunnable);
                    handler.postDelayed(longPressRunnable, LONG_PRESS_TIME);
                }
            }
        }
        return true;
    }

    @Override
    public void touchUpEvent(int eventX, int eventY, long eventTime) {
        handler.removeCallbacks(longPressRunnable);

        if (cancelled) {
            return;
        }

        if (longPressConsumed) {
            longPressConsumed = false;
            return;
        }

        long duration = eventTime - originalTouchTime;
        boolean noMove = isWithinTapBounds(eventX, eventY) && distanceMoved < TAP_DISTANCE_THRESHOLD;

        if (confirmedDrag) {
            // 拖拽结束，抬起左键
            conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT);

            // 如果是双击拖拽（没有移动），更新lastTapTime以便后续双击识别
            if (isPotentialDoubleTap && noMove) {
                lastTapTime = eventTime;
                lastTapX = eventX;
                lastTapY = eventY;
            }
        } else if (noMove && actionIndex + 1 == maxPointerCountInGesture) {
            byte clickButton;
            if (isPotentialDoubleTap) {
                // 双击：发送左键点击
                clickButton = MouseButtonPacket.BUTTON_LEFT;
            } else {
                clickButton = getMouseButtonIndex();
            }

            // 发送一次点击（按下后延时抬起）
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
        // 计算本次移动距离并累加
        double delta = Math.sqrt(Math.pow(eventX - lastTouchX, 2) + Math.pow(eventY - lastTouchY, 2));
        distanceMoved += delta;

        if (confirmedMove || confirmedDrag) {
            return;
        }

        if (!isWithinTapBounds(eventX, eventY) || distanceMoved >= TAP_DISTANCE_THRESHOLD) {
            confirmedMove = true;
            handler.removeCallbacks(longPressRunnable);
        }
    }

    private void checkForConfirmedScroll() {
        confirmedScroll = (actionIndex == 0 && pointerCount == 2 && confirmedMove);
    }

    @Override
    public boolean touchMoveEvent(int eventX, int eventY, long eventTime) {
        if (cancelled) {
            return true;
        }

        if (eventX != lastTouchX || eventY != lastTouchY) {
            // 计算原始位移（相对于上一次触摸点）
            int rawDeltaX = eventX - lastTouchX;
            int rawDeltaY = eventY - lastTouchY;

            // 更新移动状态（累计距离，用于判断是否移动过）
            checkForConfirmedMove(eventX, eventY);
            checkForConfirmedScroll();

            if (actionIndex == 0) {
                // 将位移缩放到目标分辨率
                int scaledDeltaX = (int) Math.round((double) rawDeltaX * xFactor);
                int scaledDeltaY = (int) Math.round((double) rawDeltaY * yFactor);

                if (confirmedDrag) {
                    // 已经处于拖拽状态，实时发送移动
                    sendMovePacket(scaledDeltaX, scaledDeltaY);
                } else if (isPotentialDoubleTap) {
                    // 理论上不会执行到这里，因为双击按下时confirmedDrag已为true
                    // 但保留作为安全fallback
                } else {
                    // 普通移动（非双击场景）
                    if (pointerCount == 2 && confirmedScroll) {
                        // 双指滚动
                        conn.sendMouseHighResScroll((short) (scaledDeltaY * SCROLL_SPEED_FACTOR));
                    } else if (pointerCount == 1) {
                        // 单指移动
                        sendMovePacket(scaledDeltaX, scaledDeltaY);
                    }
                }

                lastTouchX = eventX;
                lastTouchY = eventY;
            } else {
                // 非主手指（右键等）只更新坐标，不处理移动
                lastTouchX = eventX;
                lastTouchY = eventY;
            }
        }
        return true;
    }

    /**
     * 发送鼠标移动包（考虑灵敏度设置）
     */
    private void sendMovePacket(int deltaX, int deltaY) {
        if (deltaX == 0 && deltaY == 0) return;

        if (prefConfig.absoluteMouseMode) {
            // 绝对坐标模式：将相对位移转换为绝对坐标
            conn.sendMouseMoveAsMousePosition(
                    (short) deltaX, (short) deltaY,
                    (short) targetView.getWidth(), (short) targetView.getHeight());
        } else {
            // 相对模式：应用灵敏度
            short finalX = (short) (deltaX * prefConfig.mouseTouchPadSensitityX * 0.01f);
            short finalY = (short) (deltaY * prefConfig.mouseTouchPadSensitityY * 0.01f);
            conn.sendMouseMove(finalX, finalY);
        }
    }

    @Override
    public void cancelTouch() {
        cancelled = true;
        handler.removeCallbacks(longPressRunnable);
        if (confirmedDrag) {
            conn.sendMouseButtonUp(MouseButtonPacket.BUTTON_LEFT);
        }
        if (longPressConsumed) {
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
        if (pointerCount > 1 && actionIndex == 0) {
            handler.removeCallbacks(longPressRunnable);
        }
    }
}