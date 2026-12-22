package io.github.sanieldous.napreceiver;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Store picture 7 (issue #242, spec 12.7 R5a): a plain page of notes that stands in front while the
 * app's small window of picture-in-picture floats above it, so that the picture shows "you do
 * something else on the phone, the child stays in view" without the emulator's launcher and
 * without any other app or brand. It exists only in the test APK, never in the app.
 *
 * Written in Java with nothing but Android's own classes: it runs in the process of the test APK,
 * which holds none of the app's libraries (Kotlin's included). The colours are those of the app's
 * dark scheme ({@code NapPalette.dark}), which StoreScreenshotsTest checks; the words are in the
 * language of the picture (extra {@link #EXTRA_LANGUAGE}, "de-DE" or "en-US").
 */
public final class NeutralPageActivity extends Activity {

    public static final String EXTRA_LANGUAGE = "language";

    /** NapPalette.dark: background, onBackground, surfaceContainer and tertiary. */
    public static final int BACKGROUND = 0xFF131318;
    public static final int ON_BACKGROUND = 0xFFE4E1E9;
    public static final int SURFACE_CONTAINER = 0xFF1F1F25;
    public static final int TERTIARY = 0xFFECC071;

    private static final String[][] GERMAN = {
        {"Notizen"},
        {"Einkauf", "Brot", "\u00c4pfel", "Haferflocken", "Tee"},
        {"Diese Woche", "Pflanzen gie\u00dfen", "Werkstatt wegen eines Termins anrufen", "Kapitel 4 f\u00fcr den Lesekreis lesen"},
    };

    private static final String[][] ENGLISH = {
        {"Notes"},
        {"Shopping", "Bread", "Apples", "Porridge oats", "Tea"},
        {"This week", "Water the plants", "Ring the garage about an appointment", "Read chapter 4 for the book club"},
    };

    /** The column of notes is no wider than this, also on a tablet in landscape. */
    private static final int MAX_WIDTH_DP = 560;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String language = getIntent().getStringExtra(EXTRA_LANGUAGE);
        String[][] texts = language != null && language.startsWith("de") ? GERMAN : ENGLISH;

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BACKGROUND);
        // Below the status bar and above the navigation bar, also with edge-to-edge.
        root.setFitsSystemWindows(true);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(24);
        column.setPadding(padding, padding, padding, padding);
        int width = Math.min(getResources().getDisplayMetrics().widthPixels, dp(MAX_WIDTH_DP));
        root.addView(column, new FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT));

        TextView title = text(texts[0][0], 32, ON_BACKGROUND);
        column.addView(title);

        for (int i = 1; i < texts.length; i++) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(SURFACE_CONTAINER);
            shape.setCornerRadius(dp(16));
            card.setBackground(shape);
            card.setPadding(dp(20), dp(16), dp(20), dp(16));
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            place.topMargin = dp(20);
            column.addView(card, place);

            TextView heading = text(texts[i][0], 15, TERTIARY);
            heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            card.addView(heading);
            for (int j = 1; j < texts[i].length; j++) {
                TextView line = text("\u2022  " + texts[i][j], 18, ON_BACKGROUND);
                line.setPadding(0, dp(8), 0, 0);
                card.addView(line);
            }
        }
        setContentView(root);
        getWindow().getDecorView().setBackgroundColor(BACKGROUND);
    }

    private TextView text(String words, int sp, int color) {
        TextView view = new TextView(this);
        view.setText(words);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
