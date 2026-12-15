package app.glasshome.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.InputType;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;

/**
 * Where the TMDB API key is typed or pasted, beside Home Screen settings (its row still showing) and
 * level with it, high enough that Fire TV's keyboard leaves the field in view. Up and Down move between the field and the
 * buttons, Left and Right along the buttons, Select on the field brings the keyboard back (its Done
 * saves), Back cancels. A key already saved is never shown: a new one replaces it.
 */
final class TmdbKeyWindow extends FrameLayout {
    interface Listener {
        void onSave(String typed);

        void onCancel();
    }

    static final String SAVE = "Save", CANCEL = "Cancel";
    private static final float CARD_W = 920, CARD_TOP = 138, PAD = 48, FIELD_H = 80, STATUS_H = 58, BUTTON_H = 70,
            BUTTON_GAP = 16, RADIUS = 44;

    private final Glass glass;
    private final EditText field;
    private final Paint scrim = new Paint();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint title, body, label, status;
    private final RectF card = new RectF(), box = new RectF(), r = new RectF();
    private String[] buttons = {SAVE, CANCEL};
    private String message = "";
    private StaticLayout bodyLayout;
    private String statusText = "";
    private boolean statusError, busy;
    /** 0 is the field; the buttons follow. */
    private int focused;
    private Listener listener;

