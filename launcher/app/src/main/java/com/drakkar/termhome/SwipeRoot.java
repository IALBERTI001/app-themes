package com.drakkar.termhome;

import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;

import java.util.Collections;

/**
 * Root layout that turns a sideways swipe into a tab change. The page follows the finger.
 * Vertical scrolling, taps and long presses still go to the views inside: a swipe is only
 * taken over once the finger has clearly moved sideways, and the pressed view is then cancelled.
 */
class SwipeRoot extends LinearLayout {

    interface Pager {
        /** The part that slides with the finger. */
        View page();
        /** True if there is a tab on that side. dir: +1 = tab to the right, -1 = tab to the left. */
        boolean canGo(int dir);
        void go(int dir);
        /** False if a sideways drag at this window position belongs to someone else (typed search text). */
        boolean allowAt(int rawX, int rawY);
    }

    final Pager pager;
    final int slop;
    final float dens;
    VelocityTracker vt;
    int pointer = -1;
    float downX, downY, dragX;
    boolean watching, dragging;

    SwipeRoot(Context c, Pager p) {
        super(c);
        pager = p;
        dens = c.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(c).getScaledPagingTouchSlop();
    }

    /** Stop looking for a swipe until the next touch, for example after a long press did its job. */
    void ignoreGesture() { watching = false; }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        // Gesture navigation: without this a swipe that starts at the screen edge is Android's
        // "back" and jumps to HOME. Android has no size limit on this for the home app.
        if (Build.VERSION.SDK_INT >= 29)
            setSystemGestureExclusionRects(Collections.singletonList(new Rect(0, 0, r - l, b - t)));
    }

    // Every event passes here first, so the start point is known even when a child takes the touch.
    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            View page = pager.page();
            page.animate().cancel();
            page.setTranslationX(0);
            pointer = e.getPointerId(0);
            downX = e.getX(); downY = e.getY();
            dragging = false;
            watching = pager.allowAt((int) e.getRawX(), (int) e.getRawY());
            if (vt != null) vt.recycle();
            vt = VelocityTracker.obtain();
        }
        if (vt != null) vt.addMovement(e);
        boolean r = super.dispatchTouchEvent(e);
        int a = e.getActionMasked();
        // A flick so fast that it is only noticed at the lift: the lift went to cancel the pressed view.
        if (a == MotionEvent.ACTION_UP && dragging) release(e);
        if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) && vt != null) { vt.recycle(); vt = null; }
        return r;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) { return detect(e); }

    @Override
    public void requestDisallowInterceptTouchEvent(boolean disallow) {
        if (disallow) watching = false; // a list started to scroll: this touch is a scroll, not a swipe
        super.requestDisallowInterceptTouchEvent(disallow);
    }

    /** True once this touch is a sideways swipe. */
    boolean detect(MotionEvent e) {
        if (dragging) return true;
        if (!watching) return false;
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_POINTER_DOWN) { watching = false; return false; } // two fingers
        if (a != MotionEvent.ACTION_MOVE && a != MotionEvent.ACTION_UP) return false;
        int i = e.findPointerIndex(pointer);
        if (i < 0) return false;
        float dx = e.getX(i) - downX, dy = e.getY(i) - downY;
        if (Math.abs(dy) > slop && Math.abs(dy) >= Math.abs(dx)) { watching = false; return false; }
        if (Math.abs(dx) <= slop || Math.abs(dx) < 1.5f * Math.abs(dy)) return false;
        dragging = true;
        downX += dx > 0 ? slop : -slop; // start from here, so the page does not jump
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                if (detect(e)) drag(e);
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (dragging && e.getPointerId(e.getActionIndex()) == pointer) release(e);
                break;
            case MotionEvent.ACTION_UP:
                if (detect(e)) release(e);
                break;
            case MotionEvent.ACTION_CANCEL:
                if (dragging) settle(0);
                break;
        }
        return true; // also swipe on empty areas such as the clock
    }

    void drag(MotionEvent e) {
        int i = e.findPointerIndex(pointer);
        if (i < 0) return;
        dragX = e.getX(i) - downX;
        boolean open = pager.canGo(dragX < 0 ? 1 : -1);
        pager.page().setTranslationX(open ? dragX : dragX / 4f); // first / last tab: pulls back
    }

    void release(MotionEvent e) {
        // On a slow frame a whole swipe can arrive as one move plus the lift. That one move is
        // used up by taking the touch over, so measure again at the lift.
        int i = e.findPointerIndex(pointer);
        if (i >= 0) dragX = e.getX(i) - downX;
        float speed = 0;
        if (vt != null) { vt.computeCurrentVelocity(1000); speed = vt.getXVelocity(pointer); }
        int dir = dragX < 0 ? 1 : -1;
        boolean sameWay = speed == 0 || (speed < 0) == (dragX < 0);
        boolean flick = Math.abs(speed) > 300 * dens;
        boolean far = Math.abs(dragX) > Math.min(getWidth() / 4f, 110 * dens);
        boolean go = flick ? sameWay : far;
        settle(go && pager.canGo(dir) ? dir : 0);
    }

    /** Slide the page back (dir 0) or bring in the next tab from its own side. */
    void settle(int dir) {
        dragging = false;
        watching = false;
        View page = pager.page();
        if (dir != 0) {
            float left = Math.max(getWidth() / 4f, getWidth() - Math.abs(dragX));
            pager.go(dir);
            page.setTranslationX(dir * left);
        }
        page.animate().translationX(0).setDuration(dir != 0 ? 170 : 130).start();
        dragX = 0;
    }
}
