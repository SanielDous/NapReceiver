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
 * language of the picture (extra {@link #EXTRA_LANGUAGE}, a tag such as "de-DE" or "pt-BR"), the
 * same notes in each.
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

    private static final String[][] SPANISH = {
        {"Notas"},
        {"Compras", "Pan", "Manzanas", "Copos de avena", "T\u00e9"},
        {"Esta semana", "Regar las plantas", "Llamar al taller para pedir cita", "Leer el cap\u00edtulo 4 para el club de lectura"},
    };

    private static final String[][] FRENCH = {
        {"Notes"},
        {"Courses", "Pain", "Pommes", "Flocons d\u2019avoine", "Th\u00e9"},
        {"Cette semaine", "Arroser les plantes", "Appeler le garage pour un rendez-vous", "Lire le chapitre 4 pour le club de lecture"},
    };

    private static final String[][] ITALIAN = {
        {"Note"},
        {"Spesa", "Pane", "Mele", "Fiocchi d\u2019avena", "T\u00e8"},
        {"Questa settimana", "Annaffiare le piante", "Chiamare l\u2019officina per un appuntamento", "Leggere il capitolo 4 per il club del libro"},
    };

    private static final String[][] DUTCH = {
        {"Notities"},
        {"Boodschappen", "Brood", "Appels", "Havermout", "Thee"},
        {"Deze week", "Planten water geven", "Garage bellen voor een afspraak", "Hoofdstuk 4 lezen voor de leesclub"},
    };

    private static final String[][] POLISH = {
        {"Notatki"},
        {"Zakupy", "Chleb", "Jab\u0142ka", "P\u0142atki owsiane", "Herbata"},
        {"W tym tygodniu", "Podla\u0107 kwiaty", "Zadzwoni\u0107 do warsztatu w sprawie wizyty", "Przeczyta\u0107 rozdzia\u0142 4 na klub ksi\u0105\u017cki"},
    };

    private static final String[][] PORTUGUESE = {
        {"Notas"},
        {"Compras", "P\u00e3o", "Ma\u00e7\u00e3s", "Aveia em flocos", "Ch\u00e1"},
        {"Esta semana", "Regar as plantas", "Ligar para a oficina para marcar hor\u00e1rio", "Ler o cap\u00edtulo 4 para o clube do livro"},
    };

    /** The column of notes is no wider than this, also on a tablet in landscape. */
    private static final int MAX_WIDTH_DP = 560;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String language = getIntent().getStringExtra(EXTRA_LANGUAGE);
        String[][] texts = texts(language);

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

    /** The page in the language of a tag such as "pt-BR"; English for any other. */
    private static String[][] texts(String language) {
        String code = language == null ? "" : language.split("-")[0];
        switch (code) {
            case "de": return GERMAN;
            case "es": return SPANISH;
            case "fr": return FRENCH;
            case "it": return ITALIAN;
            case "nl": return DUTCH;
            case "pl": return POLISH;
            case "pt": return PORTUGUESE;
            default: return ENGLISH;
        }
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
