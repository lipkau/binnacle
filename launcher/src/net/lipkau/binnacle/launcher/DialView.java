package net.lipkau.binnacle.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.text.format.DateFormat;
import android.util.AttributeSet;
import android.view.View;

import java.util.Calendar;
import java.util.Locale;

/** The time on a compass card, with the speed below it: the lit ticks are the minutes, the needle is the hour. */
public final class DialView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path needle = new Path();
    private final Typeface light = Typeface.create("sans-serif-light", Typeface.NORMAL);

    private int speed = UnitSettings.UNKNOWN;

    public DialView(Context context, AttributeSet attributes) {
        super(context, attributes);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setFontFeatureSettings("tnum");
    }

    /** km/h, or UnitSettings.UNKNOWN to leave it out. */
    void showSpeed(int speed) {
        this.speed = speed;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        Calendar now = Calendar.getInstance();
        int minute = now.get(Calendar.MINUTE);
        float x = getWidth() / 2f;
        float y = getHeight() / 2f;
        float r = Math.min(x, y);

        paint.setTypeface(light);
        paint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 60; i++) {
            boolean five = i % 5 == 0;
            paint.setStrokeWidth(r * (five ? 0.016f : 0.009f));
            paint.setColor(getContext().getColor(i <= minute ? R.color.brass : R.color.hairline));
            canvas.save();
            canvas.rotate(i * 6, x, y);
            canvas.drawLine(x, y - r * 0.98f, x, y - r * (five ? 0.88f : 0.92f), paint);
            canvas.restore();
        }

        needle.rewind();
        needle.moveTo(x, y - r * 0.85f);
        needle.lineTo(x - r * 0.06f, y - r * 0.69f);
        needle.lineTo(x + r * 0.06f, y - r * 0.69f);
        needle.close();
        paint.setColor(getContext().getColor(R.color.chalk));
        canvas.save();
        canvas.rotate((now.get(Calendar.HOUR) + minute / 60f) * 30, x, y);
        canvas.drawPath(needle, paint);
        canvas.restore();

        paint.setTextSize(r * 0.5f);
        canvas.drawText(time(now), x, y + r * 0.14f, paint);
        paint.setColor(getContext().getColor(R.color.mist));
        paint.setTextSize(r * 0.12f);
        canvas.drawText(date(now), x, y + r * 0.36f, paint);
        String description = time(now) + ", " + date(now);
        if (speed != UnitSettings.UNKNOWN) {
            drawSpeed(canvas, x, y + r * 0.67f, r);
            description += ", " + getContext().getString(R.string.speed, speed);
        }
        setContentDescription(description);
    }

    /** The number stays centred, so that it doesn't move while its digits change. */
    private void drawSpeed(Canvas canvas, float x, float y, float r) {
        String number = String.valueOf(speed);
        paint.setColor(getContext().getColor(R.color.chalk));
        paint.setTextSize(r * 0.28f);
        canvas.drawText(number, x, y, paint);
        float right = x + paint.measureText(number) / 2;
        paint.setColor(getContext().getColor(R.color.mist));
        paint.setTextSize(r * 0.12f);
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(getContext().getString(R.string.speed_unit), right + r * 0.05f, y, paint);
        paint.setTextAlign(Paint.Align.CENTER);
    }

    private String time(Calendar now) {
        return DateFormat.format(DateFormat.is24HourFormat(getContext()) ? "HH:mm" : "h:mm", now).toString();
    }

    private static String date(Calendar now) {
        return DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEdMMM"), now).toString();
    }
}
