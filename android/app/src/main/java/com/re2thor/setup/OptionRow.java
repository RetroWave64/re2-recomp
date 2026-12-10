package com.re2thor.setup;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.Gravity;
import android.widget.TextView;

import java.util.function.Supplier;

/**
 * A row of the OPTIONS page: the setting's name on the left and its value on the right, so the
 * values line up in a column of their own. The chosen row is lit and shows ◀ ▶ around its value
 * (left and right change it). The name is the TextView's own text; the value is drawn here.
 */
final class OptionRow extends TextView {
    private final Supplier<String> value;
    private final String[] values;
    private final int valueColor;
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();
    private boolean chosen;

    OptionRow(Context c, String name, Supplier<String> value, String[] values, int valueColor, int barColor) {
        super(c);
        this.value = value;
        this.values = values;
        this.valueColor = valueColor;
        bar.setColor(barColor);
        setText(name);
        setSingleLine(true);
        setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
    }

    void setChosen(boolean on) {
        chosen = on;
        invalidate();
    }

    /** The width that fits the name and the widest value, arrows included. */
    int need(float gap) {
        Paint p = getPaint();
        float widest = 0;
        for (String v : values) widest = Math.max(widest, p.measureText(arrows(v)));
        return (int) Math.ceil(getPaddingLeft() + p.measureText(getText().toString()) + gap + widest + getPaddingRight());
    }

    private static String arrows(String v) { return "◀  " + v + "  ▶"; }

    @Override
    protected void onDraw(Canvas c) {
        if (chosen) {
            float r = getHeight() * 0.18f;
            box.set(0, 0, getWidth(), getHeight());
            c.drawRoundRect(box, r, r, bar);
        }
        super.onDraw(c);
        Paint p = new Paint(getPaint());
        p.setColor(chosen ? 0xFFFFFFFF : valueColor);
        String s = chosen ? arrows(value.get()) : value.get();
        c.drawText(s, getWidth() - getPaddingRight() - p.measureText(s), getBaseline(), p);
    }
}