    TmdbKeyWindow(Context context, Glass glass) {
        super(context);
        this.glass = glass;
        setWillNotDraw(false);
        setFocusable(true);
        setDefaultFocusHighlightEnabled(false);
        setVisibility(GONE);
        setTranslationZ(Ui.px(32));   // over the settings panel it came from
        scrim.setColor(0x66000000);
        title = text(context, 600, 34, 0xFFFFFFFF);
        body = text(context, 400, 22, 0xB3FFFFFF);
        label = text(context, 500, 24, 0xFFFFFFFF);
        label.setTextAlign(Paint.Align.CENTER);
        status = text(context, 500, 20, 0xB3FFFFFF);

        field = new EditText(context);
        field.setBackground(null);
        field.setSingleLine(true);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setPadding(0, 0, 0, 0);
        field.setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.px(25));
        field.setHint("Type or paste the key");
        field.setDefaultFocusHighlightEnabled(false);
        // No suggestions, no learning, every character as typed
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setTypeface(Fonts.inter(context, 500));   // after the input type, which would make it monospace
        field.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setOnEditorActionListener((v, action, event) -> {
            boolean done = action == EditorInfo.IME_ACTION_DONE || action == EditorInfo.IME_ACTION_GO
                    || action == EditorInfo.IME_ACTION_NEXT
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN);
            if (!done) return false;
            hideKeyboard();
            if (!busy && listener != null) listener.onSave(typed());
            return true;
        });
        addView(field, new LayoutParams(0, 0));
        applyLook();
    }

    private static TextPaint text(Context c, int weight, int size, int color) {
        TextPaint p = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Fonts.inter(c, weight));
        p.setTextSize(Ui.px(size));
        p.setColor(color);
        return p;
    }

    void setListener(Listener l) {
        listener = l;
    }

    boolean isOpen() {
        return getVisibility() == VISIBLE;
    }

    /**
     * Opens on an empty field and brings up the keyboard. A saved key is replaced by a new one, never removed: it's the
     * one FirePlayer uses too ({@code shared}: FirePlayer is installed).
     */
    void open(boolean keySaved, boolean shared) {
        buttons = new String[] {SAVE, CANCEL};
        message = (keySaved
                ? "A key is saved. Type or paste a new one to replace it."
                : "Movies, TV Shows and featured titles come from TMDB, and need a key.")
                + (shared ? " FirePlayer uses the same key: save it here or there, once." : "")
                + " Use the API key or the API Read Access Token from themoviedb.org, Settings, API."
                + " Typing on your phone with the Fire TV app is easiest.";
        bodyLayout = null;
        field.setText("");
        statusText = "";
        statusError = false;
        busy = false;
        focused = 0;
        setVisibility(VISIBLE);
        setAlpha(Ui.reducedMotion ? 1f : 0f);
        animate().alpha(1f).setDuration(Ui.reducedMotion ? 0 : 180).setInterpolator(Ui.EASE).start();
        applyLook();
        requestLayout();
        invalidate();
        field.requestFocus();
        showKeyboard();
    }

    /** Closes, letting go of what was typed and of the keyboard. */
    void close() {
        hideKeyboard();
        animate().cancel();
        field.setText("");
        field.clearFocus();
        busy = false;
        setVisibility(GONE);
    }

    /** What's typed, as it stands. */
    String typed() {
        return field.getText().toString();
    }

    /** Puts {@code text} in the field (tests stand in for the keyboard). */
    void type(String text) {
        field.setText(text);
        field.setSelection(field.length());
    }

    EditText field() {
        return field;
    }

    int focusedIndex() {
        return focused;
    }

    String[] buttons() {
        return buttons;
    }

    String status() {
        return statusText;
    }

    boolean busy() {
        return busy;
    }

    /** A line under the field: what's happening, or (as an error, in red) what went wrong. */
    void setStatus(String text, boolean error) {
        statusText = text == null ? "" : text;
        statusError = error;
        invalidate();
    }

    /** While the key is being checked, nothing can be chosen (Back still closes). */
    void setBusy(boolean on) {
        busy = on;
        invalidate();
    }

    void move(int direction) {
        if (direction == FOCUS_DOWN && focused == 0) {
            focused = 1;
        } else if (direction == FOCUS_UP && focused > 0) {
            focused = 0;
        } else if (direction == FOCUS_RIGHT && focused > 0 && focused < buttons.length) {
            focused++;
        } else if (direction == FOCUS_LEFT && focused > 1) {
            focused--;
        } else {
            return;
        }
        applyLook();
        invalidate();
    }

    /** Select: the keyboard on the field, otherwise what the focused button says. */
    void choose() {
        if (focused == 0) {
            field.requestFocus();
            showKeyboard();
            return;
        }
        if (busy || listener == null) return;
        String b = buttons[focused - 1];
        if (SAVE.equals(b)) listener.onSave(typed());
        else listener.onCancel();
    }

    /** Back here (the keyboard, when up, takes Back itself first). */
    void back() {
        if (listener != null) listener.onCancel();
    }

    /** The field takes focus back, as after another app was in front. */
    void focusField() {
        field.requestFocus();
    }

    private void showKeyboard() {
        field.post(() -> {
            if (!isOpen()) return;
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(field.getWindowToken(), 0);
    }

    /** The field's text is dark on the white box while it's focused, white on the glass otherwise. */
    private void applyLook() {
        boolean on = focused == 0;
        field.setTextColor(on ? 0xFF111317 : 0xFFFFFFFF);
        field.setHintTextColor(on ? 0x80111317 : 0x80FFFFFF);
        field.setCursorVisible(on);
    }

    // ---- Layout and drawing ------------------------------------------------------------------

    private void layoutCard(int width) {
        float w = Ui.px(CARD_W), pad = Ui.px(PAD), inner = w - 2 * pad;
        if (bodyLayout == null || bodyLayout.getWidth() != Math.round(inner)) {
            bodyLayout = StaticLayout.Builder.obtain(message, 0, message.length(), body, Math.round(inner))
                    .setLineSpacing(Ui.px(4), 1f).build();
        }
        float h = pad + Ui.px(44) + Ui.px(16) + bodyLayout.getHeight() + Ui.px(26) + Ui.px(FIELD_H) + Ui.px(STATUS_H)
                + Ui.px(BUTTON_H) + pad;
        // In the middle of the room left of the settings panel (56 in from the edge, 640 wide)
        float roomLeft = Ui.px(56), roomRight = width - Ui.px(56) - Ui.px(640) - Ui.px(40);
        float left = Math.max(Ui.px(40), roomLeft + (roomRight - roomLeft - w) / 2f), top = Ui.px(CARD_TOP);
        card.set(left, top, left + w, top + h);
        float fieldTop = top + pad + Ui.px(44) + Ui.px(16) + bodyLayout.getHeight() + Ui.px(26);
        box.set(left + pad, fieldTop, left + w - pad, fieldTop + Ui.px(FIELD_H));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int right, int bottom) {
        layoutCard(right - l);
        int inset = Ui.px(26);
        field.measure(MeasureSpec.makeMeasureSpec(Math.round(box.width()) - 2 * inset, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(Math.round(box.height()), MeasureSpec.EXACTLY));
        field.layout(Math.round(box.left) + inset, Math.round(box.top), Math.round(box.right) - inset, Math.round(box.bottom));
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawRect(0, 0, getWidth(), getHeight(), scrim);
        layoutCard(getWidth());
        glass.draw(c, card, Ui.px(RADIUS), getLeft(), getTop(), 0.35f);
        float pad = Ui.px(PAD), x = card.left + pad, y = card.top + pad;
        c.drawText("TMDB API Key", x, y + Ui.px(34), title);
        y += Ui.px(44) + Ui.px(16);
        c.save();
        c.translate(x, y);
        bodyLayout.draw(c);
        c.restore();
        // The field: white while it's focused, like a focused row
        fill.setColor(focused == 0 ? 0xF7FFFFFF : 0x1FFFFFFF);
        c.drawRoundRect(box, Ui.px(18), Ui.px(18), fill);
        if (!statusText.isEmpty()) {
            status.setColor(statusError ? 0xFFFF6B5E : 0xB3FFFFFF);
            c.drawText(statusText, x + Ui.px(6), box.bottom + Ui.px(34), status);
        }
        // The buttons, side by side along the bottom
        float top = box.bottom + Ui.px(STATUS_H), gap = Ui.px(BUTTON_GAP);
        float bw = (card.width() - 2 * pad - gap * (buttons.length - 1)) / buttons.length;
        for (int i = 0; i < buttons.length; i++) {
            boolean f = focused == i + 1;
            float bx = x + i * (bw + gap);
            r.set(bx, top, bx + bw, top + Ui.px(BUTTON_H));
            fill.setColor(f ? 0xF7FFFFFF : 0x1FFFFFFF);
            if (busy && !f) fill.setAlpha(18);
            c.drawRoundRect(r, r.height() / 2f, r.height() / 2f, fill);
            label.setColor(f ? 0xFF111317 : busy ? 0x66FFFFFF : 0xFFFFFFFF);
            Paint.FontMetrics fm = label.getFontMetrics();
            c.drawText(buttons[i], r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2f, label);
        }
    }
}
