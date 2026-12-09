/*
 * SPDX-FileCopyrightText: 2026 The Paranoid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.phone;

import android.content.Context;
import android.graphics.Canvas;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

/** Gives the status bar icons the space they will occupy at their compact drawing scale. */
public class StatusBarIconLane extends FrameLayout {
    private static final float COMPACT_SCALE = 0.95f;
    private boolean mCompact;

    public StatusBarIconLane(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setCompact(boolean compact) {
        if (mCompact != compact) {
            mCompact = compact;
            requestLayout();
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        if (!mCompact || MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.EXACTLY) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }

        int width = MeasureSpec.getSize(widthMeasureSpec);
        int unscaledWidth = (int) (width / COMPACT_SCALE);
        super.onMeasure(MeasureSpec.makeMeasureSpec(unscaledWidth, MeasureSpec.EXACTLY),
                heightMeasureSpec);
        setMeasuredDimension(width, getMeasuredHeightAndState());
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        View content = getChildAt(0);
        if (content == null) {
            return;
        }
        LayoutParams params = (LayoutParams) content.getLayoutParams();
        int gravity = Gravity.getAbsoluteGravity(params.gravity, getLayoutDirection());
        content.setPivotX((gravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT
                ? content.getWidth() : 0f);
        content.setScaleX(mCompact ? COMPACT_SCALE : 1f);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (!mCompact) {
            super.dispatchDraw(canvas);
            return;
        }
        // Keep the full-height touch area for status bar controls.
        int saveCount = canvas.save();
        canvas.scale(1f, COMPACT_SCALE, 0f, getHeight() / 2f);
        super.dispatchDraw(canvas);
        canvas.restoreToCount(saveCount);
    }
}
