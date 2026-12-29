package net.lipkau.binnacle.probe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.view.View;

/** Shows a QR code as large as fits, dark on white, because many scanners don't read a light code on a dark screen. */
final class QrView extends View {
    private final boolean[][] code;
    private final Paint paint = new Paint();

    QrView(Context context, String text) {
        super(context);
        code = QrCode.encode(text);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(Color.WHITE);
        // Whole pixels per module keep the edges sharp.
        int module = Math.min(getWidth(), getHeight()) / (code.length + 2 * QrCode.QUIET_ZONE);
        int left = (getWidth() - module * code.length) / 2;
        int top = (getHeight() - module * code.length) / 2;
        paint.setColor(Color.BLACK);
        for (int row = 0; row < code.length; row++) {
            for (int column = 0; column < code.length; column++) {
                if (!code[row][column]) continue;
                int x = left + column * module;
                int y = top + row * module;
                canvas.drawRect(x, y, x + module, y + module, paint);
            }
        }
    }
}
