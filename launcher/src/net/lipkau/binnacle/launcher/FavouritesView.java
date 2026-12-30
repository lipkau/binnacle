package net.lipkau.binnacle.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import java.util.Collections;
import java.util.List;

/**
 * The saved stations, with the one playing lit. The unit doesn't limit how many can be saved, so a list that is too long
 * starts further on, where the lit one still fits.
 */
public final class FavouritesView extends View {
    private static final int LINES = 3;
    private static final String GAP = "   ";

    private final TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
    private List<String> stations = Collections.emptyList();
    private int lit = -1;
    /** Null while there is nothing to draw. */
    Layout layout;

    public FavouritesView(Context context, AttributeSet attributes) {
        super(context, attributes);
        paint.setColor(context.getColor(R.color.mist));
        paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 22, getResources().getDisplayMetrics()));
    }

    /** None is lit when two have the name that plays. Without stations it takes no room. */
    void show(List<String> stations, CharSequence playing) {
        this.stations = stations;
        String name = String.valueOf(playing);
        lit = Collections.frequency(stations, name) == 1 ? stations.indexOf(name) : -1;
        setVisibility(stations.isEmpty() ? GONE : VISIBLE);
        setContentDescription(TextUtils.join(", ", stations));
        arrange();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        arrange();
    }

    private void arrange() {
        int width = getWidth() - getPaddingStart() - getPaddingEnd();
        layout = null;
        if (width > 0 && !stations.isEmpty()) {
            int first = 0;
            while (!arrange(first, width) && first < lit) first++;
        }
        invalidate();
    }

    /** Whether the lit station is visible when the list starts at this one. */
    private boolean arrange(int first, int width) {
        SpannableStringBuilder text = new SpannableStringBuilder(first > 0 ? "…" : "");
        int litEnd = 0;
        for (int i = first; i < stations.size(); i++) {
            if (text.length() > 0) text.append(GAP);
            int start = text.length();
            // Wraps only between the stations.
            text.append(stations.get(i).replace(' ', '\u00a0'));
            if (i != lit) continue;
            litEnd = text.length();
            text.setSpan(new ForegroundColorSpan(getContext().getColor(R.color.brass)), start, litEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        // With a larger font fewer lines fit.
        int lines = LINES;
        do {
            layout = StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                    .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setIncludePad(false).build();
        } while (layout.getHeight() > getHeight() && --lines > 0);
        int last = layout.getLineCount() - 1;
        return layout.getEllipsisCount(last) == 0 || layout.getLineStart(last) + layout.getEllipsisStart(last) >= litEnd;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (layout == null) return;
        canvas.translate(getPaddingStart(), (getHeight() - layout.getHeight()) / 2f);
        layout.draw(canvas);
    }
}
