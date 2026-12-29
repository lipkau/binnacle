package net.lipkau.binnacle.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/** Signal bars or a battery in five steps: the most the phone sends over Bluetooth hands-free. */
public final class LevelView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean battery;
    private int lit;

    public LevelView(Context context, AttributeSet attributes) {
        super(context, attributes);
    }

    /** Signal from 0 to 5, or a battery from 0 to 100. Hidden while the level is unknown. */
    void show(boolean battery, int level) {
        this.battery = battery;
        lit = battery ? Math.round(level * Phones.STEPS / 100f) : level;
        setVisibility(level == Phones.UNKNOWN ? GONE : VISIBLE);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float step = (float) getWidth() / Phones.STEPS;
        for (int i = 0; i < Phones.STEPS; i++) {
            paint.setColor(getContext().getColor(i < lit ? R.color.chalk : R.color.hairline));
            float top = battery ? getHeight() * 0.2f : getHeight() * (1 - (i + 1f) / Phones.STEPS);
            float bottom = battery ? getHeight() * 0.8f : getHeight();
            canvas.drawRect(i * step, top, (i + 0.7f) * step, bottom, paint);
        }
        if (battery) {
            paint.setColor(getContext().getColor(R.color.mist));
            paint.setStrokeWidth(getHeight() * 0.08f);
            canvas.drawLine(0, getHeight() * 0.96f, (Phones.STEPS - 0.3f) * step, getHeight() * 0.96f, paint);
        }
    }
}
