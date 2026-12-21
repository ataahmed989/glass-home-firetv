package app.glasshome.launcher;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Created only when Location is opened. D-pad moves between real focus targets, including the keyboard field. */
final class LocationDialog extends Dialog {
    private final HomeLocation current;
    private final Executor network;
    private final Consumer<HomeLocation> select;
    private final LinearLayout body;
    private final TextView status;
    private EditText query;
    private LinearLayout results;
    private int request;
    private String pending;

    LocationDialog(Context context, HomeLocation current, Executor network, Consumer<HomeLocation> select) {
        super(context, android.R.style.Theme_Material_NoActionBar);
        this.current = current;
        this.network = network;
        this.select = select;
        Window window = getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setDimAmount(0.52f);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        body = column();
        body.setPadding(px(36), px(30), px(36), px(32));
        body.setBackground(background(0xF5192434, 34));
        body.addView(text("Location", 34, 650, Color.WHITE));
        status = text("", 19, 450, 0xFFB5DFFF);
        status.setPadding(0, px(8), 0, px(16));
        status.setMaxLines(2);
        body.addView(status);
        setContentView(body);
        window.setLayout(px(820), WindowManager.LayoutParams.WRAP_CONTENT);
        choices();
    }

    private static int px(int n) { return Ui.px(n); }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private static GradientDrawable background(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(px(radius));
        d.setColor(color);
        return d;
    }

    private TextView text(String label, int size, int weight, int color) {
        TextView t = new TextView(getContext());
        t.setTypeface(Fonts.inter(getContext(), weight));
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        t.setTextColor(color);
        int split = label.indexOf('\n');
        if (split < 0) t.setText(label);
        else {
            SpannableString lines = new SpannableString(label);
            lines.setSpan(new RelativeSizeSpan(0.83f), split + 1, lines.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            t.setText(lines);
        }
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private TextView button(LinearLayout parent, String label, Runnable action) {
        TextView t = text(label, 22, 550, Color.WHITE);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setMaxLines(2);
        t.setPadding(px(22), px(14), px(22), px(14));
        t.setFocusable(true);
        t.setDefaultFocusHighlightEnabled(false);
        t.setOnClickListener(v -> action.run());
        t.setOnFocusChangeListener((v, focused) -> {
            t.setBackground(background(focused ? 0xFFE1F3FF : 0x16FFFFFF, 18));
            t.setTextColor(focused ? 0xFF102033 : Color.WHITE);
        });
        t.setBackground(background(0x16FFFFFF, 18));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = px(8);
        parent.addView(t, params);
        return t;
    }

    private void choices() {
        request++;
        pending = null;
        body.removeViews(2, body.getChildCount() - 2);
        query = null;
        status.setText(current.label() + "  ·  " + current.zone.getId().replace('_', ' ') + "\nWeather, sunrise, sunset and prayer times");
        TextView auto = button(body, "Automatic\nCheck your public IP now and when you select Restart Glass Home", () -> lookup(null));
        TextView manual = button(body, "Manual\nSearch by city or ZIP code", this::manual);
        TextView saved = button(body, "Saved location\nKeep " + current.city + " even on restart", () -> choose(current.saved()));
        TextView active = current.mode == HomeLocation.Mode.AUTOMATIC ? auto
                : current.mode == HomeLocation.Mode.MANUAL ? manual : saved;
        active.setText(TextUtils.concat("✓  ", active.getText()));
        active.requestFocus();
    }

    private void manual() {
        request++;
        pending = null;
        body.removeViews(2, body.getChildCount() - 2);
        status.setText("Search by city, city and state, or ZIP code.");
        query = new EditText(getContext());
        query.setSingleLine(true);
        query.setSelectAllOnFocus(true);
        query.setHint("City or ZIP code");
        query.setHintTextColor(0x99FFFFFF);
        query.setTextColor(Color.WHITE);
        query.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(24));
        query.setFilters(new InputFilter[] {new InputFilter.LengthFilter(100)});
        query.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        query.setOnEditorActionListener((v, action, event) -> {
            if (event == null || event.getAction() == android.view.KeyEvent.ACTION_DOWN) search();
            return true;
        });
        body.addView(query);
        button(body, "Search", this::search);
        ScrollView scroll = new ScrollView(getContext());
        results = column();
        scroll.addView(results);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, px(350), 1));
        query.requestFocus();
        query.post(() -> {
            if (isShowing() && query != null) keyboard().showSoftInput(query, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private InputMethodManager keyboard() {
        return getContext().getSystemService(InputMethodManager.class);
    }

    private void search() {
        String q = query.getText().toString().trim();
        if (q.length() < 2) {
            status.setText("Enter at least two characters.");
            return;
        }
        keyboard().hideSoftInputFromWindow(query.getWindowToken(), 0);
        results.removeAllViews();
        lookup(q);
    }

    // Submit once per explicit request. Ignore late replies after Back, a new search or a dismissal.
    private void lookup(String q) {
        String key = q == null ? "" : q;
        if (key.equals(pending)) return;
        pending = key;
        int id = ++request;
        status.setText(q == null ? "Finding your approximate city…" : "Searching…");
        network.execute(() -> {
            try {
                List<HomeLocation> matches = q == null ? Collections.singletonList(HomeLocation.detect()) : HomeLocation.search(q);
                body.post(() -> {
                    if (!isShowing() || id != request) return;
                    pending = null;
                    if (q != null && !q.equals(query.getText().toString().trim())) {
                        status.setText("Press Search to find the new location.");
                        return;
                    }
                    if (q == null) {
                        choose(matches.get(0));
                        return;
                    }
                    status.setText(matches.isEmpty() ? "No matches. Try a city or ZIP code." : "Choose a location");
                    for (HomeLocation place : matches) button(results, place.matchLabel(), () -> choose(place));
                    if (!matches.isEmpty()) results.getChildAt(0).requestFocus();
                });
            } catch (Exception e) {
                body.post(() -> {
                    if (!isShowing() || id != request) return;
                    pending = null;
                    status.setText("Lookup failed. Keeping " + current.city + ". Try again.");
                });
            }
        });
    }

    private void choose(HomeLocation place) {
        dismiss();
        select.accept(place);
    }

    @Override public void onBackPressed() {
        if (query != null) choices();
        else super.onBackPressed();
    }
}
