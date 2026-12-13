package dev.ryadom.app;

import android.content.SharedPreferences;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;

final class Design {
    static final String[] NAMES = {"Сиреневое утро", "Тихий сад", "Ночной ритм", "Тёплая бумага", "Чистый воздух", "Монохром", "Розовый сад"};
    static final String[] MODES = {"Как в системе", "Светлая", "Тёмная"};
    static final String[] ACCENTS = {"Из стиля", "Сиреневый", "Шалфей", "Индиго", "Терракота", "Голубой"};
    // Background, surface, text, secondary text, border, accent, selection, alarm, alarm text, status, status text.
    private static final String[][] LIGHT = {
        {"f4effa","fffaff","211735","6c617a","e8dff0","5939a0","e9dcff","e8dcff","28174c","e9f2df","2b5837"},
        {"eff3eb","f9fbf5","22352b","55695b","dce5d8","2f6148","deecdf","e1ebdd","213e2d","e0edde","275c3b"},
        {"eef1f5","ffffff","191b24","575c69","dbe0e8","284ba9","e3eaff","e8edfa","182a54","e3f0e7","235533"},
        {"f7f0e5","fdf9f1","352619","745c4c","e8dbcb","963e29","f3ded1","f4e5d6","42271b","e5edd9","435a32"},
        {"edf4fc","fbfdff","10253e","546b82","dbe6f3","165b9b","daecff","e1effe","102d50","e0f1eb","255b4c"},
        {"ffffff","f5f5f6","171719","626269","e8e8eb","202023","ededf0","202023","ffffff","ededed","333333"},
        {"fff5f7","fffafb","391824","795464","ebcbd5","943659","f7dce6","f7d5e0","451027","f7dfeb","75223f"},
    };
    private static final String[][] DARK = {
        {"171222","211a2d","f7efff","bdb0ce","362943","cbb2ff","3f2d60","33234e","f5e9ff","25372d","b6ddbf"},
        {"141e18","1b2920","ecf6ec","aebeae","354439","abd0ae","2a4233","25392c","edf5e9","233c2e","baddbf"},
        {"111318","191c24","f5f6fa","a9b0be","303540","b9caff","2c3856","20283b","eef2ff","263831","b4e4c0"},
        {"221b17","2d231d","f8eadc","c4ab98","49382f","f1a686","523527","402d23","fae8d7","363e2d","c8ddaf"},
        {"101b29","162638","eff7ff","a6bfd8","2c425b","a4cfff","233e5b","1b3552","eff7ff","233d3d","b5e5d6"},
        {"000000","161618","f5f5f6","b5b5bc","29292e","ededf0","27272c","252529","ffffff","303030","cccccc"},
        {"20131a","302028","fff0f5","d3b1bd","513442","ffaac8","593446","462738","fff1f6","492736","ffc7db"},
    };
    final int style;
    final int mode;
    final int selectedAccent;
    final boolean dark;
    final int background, surface, text, muted, line, accent, soft, hero, heroText, okBackground, ok;
    final int radius, danger;
    final Typeface title, clock, body;
    private static final Map<String, Typeface> FONTS = new HashMap<>();

    Design(Context context, SharedPreferences preferences) {
        Configuration configuration = context.getResources().getConfiguration();
        int storedStyle=choice(preferences.getInt("style",5),NAMES.length);
        style=storedStyle==0?5:storedStyle;
        mode = choice(preferences.getInt("themeMode", 0), MODES.length);
        selectedAccent = choice(preferences.getInt("accent", 0), ACCENTS.length);
        dark = mode == 2 || (mode == 0 && (configuration.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES);
        danger = dark ? 0xffff9a9e : 0xffb32933;
        String[][] palettes = dark ? DARK : LIGHT;
        String[] colors = palettes[style];
        background = color(colors[0]); surface = color(colors[1]); text = color(colors[2]);
        muted = color(colors[3]); line = color(colors[4]);
        String[] highlight = selectedAccent == 0 || style == 5 ? colors : palettes[selectedAccent - 1];
        accent = color(highlight[5]); soft = color(highlight[6]); hero = color(colors[7]);
        heroText = color(colors[8]); okBackground = color(colors[9]); ok = color(colors[10]);
        int[] corners = {28, 19, 12, 9, 27, 20, 24};
        radius = corners[style];
        String[] titles = {"rethink", "cormorant", "inter", "paper", "inter", "inter", "inter"};
        int[] weights = {800, 600, 800, 400, 800, 640, 650};
        body = font(context, style == 0 ? "rethink" : "inter", 500, Typeface.DEFAULT);
        title = font(context, titles[style], weights[style], style == 1 || style == 3 ? Typeface.SERIF : Typeface.DEFAULT_BOLD);
        clock = style == 2 ? font(context, "plex", 500, Typeface.MONOSPACE) : title;
    }

    void applyInsets(android.view.Window window, android.view.View page) {
        window.getDecorView().setSystemUiVisibility(dark ? 0
                : android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if (Build.VERSION.SDK_INT < 35) return;
        int left = page.getPaddingLeft(), top = page.getPaddingTop();
        int right = page.getPaddingRight(), bottom = page.getPaddingBottom();
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
            view.setPadding(left + safe.left, top + safe.top, right + safe.right, bottom + safe.bottom);
            return insets;
        });
    }

    static String formatTime(long time) {
        return new java.text.SimpleDateFormat("HH:mm", new Locale("ru", "RU")).format(new java.util.Date(time));
    }

    private static synchronized Typeface font(Context context, String name, int weight, Typeface fallback) {
        String key = name + "-" + weight;
        Typeface cached = FONTS.get(key);
        if (cached != null) return cached;
        Typeface result;
        try {
            result = new Typeface.Builder(context.getAssets(), "fonts/" + name + ".ttf")
                    .setFontVariationSettings("'wght' " + weight).setWeight(weight).build();
            if (result == null) result = fallback;
        } catch (RuntimeException error) {
            result = fallback;
        }
        FONTS.put(key, result);
        return result;
    }

    Typeface bold() {
        return Build.VERSION.SDK_INT >= 28 ? Typeface.create(body, style==5?620:700, false) : Typeface.create(body, Typeface.BOLD);
    }

    private static int color(String value) { return Color.parseColor("#" + value); }
    private static int choice(int index, int size) { return index < 0 || index >= size ? 0 : index; }
}
