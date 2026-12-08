package com.libremobileos.freeform.server.ui;

import static com.libremobileos.freeform.server.util.Debug.dlog;

import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.WindowInsets;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class FreeformWindowManager {
    private static final HashMap<String, FreeformWindow> freeformWindows = new HashMap<>(1);
    // Last on-screen position per app, so reopening a window restores where the user left it.
    // Written from the binder thread (addWindow) and the UI thread (detachWindowView).
    private static final ConcurrentHashMap<String, Point> savedPositions = new ConcurrentHashMap<>();
    private static final ArrayList<FreeformWindow> attachedWindows = new ArrayList<>();
    // Order of minimized windows, used to stack their icons instead of letting them overlap.
    private static final ArrayList<String> minimizedOrder = new ArrayList<>();
    private static final String TAG = "FreeformWindowManager";
    private static final int CASCADE_OFFSET_DP = 24;
    private static final int CASCADE_STEPS = 5;
    private static final int HOST_FLAGS =
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                    | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;

    private static WindowManager windowManager;
    private static FreeformWindowHost hostView;
    private static WindowManager.LayoutParams hostParams;
    // Positions survive system_server restarts; the in-memory map avoids repeated disk reads.
    private static SharedPreferences positionPrefs;

    public static void addWindow(
            Handler handler, Context context,
            String packageName, String activityName, int userId, int taskId,
            PendingIntent pendingIntent, int width, int height, int densityDpi) {
        AppConfig appConfig = new AppConfig(packageName, activityName, pendingIntent, userId, taskId);
        FreeformConfig freeformConfig = new FreeformConfig(width, height, densityDpi);
        FreeformWindow window = new FreeformWindow(handler, context, appConfig, freeformConfig);
        ensurePositionPrefs(context);
        String storedPosition = positionPrefs.getString(window.getFreeformId(), null);
        if (storedPosition != null && !savedPositions.containsKey(window.getFreeformId())) {
            String[] parts = storedPosition.split(",");
            if (parts.length == 2) {
                try {
                    savedPositions.put(window.getFreeformId(), new Point(
                            Integer.parseInt(parts[0]), Integer.parseInt(parts[1])));
                } catch (NumberFormatException ignored) {
                    // Corrupted entry: fall back to the cascade position.
                }
            }
        }
        Point savedPosition = savedPositions.get(window.getFreeformId());
        if (savedPosition != null) {
            window.setCascadeOffset(savedPosition.x, savedPosition.y);
        } else {
            int cascadeIndex;
            synchronized (freeformWindows) {
                cascadeIndex = freeformWindows.size() % CASCADE_STEPS;
            }
            int cascadeOffset = Math.round(CASCADE_OFFSET_DP
                    * context.getResources().getDisplayMetrics().density) * cascadeIndex;
            window.setCascadeOffset(cascadeOffset, cascadeOffset);
        }
        dlog(TAG, "addWindow: " + packageName + "/" + activityName + ", freeformId=" + window.getFreeformId()
                + ", existing freeformWindows=" + freeformWindows);
        // Replace atomically: the old window must not evict the new one from the map when it dies.
        FreeformWindow oldWindow;
        synchronized (freeformWindows) {
            oldWindow = freeformWindows.put(window.getFreeformId(), window);
        }
        if (oldWindow != null) {
            oldWindow.close();
        }
    }

    /**
     * Removes {@code window} only if it is still the window registered for its id.
     */
    public static void removeWindow(FreeformWindow window) {
        synchronized (freeformWindows) {
            freeformWindows.remove(window.getFreeformId(), window);
        }
    }

    public static java.util.List<String> getFreeformIds() {
        synchronized (freeformWindows) {
            return new ArrayList<>(freeformWindows.keySet());
        }
    }

    public static void bringToFront(String freeformId) {
        FreeformWindow window;
        synchronized (freeformWindows) {
            window = freeformWindows.get(freeformId);
        }
        if (window != null) {
            window.bringToFrontFromBinder();
        }
    }

    public static void minimizeWindow(String freeformId) {
        FreeformWindow window;
        synchronized (freeformWindows) {
            window = freeformWindows.get(freeformId);
        }
        if (window != null) {
            window.minimizeFromBinder();
        }
    }

    public static boolean isMinimized(String freeformId) {
        FreeformWindow window;
        synchronized (freeformWindows) {
            window = freeformWindows.get(freeformId);
        }
        return window != null && window.isMinimized();
    }

    /**
     * Slot occupied by a minimized window. Slots are reused so icons stack instead of overlapping.
     */
    public static synchronized int acquireMinimizedSlot(String freeformId) {
        int index = minimizedOrder.indexOf(freeformId);
        if (index < 0) {
            minimizedOrder.add(freeformId);
            index = minimizedOrder.size() - 1;
        }
        return index;
    }

    public static synchronized void releaseMinimizedSlot(String freeformId) {
        int index = minimizedOrder.indexOf(freeformId);
        if (index < 0) {
            return;
        }
        minimizedOrder.remove(index);
        for (int i = index; i < minimizedOrder.size(); i++) {
            FreeformWindow window;
            synchronized (freeformWindows) {
                window = freeformWindows.get(minimizedOrder.get(i));
            }
            if (window != null) {
                window.repositionMinimizedIcon(i);
            }
        }
    }

    /**
     * @param freeformId packageName,activityName,userId
     */
    public static void removeWindow(String freeformId, boolean close) {
        FreeformWindow removedWindow;
        synchronized (freeformWindows) {
            removedWindow = freeformWindows.remove(freeformId);
        }
        if (close && removedWindow != null)
            removedWindow.close();
    }

    public static void removeWindow(String freeformId) {
        removeWindow(freeformId, false /*close*/);
    }

    public static synchronized boolean attachWindowView(FreeformWindow window) {
        try {
            ensureHost(window);
            View windowView = window.getFreeformLayout();
            if (windowView.getParent() != null) {
                ((ViewGroup) windowView.getParent()).removeView(windowView);
            }
            hostView.addView(windowView, createChildLayoutParams(window));
            updateChildTranslation(windowView, window.getWindowParams());
            attachedWindows.add(window);
            hostView.bringChildToFront(windowView);
            updateHostSecureFlag();
            hostView.requestLayout();
            hostView.invalidate();
            return true;
        } catch (RuntimeException exception) {
            dlog(TAG, "attachWindowView failed: " + exception);
            return false;
        }
    }

    public static synchronized void updateWindowLayout(FreeformWindow window) {
        if (hostView == null || window.getFreeformLayout().getParent() != hostView) {
            return;
        }
        View windowView = window.getFreeformLayout();
        windowView.setLayoutParams(createChildLayoutParams(window));
        updateChildTranslation(windowView, window.getWindowParams());
        hostView.requestLayout();
        hostView.invalidate();
    }

    public static synchronized void bringToFront(FreeformWindow window) {
        if (hostView == null || window.getFreeformLayout().getParent() != hostView) {
            return;
        }
        hostView.bringChildToFront(window.getFreeformLayout());
        hostView.invalidate();
    }

    public static synchronized void updateWindowSecurity(FreeformWindow window) {
        if (hostView == null || window.getFreeformLayout().getParent() != hostView) {
            return;
        }
        updateHostSecureFlag();
    }

    public static synchronized int getHostWidth() {
        return hostView != null ? hostView.getWidth() : 0;
    }

    public static synchronized int getHostHeight() {
        return hostView != null ? hostView.getHeight() : 0;
    }

    public static synchronized WindowInsets getHostWindowInsets() {
        return hostView != null ? hostView.getRootWindowInsets() : null;
    }

    public static void runWhenHostMatchesSize(int expectedWidth, int expectedHeight, Runnable action) {
        final FreeformWindowHost currentHost;
        synchronized (FreeformWindowManager.class) {
            currentHost = hostView;
        }
        if (currentHost == null) {
            return;
        }

        final AtomicBoolean dispatched = new AtomicBoolean(false);
        final View.OnLayoutChangeListener[] listenerHolder = new View.OnLayoutChangeListener[1];
        final Runnable dispatch = new Runnable() {
            @Override
            public void run() {
                if (!dispatched.compareAndSet(false, true)) {
                    return;
                }
                currentHost.removeOnLayoutChangeListener(listenerHolder[0]);
                currentHost.post(action);
            }
        };
        listenerHolder[0] = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View view, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (right - left == expectedWidth && bottom - top == expectedHeight) {
                    dispatch.run();
                }
            }
        };

        if (currentHost.getWidth() == expectedWidth && currentHost.getHeight() == expectedHeight) {
            dispatch.run();
            return;
        }
        currentHost.addOnLayoutChangeListener(listenerHolder[0]);
        if (currentHost.getWidth() == expectedWidth && currentHost.getHeight() == expectedHeight) {
            dispatch.run();
        }
    }

    public static void detachWindowView(FreeformWindow window) {
        // Remember the last real position; a minimized window stores the icon position instead.
        if (!window.getFreeformConfig().isHangUp()) {
            WindowManager.LayoutParams params = window.getWindowParams();
            savedPositions.put(window.getFreeformId(), new Point(params.x, params.y));
            if (positionPrefs != null) {
                positionPrefs.edit()
                        .putString(window.getFreeformId(), params.x + "," + params.y)
                        .apply();
            }
        }
        final FreeformWindowHost detachedHost;
        final WindowManager detachedWindowManager;
        final boolean removeHost;
        synchronized (FreeformWindowManager.class) {
            if (hostView == null) {
                return;
            }
            detachedHost = hostView;
            detachedWindowManager = windowManager;
            attachedWindows.remove(window);
            removeHost = attachedWindows.isEmpty();
            if (removeHost) {
                hostView = null;
                hostParams = null;
                windowManager = null;
            }
        }

        // View removal sends accessibility events that acquire WindowManager's global lock.
        // Keeping the FreeformWindowManager monitor here caused a lock inversion on task close.
        detachedHost.removeView(window.getFreeformLayout());
        if (removeHost) {
            detachedWindowManager.removeViewImmediate(detachedHost);
            return;
        }

        synchronized (FreeformWindowManager.class) {
            if (hostView != detachedHost) {
                return;
            }
            updateHostSecureFlag();
            hostView.requestLayout();
            hostView.invalidate();
        }
    }

    private static synchronized void ensurePositionPrefs(Context context) {
        if (positionPrefs == null) {
            positionPrefs = context.getSharedPreferences(
                    "freeform_window_positions", Context.MODE_PRIVATE);
        }
    }

    private static void ensureHost(FreeformWindow window) {
        if (hostView != null) {
            return;
        }
        windowManager = window.getWindowManager();
        hostView = new FreeformWindowHost(window.getContext());
        hostView.setClipChildren(false);
        hostView.setClipToPadding(false);
        hostView.setClipToOutline(false);
        hostParams = new WindowManager.LayoutParams();
        hostParams.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        hostParams.width = WindowManager.LayoutParams.MATCH_PARENT;
        hostParams.height = WindowManager.LayoutParams.MATCH_PARENT;
        hostParams.flags = HOST_FLAGS;
        hostParams.format = PixelFormat.RGBA_8888;
        // The host must cover the whole display. Individual windows handle their own
        // system-bar-safe bounds, so fitting this host would apply those insets twice.
        hostParams.setFitInsetsTypes(0);
        hostParams.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        windowManager.addView(hostView, hostParams);
    }

    private static FrameLayout.LayoutParams createChildLayoutParams(FreeformWindow window) {
        WindowManager.LayoutParams params = window.getWindowParams();
        return new FrameLayout.LayoutParams(params.width, params.height, Gravity.CENTER);
    }

    private static void updateChildTranslation(
            View windowView, WindowManager.LayoutParams params) {
        windowView.setTranslationX(params.x);
        windowView.setTranslationY(params.y);
    }

    private static void updateHostSecureFlag() {
        int flags = HOST_FLAGS;
        for (FreeformWindow attachedWindow : attachedWindows) {
            if ((attachedWindow.getWindowParams().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) {
                flags |= WindowManager.LayoutParams.FLAG_SECURE;
                break;
            }
        }
        if (hostParams.flags != flags) {
            hostParams.flags = flags;
            windowManager.updateViewLayout(hostView, hostParams);
        }
    }

    private static final class FreeformWindowHost extends FrameLayout
            implements ViewTreeObserver.OnComputeInternalInsetsListener {
        FreeformWindowHost(Context context) {
            super(context);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getViewTreeObserver().addOnComputeInternalInsetsListener(this);
        }

        @Override
        protected void onDetachedFromWindow() {
            getViewTreeObserver().removeOnComputeInternalInsetsListener(this);
            super.onDetachedFromWindow();
        }

        @Override
        public void onComputeInternalInsets(ViewTreeObserver.InternalInsetsInfo inoutInfo) {
            inoutInfo.setTouchableInsets(ViewTreeObserver.InternalInsetsInfo.TOUCHABLE_INSETS_REGION);
            inoutInfo.touchableRegion.setEmpty();
            for (int index = 0; index < getChildCount(); index++) {
                View child = getChildAt(index);
                if (child.getVisibility() == View.VISIBLE) {
                    int translationX = Math.round(child.getTranslationX());
                    int translationY = Math.round(child.getTranslationY());
                    inoutInfo.touchableRegion.op(
                            child.getLeft() + translationX,
                            child.getTop() + translationY,
                            child.getRight() + translationX,
                            child.getBottom() + translationY,
                            android.graphics.Region.Op.UNION);
                }
            }
        }
    }
}
