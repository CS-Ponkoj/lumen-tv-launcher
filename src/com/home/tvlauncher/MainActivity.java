package com.home.tvlauncher;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lumen v2: one look (Winter Snowfall), laid out like Google TV / CleanYourTV.
 * Info panel top-left, pills top-right, the focused app's name in large type,
 * a favourites tray, then Recent and All apps rows.
 */
public class MainActivity extends Activity {
    private static final String[] DEFAULT_FAVORITES = {
            "com.netflix.ninja", "com.google.android.youtube.tv", "com.disney.disneyplus",
            "com.amazon.amazonvideo.livingroom", "com.wbd.stream", "com.hulu.livingroomplus"};
    private static final String[] TIME_FORMATS = {"h:mm a", "HH:mm", "h:mm"};
    private static final int GRID_COLUMNS = 7;

    private Store store;
    private PackageManager pm;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private FrameLayout root;
    private ScrollView scroll;
    private LinearLayout content;
    private TextView detailView;
    private TextView titleView, greetingView, statusView, weatherTemp, weatherPlace, wifiPillText;
    private ImageView weatherIcon, wifiPillIcon;
    private LinearLayout weatherRow;
    private View favoritesTray, firstFocus, settingsPill;
    private View panel;
    /** The pill Up lands on from the favourites: Home when this TV has it, else Inputs. */
    private View homePill;
    private String dataToday;
    private ImageView bgView;
    private final List<View> sceneViews = new ArrayList<>();
    private String forcedSeason;
    private String sceneKey;
    private String forcedScene;   // for previews: "night/rain" etc. via an intent extra
    private final Map<String, Bitmap> graded = java.util.Collections.synchronizedMap(new HashMap<>());

    private final Map<String, App> apps = new LinkedHashMap<>();
    private final Map<String, View> favTiles = new HashMap<>();
    private String movePkg;

    private static final class App {
        String pkg, label;
        Drawable banner, icon;
    }

    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { rebuild(); }
    };

    private final Runnable minuteTick = new Runnable() {
        @Override public void run() {
            refreshInfo();
            handler.postDelayed(this, 30_000);
        }
    };

    // ================================================================== lifecycle

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Lang.wrap(base));
    }

    /** Settings row to show again after the screen is recreated in a new language (0 = none). */
    private static int panelAfterRecreate;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        store = new Store(this);
        pm = getPackageManager();
        root = new FrameLayout(this);
        setContentView(root);
        forcedScene = getIntent().getStringExtra("scene");
        forcedSeason = getIntent().getStringExtra("season");

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        registerReceiver(packageReceiver, f);

        try {
            getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(
                    new ConnectivityManager.NetworkCallback() {
                        @Override public void onAvailable(Network n) { runOnUiThread(MainActivity.this::refreshInfo); }
                        @Override public void onLost(Network n) { runOnUiThread(MainActivity.this::refreshInfo); }
                    });
        } catch (Exception ignored) { }
    }

    @Override
    protected void onResume() {
        super.onResume();
        BootReceiver.enableHomeButton(this);   // also when Lumen opens, in case the boot broadcast was missed
        rebuild();
        handler.post(minuteTick);
        if (panelAfterRecreate != 0) {
            lastPanelId = panelAfterRecreate;
            panelAfterRecreate = 0;
            openPanel();
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(minuteTick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(packageReceiver); } catch (Exception ignored) { }
        super.onDestroy();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.hasExtra("scene")) { forcedScene = intent.getStringExtra("scene"); forcedSeason = intent.getStringExtra("season"); sceneKey = null; applyScene(); return; }
        // Home pressed while already here: back to the top, first favourite selected.
        closePanel();
        movePkg = null;
        if (scroll != null) scroll.smoothScrollTo(0, 0);
        if (firstFocus != null) firstFocus.requestFocus();
    }

    @Override
    public void onBackPressed() {
        if (panel != null) { closePanel(); if (settingsPill != null) settingsPill.requestFocus(); return; }
        if (scroll != null && scroll.getScrollY() > 0) {
            scroll.smoothScrollTo(0, 0);
            if (firstFocus != null) firstFocus.requestFocus();
        }
    }

    // ================================================================== screen

    private void rebuild() {
        loadApps();
        initDefaultFavorites();
        root.removeAllViews();
        panel = null;
        favTiles.clear();
        firstFocus = null;

        // Wallpaper: misty forest, graded dark and mauve, with falling snow and a darker bottom.
        bgView = new ImageView(this);
        bgView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(bgView, new FrameLayout.LayoutParams(-1, -1));
        sceneViews.clear();
        sceneKey = null;
        applyScene();
        View shade = new View(this);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x33000000, 0x00000000, 0x00000000, 0x8C000000}));
        root.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        scroll = new ScrollView(this) {
            // We glide to rows ourselves; stop the default jump.
            @Override protected int computeScrollDeltaToGetChildRectOnScreen(Rect r) { return 0; }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        content.setPadding(dp(64), dp(40), dp(64), dp(40));
        scroll.addView(content);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        // 1. Header: info panel left, pills right
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.TOP);
        header.addView(infoPanel(), new LinearLayout.LayoutParams(0, -2, 1f));
        header.addView(pills());
        content.addView(header);
        LinearLayout.LayoutParams dl2 = new LinearLayout.LayoutParams(-2, -2);
        dl2.topMargin = dp(2);
        content.addView(detailView, dl2); // full width, below the greeting

        // 2. Space, then the focused app's name and the favourites tray (fills the first screen)
        View spacer = new View(this);
        content.addView(spacer, new LinearLayout.LayoutParams(-1, dp(120)));

        titleView = new TextView(this);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 32);
        titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titleView.setShadowLayer(dp(8), 0, dp(2), 0x80000000);
        titleView.setSingleLine(true);
        titleView.setPadding(dp(8), 0, 0, dp(12));
        content.addView(titleView);

        List<String> favs = visible(store.favorites());
        if (favs.isEmpty()) favs = new ArrayList<>(apps.keySet()).subList(0, Math.min(6, apps.size()));
        favoritesTray = favoritesTray(favs);
        content.addView(favoritesTray);

        // 3. Recent
        List<String> rec = visible(store.recents());
        rec.removeAll(favs);
        if (!rec.isEmpty()) {
            content.addView(sectionTitle(getString(R.string.section_recent)));
            content.addView(smallRow(rec));
        }

        // 4. All apps
        content.addView(sectionTitle(getString(R.string.section_all_apps)));
        List<App> all = new ArrayList<>();
        List<String> hidden = store.hidden();
        for (App a : apps.values()) if (!hidden.contains(a.pkg)) all.add(a);
        Collections.sort(all, (x, y) -> x.label.compareToIgnoreCase(y.label));
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(GRID_COLUMNS);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        for (App a : all) grid.addView(smallTile(a));
        lockEdges(grid, GRID_COLUMNS);
        content.addView(grid);

        // 5. Credit
        TextView credit = new TextView(this);
        credit.setText(R.string.credit);
        credit.setTextColor(0x80FFFFFF);
        credit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        credit.setGravity(Gravity.CENTER_HORIZONTAL);
        credit.setPadding(0, dp(36), 0, dp(8));
        content.addView(credit, new LinearLayout.LayoutParams(-1, -2));

        // Place the tray near the bottom of the first screen, like CleanYourTV.
        scroll.post(() -> {
            int used = header.getHeight() + detailView.getHeight() + titleView.getHeight() + favoritesTray.getHeight() + dp(40) + dp(96);
            spacer.getLayoutParams().height = Math.max(dp(40), scroll.getHeight() - used);
            spacer.requestLayout();
            if (firstFocus != null && (getCurrentFocus() == null || movePkg == null)) {
                View focusTarget = movePkg != null ? favTiles.get(movePkg) : firstFocus;
                if (focusTarget != null) focusTarget.requestFocus();
            }
            scroll.scrollTo(0, 0);
        });
        refreshInfo();
    }

    // ================================================================== info panel (unchanged look)

    private View infoPanel() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setGravity(Gravity.BOTTOM);
        TextClock time = new TextClock(this);
        String tf = TIME_FORMATS[Math.max(0, Math.min(2, store.timeFormat()))];
        time.setFormat12Hour(tf);
        time.setFormat24Hour(tf);
        time.setTextColor(Color.WHITE);
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 46);
        time.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        time.setLetterSpacing(0.02f);
        time.setShadowLayer(dp(8), 0, dp(1), 0x66000000);
        timeRow.addView(time);
        TextClock date = new TextClock(this);
        String dateFormat = android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM");
        date.setFormat12Hour(dateFormat);
        date.setFormat24Hour(dateFormat);
        date.setTextColor(0xF2FFFFFF);
        date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        date.setShadowLayer(dp(6), 0, dp(1), 0x66000000);
        // Long dates ("miércoles, 13 de septiembre") stay on one line: shrink the text to fit.
        date.setSingleLine(true);
        date.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> fitDate((TextView) v));
        date.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(android.text.Editable s) { fitDate(date); }
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, -2, 1f);
        dlp.leftMargin = dp(20);
        dlp.bottomMargin = dp(9);
        timeRow.addView(date, dlp);
        col.addView(timeRow);

        weatherRow = new LinearLayout(this);
        weatherRow.setGravity(Gravity.CENTER_VERTICAL);
        weatherIcon = new ImageView(this);
        weatherRow.addView(weatherIcon, new LinearLayout.LayoutParams(dp(30), dp(30)));
        weatherTemp = infoText(28, Color.WHITE);
        weatherTemp.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        LinearLayout.LayoutParams wt = new LinearLayout.LayoutParams(-2, -2);
        wt.leftMargin = dp(10);
        weatherRow.addView(weatherTemp, wt);
        weatherPlace = infoText(14, 0xF2FFFFFF);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(-2, -2);
        wp.leftMargin = dp(14);
        weatherRow.addView(weatherPlace, wp);
        weatherRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-2, -2);
        wl.topMargin = dp(8);
        col.addView(weatherRow, wl);

        statusView = infoText(14, 0xF2FFFFFF);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
        sl.topMargin = dp(8);
        col.addView(statusView, sl);

        greetingView = infoText(14, 0xF2FFFFFF);
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-2, -2);
        gl.topMargin = dp(4);
        col.addView(greetingView, gl);
        detailView = infoText(14, 0xE6FFFFFF);
        detailView.setSingleLine(true);
        return col;
    }

    /** A single-choice row in the TV dialog style: radio on the left, themed colours. */
    private TextView choiceRow(android.content.Context themed) {
        android.widget.CheckedTextView row = new android.widget.CheckedTextView(themed);
        android.content.res.TypedArray a = themed.obtainStyledAttributes(new int[]{
                android.R.attr.listChoiceIndicatorSingle, android.R.attr.textColorAlertDialogListItem});
        android.graphics.drawable.Drawable radio = a.getDrawable(0);
        android.content.res.ColorStateList color = a.getColorStateList(1);
        a.recycle();
        row.setCheckMarkDrawable(null);
        row.setCompoundDrawablesRelativeWithIntrinsicBounds(radio, null, null, null);
        row.setCompoundDrawablePadding(dp(20));
        if (color != null) row.setTextColor(color);
        row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinHeight(dp(48));
        row.setPadding(dp(24), dp(8), dp(24), dp(8));
        row.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, -2));
        return row;
    }

    /** The first intent some activity on this TV can open, or the last one. */
    private Intent firstAvailable(Intent... intents) {
        for (Intent i : intents) if (getPackageManager().resolveActivity(i, 0) != null) return i;
        return intents[intents.length - 1];
    }

    private void fitDate(TextView date) {
        int avail = date.getWidth() - date.getPaddingLeft() - date.getPaddingRight();
        if (avail <= 0 || date.getText() == null) return;
        android.text.TextPaint p = new android.text.TextPaint(date.getPaint());
        p.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15, getResources().getDisplayMetrics()));
        float full = p.measureText(date.getText().toString());
        float sp = full <= avail ? 15f : Math.max(11f, 15f * avail / full);
        float px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, getResources().getDisplayMetrics());
        if (Math.abs(date.getTextSize() - px) > 0.5f) date.post(() -> date.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp));
    }

    private TextView infoText(float sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setShadowLayer(dp(6), 0, dp(1), 0x73000000);
        return t;
    }

    private void refreshInfo() {
        applyScene();
        if (greetingView != null) greetingView.setText(greeting());
        if (detailView != null) {
            String d = detailLine();
            detailView.setText(d);
            detailView.setVisibility(d.isEmpty() ? View.GONE : View.VISIBLE);
        }
        updateStatusLine();
        showWeather();
        updateDataUsage();
    }

    /** "Clear · Feels like 32°F · Freezing · UV 0 low · Humidity 65%" */
    private String detailLine() {
        if (!store.weatherOn() || store.weatherTime() <= 0) return "";
        List<String> parts = new ArrayList<>();
        parts.add(conditionWord());
        if (store.feels() > -999) parts.add(getString(R.string.detail_feels_like, temperature(store.feels())));
        parts.addAll(feelTags());
        if (store.uv() >= 0) parts.add(getString(R.string.detail_uv, Math.round(store.uv()), uvLevel(store.uv())));
        if (store.humidity() >= 0) parts.add(getString(R.string.detail_humidity, store.humidity()));
        return TextUtils.join(getString(R.string.detail_separator), parts);
    }

    /** "13°C" or "55°F". */
    private String temperature(float t) {
        return getString(store.weatherFahrenheit() ? R.string.temp_f : R.string.temp_c, Math.round(t));
    }

    private String conditionWord() {
        int c = store.weatherCode();
        boolean night = "night".equals(phaseNow());
        int id;
        if (c == 0) id = night ? R.string.cond_clear : R.string.cond_sunny;
        else if (c <= 2) id = R.string.cond_partly_cloudy;
        else if (c == 45 || c == 48) id = R.string.cond_foggy;
        else if (c >= 51 && c <= 57) id = R.string.cond_drizzling;
        else if (c >= 61 && c <= 67 || c >= 80 && c <= 82) id = R.string.cond_raining;
        else if (c >= 71 && c <= 77 || c == 85 || c == 86) id = R.string.cond_snowing;
        else if (c >= 95) id = R.string.cond_stormy;
        else id = R.string.cond_cloudy;
        return getString(id);
    }

    /** Extra warnings: Windy, Heatwave, Freezing, Very humid, High UV. */
    private List<String> feelTags() {
        List<String> t = new ArrayList<>();
        boolean f = store.weatherFahrenheit();
        float feels = store.feels(), wind = store.wind(), gust = store.gust();
        float windFast = f ? 20 : 32, gustFast = f ? 35 : 56;      // mph / km/h
        if (wind >= windFast || gust >= gustFast) {
            String speed = getString(f ? R.string.speed_mph : R.string.speed_kmh, Math.round(Math.max(wind, 0)));
            t.add(getString(R.string.tag_windy, speed));
        }
        if (feels > -999) {
            float c = f ? (feels - 32) * 5 / 9 : feels;
            if (c >= 38) t.add(getString(R.string.tag_heatwave));
            else if (c >= 32) t.add(getString(R.string.tag_very_hot));
            else if (c <= -10) t.add(getString(R.string.tag_bitter_cold));
            else if (c <= 0) t.add(getString(R.string.tag_freezing));
        }
        if (store.humidity() >= 85) t.add(getString(R.string.tag_very_humid));
        return t;
    }

    private String uvLevel(float uv) {
        return getString(uv < 3 ? R.string.uv_low : uv < 6 ? R.string.uv_moderate : uv < 8 ? R.string.uv_high
                : uv < 11 ? R.string.uv_very_high : R.string.uv_extreme);
    }

    private String greeting() {
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        return getString(h < 5 ? R.string.greet_night : h < 12 ? R.string.greet_morning
                : h < 17 ? R.string.greet_afternoon : h < 22 ? R.string.greet_evening : R.string.greet_night);
    }

    /** "Living room · Wi-Fi good · 98 MB today · Sleep in 20 min" */
    private void updateStatusLine() {
        int net = networkState();
        if (wifiPillText != null) wifiPillText.setText(networkLabel(net));
        if (wifiPillIcon != null) {
            int lvl = net == NET_OFFLINE ? -1 : net == NET_ETHERNET ? 3 : Math.max(0, wifiLevel());
            IconDrawable d = new IconDrawable(IconDrawable.WIFI, lvl);
            View pill = (View) wifiPillIcon.getParent();
            if (pill != null && pill.isFocused()) d.setColor(0xFF15151A);
            wifiPillIcon.setImageDrawable(d);
        }
        if (statusView == null) return;
        // Only shown while the sleep timer runs; Wi-Fi is in its pill, data in the Wi-Fi details.
        long left = store.sleepAt() - System.currentTimeMillis();
        boolean sleeping = store.sleepAt() != 0 && left > 0;
        statusView.setVisibility(sleeping ? View.VISIBLE : View.GONE);
        if (sleeping) statusView.setText(getString(R.string.status_sleep_in, (int) Math.max(1, (left + 59_999) / 60_000)));
    }

    private static final int NET_UNKNOWN = 0, NET_OFFLINE = 1, NET_ETHERNET = 2, NET_WIFI = 3,
            NET_WIFI_GOOD = 4, NET_WIFI_WEAK = 5, NET_ONLINE = 6;

    private int networkState() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            NetworkCapabilities c = cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (c == null) return NET_OFFLINE;
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return NET_ETHERNET;
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                int lvl = wifiLevel();
                return lvl < 0 ? NET_WIFI : lvl >= 2 ? NET_WIFI_GOOD : NET_WIFI_WEAK;
            }
            return NET_ONLINE;
        } catch (Exception e) {
            return NET_UNKNOWN;
        }
    }

    private String networkLabel(int state) {
        switch (state) {
            case NET_OFFLINE: return getString(R.string.net_offline);
            case NET_ETHERNET: return getString(R.string.net_ethernet);
            case NET_WIFI: return getString(R.string.net_wifi);
            case NET_WIFI_GOOD: return getString(R.string.net_wifi_good);
            case NET_WIFI_WEAK: return getString(R.string.net_wifi_weak);
            case NET_ONLINE: return getString(R.string.net_online);
            default: return getString(R.string.pill_network);
        }
    }

    private int wifiLevel() {
        try {
            android.net.wifi.WifiManager wm = getApplicationContext().getSystemService(android.net.wifi.WifiManager.class);
            android.net.wifi.WifiInfo info = wm.getConnectionInfo();
            if (info == null || info.getRssi() <= -127) return -1;
            return android.net.wifi.WifiManager.calculateSignalLevel(info.getRssi(), 4);
        } catch (Exception e) {
            return -1;
        }
    }

    // ---- weather (opt-in; Open-Meteo, only the city is sent)

    private boolean fetchingWeather;

    private void showWeather() {
        if (weatherRow == null) return;
        store.uv();
        store.weatherFahrenheit(); // applies the one-time Fahrenheit switch before the cache is read
        if (!store.weatherOn() || store.weatherTime() == 0) {
            weatherRow.setVisibility(View.GONE);
        } else {
            int kind = WeatherIcon.fromCode(store.weatherCode());
            if (kind == WeatherIcon.CLEAR && "night".equals(phaseNow())) kind = WeatherIcon.MOON;
            weatherIcon.setImageDrawable(new WeatherIcon(kind));
            weatherTemp.setText(temperature(store.weatherTemp()));
            weatherPlace.setText(store.weatherPlace());
            weatherRow.setVisibility(View.VISIBLE);
        }
        if (store.weatherOn() && System.currentTimeMillis() - store.weatherTime() > 30 * 60_000L) fetchWeather();
    }

    private void fetchWeather() {
        if (fetchingWeather || store.weatherCity().isEmpty()) return;
        fetchingWeather = true;
        new Thread(() -> {
            try {
                if (store.weatherLat().isEmpty()) {
                    String q = java.net.URLEncoder.encode(store.weatherCity(), "UTF-8");
                    org.json.JSONObject g = new org.json.JSONObject(httpGet(
                            "https://geocoding-api.open-meteo.com/v1/search?count=1&language=" + Lang.geocodingLanguage() + "&name=" + q));
                    org.json.JSONArray res = g.optJSONArray("results");
                    if (res == null || res.length() == 0) {
                        runOnUiThread(() -> toast(getString(R.string.toast_weather_not_found, store.weatherCity())));
                        return;
                    }
                    org.json.JSONObject r = res.getJSONObject(0);
                    store.setWeatherLocation(String.valueOf(r.getDouble("latitude")),
                            String.valueOf(r.getDouble("longitude")), r.optString("name", store.weatherCity()));
                }
                String unit = store.weatherFahrenheit() ? "&temperature_unit=fahrenheit" : "";
                org.json.JSONObject f = new org.json.JSONObject(httpGet("https://api.open-meteo.com/v1/forecast?latitude="
                        + store.weatherLat() + "&longitude=" + store.weatherLon()
                        + "&current=temperature_2m,weather_code,uv_index,relative_humidity_2m,apparent_temperature,wind_speed_10m,wind_gusts_10m&daily=sunrise,sunset&timezone=auto&forecast_days=1" + unit + (store.weatherFahrenheit() ? "&wind_speed_unit=mph" : "")));
                org.json.JSONObject cur = f.getJSONObject("current");
                store.setFeel((float) cur.optDouble("apparent_temperature", -999),
                        (float) cur.optDouble("wind_speed_10m", -1), (float) cur.optDouble("wind_gusts_10m", -1));
                store.setExtras((float) cur.optDouble("uv_index", -1), cur.optInt("relative_humidity_2m", -1));
                try {
                    org.json.JSONObject daily = f.getJSONObject("daily");
                    store.setSun(minutesOf(daily.getJSONArray("sunrise").getString(0)),
                            minutesOf(daily.getJSONArray("sunset").getString(0)));
                } catch (Exception ignored) { }
                store.setWeather((float) cur.getDouble("temperature_2m"), cur.getInt("weather_code"), System.currentTimeMillis());
                runOnUiThread(this::refreshInfo);   // weather row and the details line under the greeting
            } catch (Exception ignored) {
                // offline: keep the last known weather
            } finally {
                fetchingWeather = false;
            }
        }).start();
    }

    private static String httpGet(String url) throws java.io.IOException {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        try (java.io.InputStream in = c.getInputStream()) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    // ---- data used today (TV's own counters)

    private boolean hasUsageAccess() {
        try {
            android.app.AppOpsManager ops = getSystemService(android.app.AppOpsManager.class);
            return ops.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(), getPackageName()) == android.app.AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    private void updateDataUsage() {
        if (!store.showDataUsage() || !hasUsageAccess()) { dataToday = null; return; }
        new Thread(() -> {
            long total = 0;
            try {
                android.app.usage.NetworkStatsManager nsm = getSystemService(android.app.usage.NetworkStatsManager.class);
                java.util.Calendar c = java.util.Calendar.getInstance();
                c.set(java.util.Calendar.HOUR_OF_DAY, 0);
                c.set(java.util.Calendar.MINUTE, 0);
                c.set(java.util.Calendar.SECOND, 0);
                for (int type : new int[]{ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_ETHERNET}) {
                    try {
                        android.app.usage.NetworkStats.Bucket b =
                                nsm.querySummaryForDevice(type, null, c.getTimeInMillis(), System.currentTimeMillis());
                        if (b != null) total += b.getRxBytes() + b.getTxBytes();
                    } catch (Exception ignored) { }
                }
            } catch (Exception ignored) { }
            final String amount = total >= 1L << 30
                    ? getString(R.string.data_gb, String.format(Locale.getDefault(), "%.1f", total / (double) (1L << 30)))
                    : getString(R.string.data_mb, String.format(Locale.getDefault(), "%.0f", total / (double) (1L << 20)));
            final String t = getString(R.string.data_today, amount);
            runOnUiThread(() -> { dataToday = t; updateStatusLine(); });
        }).start();
    }

    // ================================================================== pills (Inputs · Wi-Fi · Settings)

    private View pills() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        View inputs = pill(new IconDrawable(IconDrawable.INPUT), getString(R.string.pill_inputs), null, this::inputsDialog);
        row.addView(inputs);
        homePill = inputs;
        // Home opens Google TV's smart-home panel; TVs without it (Android TV, NVIDIA Shield...) get no Home pill.
        if (getPackageManager().resolveActivity(smartHomeIntent(), 0) != null) {
            homePill = pill(new IconDrawable(IconDrawable.HOME), getString(R.string.pill_home), null, this::openGoogleHomePanel);
            row.addView(homePill);
        }
        LinearLayout wifi = pill(new IconDrawable(IconDrawable.WIFI, wifiLevel()), getString(R.string.net_wifi), null, this::networkDialog);
        wifiPillIcon = (ImageView) wifi.getChildAt(0);
        wifiPillText = (TextView) wifi.getChildAt(1);
        row.addView(wifi);
        settingsPill = pill(new IconDrawable(IconDrawable.GEAR), getString(R.string.pill_settings), null, this::openPanel);
        row.addView(settingsPill);
        return row;
    }

    private LinearLayout pill(IconDrawable icon, String text, String unused, Runnable action) {
        LinearLayout p = new LinearLayout(this);
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setFocusable(true);
        p.setClickable(true);
        p.setPadding(dp(16), dp(9), dp(20), dp(9));
        ImageView img = new ImageView(this);
        img.setImageDrawable(icon);
        p.addView(img, new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = dp(10);
        p.addView(t, tl);
        p.setBackground(pillBg(false));
        p.setOnFocusChangeListener((v, has) -> {
            v.setBackground(pillBg(has));
            t.setTextColor(has ? 0xFF15151A : Color.WHITE);
            Drawable d = img.getDrawable();
            if (d instanceof IconDrawable) ((IconDrawable) d).setColor(has ? 0xFF15151A : Color.WHITE);
            v.animate().scaleX(has ? 1.06f : 1f).scaleY(has ? 1.06f : 1f).setDuration(140).start();
            if (has) scroll.smoothScrollTo(0, 0);
        });
        p.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(12);
        p.setLayoutParams(lp);
        return p;
    }

    private GradientDrawable pillBg(boolean focused) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(24));
        g.setColor(focused ? Color.WHITE : 0x26FFFFFF);
        return g;
    }

    // ================================================================== rows

    private int usableWidthPx() {
        return getResources().getDisplayMetrics().widthPixels - dp(128);
    }

    /** Big rounded banner cards in a soft tray; the focused app's name shows above in large type. */
    private View favoritesTray(List<String> pkgs) {
        LinearLayout tray = new LinearLayout(this);
        tray.setClipChildren(true);   // cards past the 4th scroll inside the tray, not out of it
        tray.setClipToPadding(true);
        tray.setBackground(null); // no box behind the tray: cleaner
        tray.setPadding(dp(12), dp(4), dp(12), dp(4));

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipChildren(false);
        hs.setClipToPadding(false);
        LinearLayout row = new LinearLayout(this);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(dp(4), dp(8), dp(14), dp(8)); // room for the focused card to grow
        int w = (usableWidthPx() - dp(24) - dp(20) * 6) / 6;
        int h = w * 9 / 16;
        for (String p : pkgs) {
            App a = apps.get(p);
            View card = card(a, w, h, true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, h);
            lp.setMargins(dp(10), 0, dp(10), 0);
            row.addView(card, lp);
            favTiles.put(p, card);
            if (firstFocus == null) {
                firstFocus = card;
                card.setFocusedByDefault(true);
                titleView.setText(a.label);
            }
        }
        lockRowEnds(row);
        // Up from any favourite goes to the pills; Down from a pill comes back to the first favourite.
        if (homePill != null) {
            if (homePill.getId() == View.NO_ID) homePill.setId(View.generateViewId());
            for (int i = 0; i < row.getChildCount(); i++) row.getChildAt(i).setNextFocusUpId(homePill.getId());
            View first = row.getChildCount() > 0 ? row.getChildAt(0) : null;
            if (first != null) {
                if (first.getId() == View.NO_ID) first.setId(View.generateViewId());
                ViewGroup pillRow = (ViewGroup) homePill.getParent();
                for (int i = 0; i < pillRow.getChildCount(); i++) pillRow.getChildAt(i).setNextFocusDownId(first.getId());
            }
        }
        hs.addView(row);
        tray.addView(hs);
        return tray;
    }

    private View smallRow(List<String> pkgs) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setClipChildren(false);
        hs.setClipToPadding(false);
        LinearLayout row = new LinearLayout(this);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setPadding(0, dp(6), 0, dp(6));
        for (String p : pkgs) row.addView(smallTile(apps.get(p)));
        lockRowEnds(row);
        hs.addView(row);
        return hs;
    }

    private View smallTile(App a) {
        int w = (usableWidthPx() - dp(20) * GRID_COLUMNS) / GRID_COLUMNS;
        int h = w * 9 / 16;
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        View card = card(a, w, h, false);
        col.addView(card, new LinearLayout.LayoutParams(w, h));
        TextView label = new TextView(this);
        label.setText(a.label);
        label.setTextColor(Color.WHITE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER_HORIZONTAL);
        label.setShadowLayer(dp(4), 0, dp(1), 0x99000000);
        label.setPadding(0, dp(8), 0, 0);
        label.setVisibility(View.INVISIBLE);
        col.addView(label, new LinearLayout.LayoutParams(w, -2));
        card.setTag(label);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(10), dp(4), dp(10), dp(4));
        col.setLayoutParams(lp);
        return col;
    }

    /**
     * Frosted-glass card: white logo on a frosted tile; when selected it lights up in the
     * app's real colours, lifts, and glows in the app's own colour.
     */
    private View card(App a, int w, int h, boolean favorite) {
        FrameLayout card = new FrameLayout(this);
        card.setFocusable(true);
        card.setClickable(true);
        card.setClipToOutline(true);
        int glowColor = appColor(a);

        GradientDrawable frost = new GradientDrawable();
        frost.setCornerRadius(dp(14));
        frost.setColor(0x1FFFFFFF); // soft frost, no outline
        GradientDrawable solid = new GradientDrawable();
        solid.setCornerRadius(dp(14));
        solid.setColor(0xFF2A2A33);
        card.setBackground(frost);

        // Real colours (shown when selected)
        ImageView color = new ImageView(this);
        if (a.banner != null) {
            color.setImageDrawable(a.banner);
            color.setScaleType(ImageView.ScaleType.CENTER_CROP);
            card.addView(color, new FrameLayout.LayoutParams(-1, -1));
        } else {
            color.setImageDrawable(a.icon);
            color.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int s = Math.min(w, h) / 2;
            card.addView(color, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
        }
        color.setAlpha(0f);

        // White logo (shown when not selected)
        ImageView mono = new ImageView(this);
        mono.setImageDrawable(monoLogo(a));
        mono.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int pad = Math.min(w, h) / 6;
        mono.setPadding(pad, pad, pad, pad);
        card.addView(mono, new FrameLayout.LayoutParams(-1, -1));

        boolean moving = favorite && a.pkg.equals(movePkg);
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(14));
        ring.setColor(0);
        ring.setStroke(dp(3), moving ? 0xFFFFD54F : Color.WHITE);
        card.setOutlineSpotShadowColor(glowColor);
        card.setOutlineAmbientShadowColor(glowColor);

        card.setOnFocusChangeListener((v, has) -> {
            v.setBackground(has ? solid : frost);
            v.setForeground(has || moving ? ring : null);
            v.setElevation(has ? dp(28) : 0);
            color.animate().alpha(has ? 1f : 0f).setDuration(160).start();
            mono.animate().alpha(has ? 0f : 0.92f).setDuration(160).start();
            v.animate().scaleX(has ? 1.1f : 1f).scaleY(has ? 1.1f : 1f)
                    .setInterpolator(new DecelerateInterpolator()).setDuration(200).start();
            Object tag = v.getTag();
            if (tag instanceof TextView) ((TextView) tag).setVisibility(has ? View.VISIBLE : View.INVISIBLE);
            if (has) {
                if (favorite) {
                    titleView.setText(moving ? getString(R.string.move_title, a.label) : a.label);
                    scroll.smoothScrollTo(0, 0);
                } else {
                    glideTo(v);
                }
            }
        });
        mono.setAlpha(0.92f);
        if (moving) card.setForeground(ring);
        card.setOnClickListener(v -> launch(a.pkg));
        card.setOnLongClickListener(v -> { appMenu(a); return true; });
        return card;
    }

    private final Map<String, Drawable> monoCache = new HashMap<>();
    private final Map<String, Integer> colorCache = new HashMap<>();

    private Bitmap snapshot(App a) {
        Drawable src = a.banner != null ? a.banner : a.icon;
        int bw = a.banner != null ? 320 : 144, bh = a.banner != null ? 180 : 144;
        Bitmap bm = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        src.setBounds(0, 0, bw, bh);
        src.draw(new android.graphics.Canvas(bm));
        return bm;
    }

    /** The banner turned into a white logo on transparent: its edge colour is treated as background. */
    private Drawable monoLogo(App a) {
        Drawable cached = monoCache.get(a.pkg);
        if (cached != null) return cached;
        // Saved from an earlier start: working the logo out pixel by pixel for every card took ~0.5 s per launch.
        java.io.File saved = logoFile(a);
        Bitmap prev = saved != null && saved.exists() ? BitmapFactory.decodeFile(saved.getAbsolutePath()) : null;
        if (prev != null) {
            Drawable logo = new android.graphics.drawable.BitmapDrawable(getResources(), prev);
            monoCache.put(a.pkg, logo);
            return logo;
        }
        Bitmap bm = snapshot(a);
        int bw = bm.getWidth(), bh = bm.getHeight();
        int[] px = new int[bw * bh];
        bm.getPixels(px, 0, bw, 0, 0, bw, bh);
        long rs = 0, gs = 0, bs = 0;
        int n = 0;
        for (int x = 0; x < bw; x++) for (int y : new int[]{0, 1, bh - 2, bh - 1}) {
            int c = px[y * bw + x]; rs += (c >> 16) & 255; gs += (c >> 8) & 255; bs += c & 255; n++;
        }
        for (int y = 0; y < bh; y++) for (int x : new int[]{0, 1, bw - 2, bw - 1}) {
            int c = px[y * bw + x]; rs += (c >> 16) & 255; gs += (c >> 8) & 255; bs += c & 255; n++;
        }
        int br = (int) (rs / n), bg = (int) (gs / n), bb = (int) (bs / n);
        int[] out = new int[px.length];
        int covered = 0;
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int d = Math.abs(((c >> 16) & 255) - br) + Math.abs(((c >> 8) & 255) - bg) + Math.abs((c & 255) - bb);
            int alpha = Math.max(0, Math.min(255, (d - 60) * 3)) * (c >>> 24) / 255;
            if (alpha > 128) covered++;
            out[i] = (alpha << 24) | 0xFFFFFF;
        }
        if (covered > px.length * 0.4) {
            // Gradient or photo background: keep only the brightest parts (the logo) instead.
            for (int i = 0; i < px.length; i++) {
                int c = px[i];
                int lum = (((c >> 16) & 255) * 3 + ((c >> 8) & 255) * 6 + (c & 255)) / 10;
                int sat = Math.max(Math.max((c >> 16) & 255, (c >> 8) & 255), c & 255)
                        - Math.min(Math.min((c >> 16) & 255, (c >> 8) & 255), c & 255);
                int alpha = sat > 70 ? 0 : Math.max(0, Math.min(255, (lum - 190) * 5)) * (c >>> 24) / 255;
                out[i] = (alpha << 24) | 0xFFFFFF;
            }
        }
        px = out;
        bm.setPixels(px, 0, bw, 0, 0, bw, bh);
        Drawable logo = new android.graphics.drawable.BitmapDrawable(getResources(), bm);
        monoCache.put(a.pkg, logo);
        if (saved != null) {
            new Thread(() -> {
                try (java.io.FileOutputStream fo = new java.io.FileOutputStream(saved)) {
                    bm.compress(Bitmap.CompressFormat.PNG, 100, fo);
                } catch (Exception ignored) { }
            }, "lumen-logo").start();
        }
        return logo;
    }

    /** Where an app's white logo is kept; a new name whenever the app updates, so its banner is read again. */
    private java.io.File logoFile(App a) {
        try {
            long t = pm.getPackageInfo(a.pkg, 0).lastUpdateTime;
            java.io.File dir = new java.io.File(getCacheDir(), "logos");
            if (!dir.exists()) dir.mkdirs();
            return new java.io.File(dir, a.pkg + "-" + t + ".png");
        } catch (Exception e) {
            return null;
        }
    }

    /** The app's signature colour: the most common vivid colour in its banner (white if none). */
    private int appColor(App a) {
        Integer cached = colorCache.get(a.pkg);
        if (cached != null) return cached;
        java.io.File f = logoFile(a);
        android.content.SharedPreferences colors = getSharedPreferences("app_colors", MODE_PRIVATE);
        String ck = f != null ? f.getName() : null;
        if (ck != null && colors.contains(ck)) {
            int c = colors.getInt(ck, Color.WHITE);
            colorCache.put(a.pkg, c);
            return c;
        }
        Bitmap bm = snapshot(a);
        int[] buckets = new int[36];
        long[][] sum = new long[36][3];
        float[] hsv = new float[3];
        for (int y = 0; y < bm.getHeight(); y += 3) {
            for (int x = 0; x < bm.getWidth(); x += 3) {
                int c = bm.getPixel(x, y);
                if ((c >>> 24) < 200) continue;
                Color.colorToHSV(c, hsv);
                if (hsv[1] < 0.45f || hsv[2] < 0.35f) continue;
                int b = Math.min(35, (int) (hsv[0] / 10));
                buckets[b]++;
                sum[b][0] += (c >> 16) & 255; sum[b][1] += (c >> 8) & 255; sum[b][2] += c & 255;
            }
        }
        int best = -1;
        for (int i = 0; i < 36; i++) if (best < 0 || buckets[i] > buckets[best]) best = i;
        int out = Color.WHITE;
        if (best >= 0 && buckets[best] > 20) {
            int k = buckets[best];
            out = Color.rgb((int) (sum[best][0] / k), (int) (sum[best][1] / k), (int) (sum[best][2] / k));
        }
        colorCache.put(a.pkg, out);
        if (ck != null) colors.edit().putInt(ck, out).apply();
        return out;
    }

    private TextView sectionTitle(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(0xE6FFFFFF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setShadowLayer(dp(4), 0, dp(1), 0x80000000);
        t.setPadding(dp(10), dp(36), 0, dp(10));
        return t;
    }

    /** Scroll so the focused row sits comfortably near the top, Google TV style. */
    private void glideTo(View v) {
        Rect r = new Rect();
        v.getDrawingRect(r);
        try {
            content.offsetDescendantRectToMyCoords(v, r);
        } catch (IllegalArgumentException e) {
            return;
        }
        scroll.smoothScrollTo(0, Math.max(0, r.top - dp(110)));
    }

    private void lockRowEnds(ViewGroup row) {
        int n = row.getChildCount();
        if (n == 0) return;
        View first = focusableIn(row.getChildAt(0)), last = focusableIn(row.getChildAt(n - 1));
        first.setId(View.generateViewId());
        if (last.getId() == View.NO_ID) last.setId(View.generateViewId());
        first.setNextFocusLeftId(first.getId());
        last.setNextFocusRightId(last.getId());
    }

    private void lockEdges(GridLayout g, int cols) {
        int n = g.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = focusableIn(g.getChildAt(i));
            if (c.getId() == View.NO_ID) c.setId(View.generateViewId());
            if (i % cols == 0) c.setNextFocusLeftId(c.getId());
            if (i % cols == cols - 1 || i == n - 1) c.setNextFocusRightId(c.getId());
        }
    }

    private static View focusableIn(View v) {
        if (v.isFocusable()) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View f = focusableIn(g.getChildAt(i));
                if (f.isFocusable()) return f;
            }
        }
        return v;
    }

    // ================================================================== keys

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) navSound(k);
        if (k == KeyEvent.KEYCODE_MENU) {
            if (e.getAction() == KeyEvent.ACTION_UP) { if (panel == null) openPanel(); else closePanel(); }
            return true;
        }
        if (movePkg != null) return moveKey(e);
        return super.dispatchKeyEvent(e);
    }

    /** Move mode: Left/Right reorders the favourite, OK or Back finishes. */
    private boolean moveKey(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP) {
                String p = movePkg;
                movePkg = null;
                rebuild();
                View t = favTiles.get(p);
                if (t != null) t.post(t::requestFocus);
            }
            return true;
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        int d = k == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : 0;
        if (d == 0) return true;
        List<String> f = store.favorites();
        int i = f.indexOf(movePkg), j = i + d;
        if (i < 0 || j < 0 || j >= f.size()) return true;
        Collections.swap(f, i, j);
        store.setFavorites(f);
        rebuild();
        View t = favTiles.get(movePkg);
        if (t != null) t.post(t::requestFocus);
        return true;
    }

    private void navSound(int key) {
        if (!store.sounds()) return;
        int fx;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_UP: fx = AudioManager.FX_FOCUS_NAVIGATION_UP; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: fx = AudioManager.FX_FOCUS_NAVIGATION_DOWN; break;
            case KeyEvent.KEYCODE_DPAD_LEFT: fx = AudioManager.FX_FOCUS_NAVIGATION_LEFT; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: fx = AudioManager.FX_FOCUS_NAVIGATION_RIGHT; break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER: fx = AudioManager.FX_KEY_CLICK; break;
            default: return;
        }
        try { getSystemService(AudioManager.class).playSoundEffect(fx, 0.4f); } catch (Exception ignored) { }
    }

    // ================================================================== apps

    private void loadApps() {
        apps.clear();
        List<ResolveInfo> all = new ArrayList<>();
        all.addAll(pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0));
        all.addAll(pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0));
        for (ResolveInfo ri : all) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(getPackageName()) || apps.containsKey(pkg)) continue;
            App a = new App();
            a.pkg = pkg;
            String custom = store.label(pkg);
            a.label = custom != null ? custom : String.valueOf(ri.loadLabel(pm));
            try {
                a.banner = ri.activityInfo.loadBanner(pm);
                if (a.banner == null) a.banner = ri.activityInfo.applicationInfo.loadBanner(pm);
            } catch (Exception ignored) { }
            a.icon = ri.loadIcon(pm);
            apps.put(pkg, a);
        }
    }

    private List<String> visible(List<String> pkgs) {
        List<String> out = new ArrayList<>();
        for (String p : pkgs) if (apps.containsKey(p) && !out.contains(p)) out.add(p);
        return out;
    }

    private void initDefaultFavorites() {
        if (store.favoritesInitialized()) return;
        List<String> favs = new ArrayList<>();
        for (String p : DEFAULT_FAVORITES) if (apps.containsKey(p)) favs.add(p);
        store.setFavorites(favs);
        store.markFavoritesInitialized();
    }

    private void launch(String pkg) {
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        if (i == null) { toast(getString(R.string.toast_cant_open_app)); return; }
        store.pushRecent(pkg);
        safeStart(i);
    }

    private void appMenu(App a) {
        List<String> favs = store.favorites();
        boolean fav = favs.contains(a.pkg);
        // Each entry is a string id: it names the action and gives its label.
        List<Integer> opts = new ArrayList<>();
        opts.add(fav ? R.string.menu_remove_favorite : R.string.menu_add_favorite);
        if (fav) opts.add(R.string.menu_move);
        opts.add(R.string.menu_rename);
        opts.add(R.string.menu_hide);
        opts.add(R.string.menu_app_info);
        String[] labels = new String[opts.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = getString(opts.get(i));
        new AlertDialog.Builder(this).setTitle(a.label)
                .setItems(labels, (d, w) -> {
                    List<String> f = store.favorites();
                    int action = opts.get(w);
                    if (action == R.string.menu_add_favorite) { f.add(a.pkg); store.setFavorites(f); }
                    else if (action == R.string.menu_remove_favorite) { f.remove(a.pkg); store.setFavorites(f); }
                    else if (action == R.string.menu_move) {
                        movePkg = a.pkg;
                        toast(getString(R.string.toast_move_hint));
                    } else if (action == R.string.menu_rename) {
                        textDialog(getString(R.string.title_rename_app, a.label), a.label, getString(R.string.hint_rename_app),
                                s -> { store.setLabel(a.pkg, s); rebuild(); });
                        return;
                    } else if (action == R.string.menu_hide) {
                        List<String> h = store.hidden(); h.add(a.pkg); store.setHidden(h);
                        f.remove(a.pkg); store.setFavorites(f);
                        toast(getString(R.string.toast_app_hidden, a.label));
                    } else if (action == R.string.menu_app_info) {
                        safeStart(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg)));
                        return;
                    }
                    String keep = a.pkg;
                    rebuild();
                    View t = favTiles.get(keep);
                    if (t != null) t.post(t::requestFocus);
                }).show();
    }

    // ================================================================== inputs & network

    private List<TvInputInfo> hdmiInputs() {
        List<TvInputInfo> out = new ArrayList<>();
        try {
            TvInputManager tim = (TvInputManager) getSystemService(Context.TV_INPUT_SERVICE);
            for (TvInputInfo info : tim.getTvInputList()) {
                if (info.isPassthroughInput() && info.getParentId() == null) out.add(info);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private String inputLabel(TvInputInfo info) {
        String custom = store.inputName(info.getId());
        if (custom != null) return custom;
        CharSequence l = info.loadLabel(this);
        return l != null ? l.toString() : getString(R.string.input_default);
    }

    private void inputsDialog() {
        List<TvInputInfo> inputs = hdmiInputs();
        if (inputs.isEmpty()) { launch("com.tcl.tv"); return; }
        String[] names = new String[inputs.size()];
        for (int i = 0; i < names.length; i++) names[i] = inputLabel(inputs.get(i));
        new AlertDialog.Builder(this).setTitle(R.string.title_inputs)
                .setItems(names, (d, w) -> {
                    Intent i = new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(inputs.get(w).getId()));
                    try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { launch("com.tcl.tv"); }
                })
                .setNeutralButton(R.string.menu_rename, (d, w) -> renameInputs())
                .show();
    }

    private void renameInputs() {
        List<TvInputInfo> inputs = hdmiInputs();
        String[] names = new String[inputs.size()];
        for (int i = 0; i < names.length; i++) names[i] = inputLabel(inputs.get(i));
        new AlertDialog.Builder(this).setTitle(R.string.title_rename_which_input)
                .setItems(names, (d, w) -> {
                    TvInputInfo info = inputs.get(w);
                    textDialog(getString(R.string.title_input_name, info.loadLabel(this)), inputLabel(info), getString(R.string.hint_input_name),
                            s -> store.setInputName(info.getId(), s));
                }).show();
    }

    private void networkDialog() {
        List<String> lines = new ArrayList<>();
        lines.add(getString(R.string.net_connection, networkLabel(networkState())));
        try {
            android.net.wifi.WifiInfo info = getApplicationContext()
                    .getSystemService(android.net.wifi.WifiManager.class).getConnectionInfo();
            if (info != null && info.getRssi() > -127) {
                lines.add(getString(R.string.net_signal, Math.max(0, Math.min(100, 2 * (info.getRssi() + 100)))));
                lines.add(getString(R.string.net_link_speed, info.getLinkSpeed()));
                int f = info.getFrequency();
                if (f > 0) lines.add(getString(R.string.net_band, getString(f >= 4900 ? R.string.band_5ghz : R.string.band_24ghz)));
            }
        } catch (Exception ignored) { }
        if (dataToday != null) lines.add(getString(R.string.net_used, dataToday));
        new AlertDialog.Builder(this).setTitle(R.string.title_network).setMessage(TextUtils.join("\n", lines))
                .setPositiveButton(R.string.btn_wifi_settings, (d, w) -> safeStart(new Intent(Settings.ACTION_WIFI_SETTINGS)))
                .setNegativeButton(R.string.btn_close, null).show();
    }

    // ================================================================== settings panel

    /** A row of the settings panel. Rows are found again by id, never by their (translated) label. */
    private static final class Item {
        final int id; final String label; final Runnable action; final boolean header;
        Item(int id, String label, Runnable action) {
            this.id = id; this.label = label; this.action = action; this.header = action == null;
        }
        static Item header(String label) { return new Item(0, label, null); }
    }

    private static final int SET_WEATHER = 1, SET_CITY = 2, SET_UNITS = 3, SET_CLOCK = 4, SET_LANGUAGE = 5,
            SET_UPLOAD = 6, SET_BACKGROUND = 7, SET_LIVE_SCENE = 8, SET_HIDDEN = 9, SET_RENAME_INPUTS = 10,
            SET_SOUNDS = 11, SET_SLEEP = 12, SET_SCREENSAVER = 13, SET_TV_SETTINGS = 14, SET_HOME_BUTTON = 15,
            SET_GOOGLE_HOME = 16, SET_ABOUT = 17;

    private String onOff(boolean on) { return getString(on ? R.string.value_on : R.string.value_off); }

    private void openPanel() {
        closePanel();
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0x99000000);
        overlay.setClickable(true);
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        GradientDrawable bg = new GradientDrawable();
        float r = dp(28);
        bg.setCornerRadii(new float[]{r, r, 0, 0, 0, 0, r, r});
        bg.setColor(0xF2201A22);
        sv.setBackground(bg);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(18), dp(28), dp(18), dp(28));
        sv.addView(list);

        TextView title = new TextView(this);
        title.setText(R.string.settings_title);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setPadding(dp(14), 0, 0, dp(6));
        list.addView(title);

        boolean wOn = store.weatherOn();
        String[] clockFormats = getResources().getStringArray(R.array.clock_formats);
        Item[] items = {
                Item.header(getString(R.string.header_weather_info)),
                new Item(SET_WEATHER, getString(R.string.set_weather, onOff(wOn)), () -> {
                    if (!wOn && store.weatherCity().isEmpty()) { askCity(); return; }
                    store.setWeatherOn(!wOn); store.setWeather(0, 0, 0); reopen();
                }),
                new Item(SET_CITY, getString(R.string.set_city,
                        store.weatherCity().isEmpty() ? getString(R.string.value_not_set) : store.weatherCity()), this::askCity),
                new Item(SET_UNITS, getString(R.string.set_units,
                        getString(store.weatherFahrenheit() ? R.string.unit_f : R.string.unit_c)), () -> {
                    store.setWeatherFahrenheit(!store.weatherFahrenheit()); store.setWeather(0, 0, 0); reopen();
                }),
                new Item(SET_CLOCK, getString(R.string.set_clock, clockFormats[Math.max(0, Math.min(2, store.timeFormat()))]),
                        () -> { store.setTimeFormat((store.timeFormat() + 1) % 3); reopen(); }),
                Item.header(getString(R.string.header_home_screen)),
                new Item(SET_LANGUAGE, getString(R.string.set_language, Lang.settingsValue(this)),
                        this::languageDialog),
                new Item(SET_UPLOAD, getString(R.string.set_upload), () -> { closePanel(); uploadDialog(); }),
                new Item(SET_BACKGROUND, getString(R.string.set_background,
                        store.background().isEmpty() ? getString(R.string.value_forest) : store.background()),
                        () -> { closePanel(); backgroundDialog(); }),
                new Item(SET_LIVE_SCENE, getString(R.string.set_live_scene,
                        getString(store.liveScene() ? R.string.value_time_weather : R.string.value_always_snow)),
                        () -> { store.setLiveScene(!store.liveScene()); reopen(); }),
                new Item(SET_HIDDEN, getString(R.string.set_hidden_apps), this::hiddenDialog),
                new Item(SET_RENAME_INPUTS, getString(R.string.set_rename_inputs), this::renameInputs),
                new Item(SET_SOUNDS, getString(R.string.set_nav_sounds, onOff(store.sounds())),
                        () -> { store.setSounds(!store.sounds()); reopen(); }),
                Item.header(getString(R.string.header_tv)),
                new Item(SET_SLEEP, sleepLabel(), this::sleepDialog),
                new Item(SET_SCREENSAVER, getString(R.string.set_screensaver), () -> safeStart(firstAvailable(
                        new Intent(Settings.ACTION_DREAM_SETTINGS),
                        // Android TV Settings (NVIDIA Shield...) has the screen but no public action for it
                        new Intent().setClassName("com.android.tv.settings",
                                "com.android.tv.settings.device.display.daydream.DaydreamActivity"),
                        new Intent(Settings.ACTION_DISPLAY_SETTINGS),
                        new Intent(Settings.ACTION_SETTINGS)))),
                new Item(SET_TV_SETTINGS, getString(R.string.set_tv_settings), () -> safeStart(new Intent(Settings.ACTION_SETTINGS))),
                new Item(SET_HOME_BUTTON, getString(R.string.set_home_button), this::homeSetupDialog),
                // Only on Google TV: Android TV (NVIDIA Shield...) has no Google TV home to go back to
                googleTvHomeIntent() == null ? null
                        : new Item(SET_GOOGLE_HOME, getString(R.string.set_open_google_home), this::openGoogleHome),
                new Item(SET_ABOUT, getString(R.string.set_about), () -> new AlertDialog.Builder(this)
                        .setTitle(getString(R.string.about_title, versionName()))
                        .setMessage(R.string.about_message)
                        .setPositiveButton(R.string.btn_ok, null).show()),
        };
        View first = null;
        for (Item it : items) {
            if (it == null) continue;
            if (it.header) {
                TextView h = new TextView(this);
                h.setText(it.label.toUpperCase(Locale.getDefault()));
                h.setTextColor(0x80FFFFFF);
                h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                h.setLetterSpacing(0.12f);
                h.setPadding(dp(14), dp(18), 0, dp(6));
                list.addView(h);
                continue;
            }
            TextView row = new TextView(this);
            row.setText(it.label);
            row.setTextColor(0xE6FFFFFF);
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setFocusable(true);
            row.setClickable(true);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setOnFocusChangeListener((v, has) -> {
                GradientDrawable g = new GradientDrawable();
                g.setCornerRadius(dp(14));
                g.setColor(has ? 0x1FFFFFFF : 0);
                if (has) g.setStroke(dp(2), Color.WHITE);
                v.setBackground(g);
            });
            row.setTag(it.id);
            row.setOnClickListener(v -> it.action.run());
            if (it.id == lastPanelId) first = row;
            if (first == null && lastPanelId == 0) first = row;
            list.addView(row);
        }
        overlay.addView(sv, new FrameLayout.LayoutParams(dp(400), -1, Gravity.END));
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        panel = overlay;
        scroll.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        final View f = first;
        if (f != null) sv.post(() -> {
            f.requestFocus();
            sv.scrollTo(0, Math.max(0, f.getTop() - dp(200)));
        });
        if (lastPanelId == 0) {
            sv.setTranslationX(dp(400));
            sv.animate().translationX(0).setDuration(220).start();
        }
        lastPanelId = 0;
    }

    /** The settings row to select when the panel is drawn again (0 = the first row). */
    private int lastPanelId;

    /** Re-draw the panel after a change, keeping the selected row. */
    private void reopen() {
        View f = getCurrentFocus();
        Object tag = f != null ? f.getTag() : null;
        lastPanelId = tag instanceof Integer ? (Integer) tag : 0;
        rebuild();
        openPanel();
    }

    private String versionName() {
        try { return pm.getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return ""; }
    }

    /**
     * Settings → Language. First "System language (Français)", greyed out when Lumen has no
     * translation for the TV's language; then the translations, each named in its own language.
     */
    private void languageDialog() {
        final String[] tags = Lang.translations(this);
        final boolean systemOk = Lang.systemTranslation(this) != null;
        final int first = 2;                                   // rows: system, header, translations...
        String chosen = store.language();
        int checked = 0;
        if (!chosen.isEmpty() || !systemOk) {
            String eff = Lang.effective(this);
            for (int i = 0; i < tags.length; i++) if (tags[i].equals(eff)) checked = first + i;
        }
        String systemName = Lang.nativeName(Lang.systemLocale());
        CharSequence systemRow = getString(R.string.language_system, systemName);
        if (!systemOk) {
            String note = getString(R.string.language_not_translated);
            android.text.SpannableString two = new android.text.SpannableString(systemRow + "\n" + note);
            two.setSpan(new android.text.style.RelativeSizeSpan(0.8f), systemRow.length() + 1, two.length(), 0);
            systemRow = two;
        }
        final CharSequence systemLabel = systemRow;
        android.widget.BaseAdapter adapter = new android.widget.BaseAdapter() {
            public int getCount() { return first + tags.length; }
            public Object getItem(int pos) { return pos; }
            public long getItemId(int pos) { return pos; }
            public int getViewTypeCount() { return 2; }
            public int getItemViewType(int pos) { return pos == 1 ? 1 : 0; }
            public boolean areAllItemsEnabled() { return false; }
            public boolean isEnabled(int pos) { return pos >= first || (pos == 0 && systemOk); }
            public View getView(int pos, View convert, ViewGroup parent) {
                if (pos == 1) {
                    TextView h = convert instanceof TextView && !(convert instanceof android.widget.CheckedTextView)
                            ? (TextView) convert : new TextView(MainActivity.this);
                    h.setText(R.string.header_translations);
                    h.setAllCaps(true);
                    h.setLetterSpacing(0.08f);
                    h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                    h.setTextColor(0x99FFFFFF);
                    h.setPadding(dp(24), dp(16), dp(24), dp(4));
                    return h;
                }
                TextView row = convert != null ? (TextView) convert : choiceRow(parent.getContext());
                row.setText(pos == 0 ? systemLabel : Lang.nativeName(tags[pos - first]));
                row.setEnabled(isEnabled(pos));
                return row;
            }
        };
        new AlertDialog.Builder(this).setTitle(R.string.title_language)
                .setSingleChoiceItems(adapter, checked, (d, w) -> {
                    if (!adapter.isEnabled(w)) return;
                    d.dismiss();
                    String tag = w == 0 ? Lang.SYSTEM : tags[w - first];
                    if (tag.equals(store.language())) return;
                    String before = Lang.effective(this);
                    store.setLanguage(tag);
                    if (!Lang.effective(this).equals(before)) {
                        store.setWeatherLocation("", "", "");   // place name again, in the new language
                        store.setWeather(0, 0, 0);
                    }
                    panelAfterRecreate = SET_LANGUAGE;
                    recreate();
                })
                .setNegativeButton(R.string.btn_cancel, null).show();
    }

    private void closePanel() {
        if (panel == null) return;
        root.removeView(panel);
        panel = null;
        if (scroll != null) scroll.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
    }

    private void askCity() {
        textDialog(getString(R.string.title_city), store.weatherCity(), getString(R.string.hint_city), s -> {
            String c = s.trim();
            store.setWeatherCity(c);
            store.setWeatherLocation("", "", "");
            store.setWeather(0, 0, 0);
            store.setWeatherOn(!c.isEmpty());
            lastPanelId = SET_CITY;
            rebuild();
            openPanel();
        });
    }

    private void hiddenDialog() {
        List<String> hidden = store.hidden();
        if (hidden.isEmpty()) { toast(getString(R.string.toast_no_hidden)); return; }
        String[] names = new String[hidden.size()];
        for (int i = 0; i < names.length; i++) {
            String l = store.label(hidden.get(i));
            try { if (l == null) l = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(hidden.get(i), 0))); }
            catch (Exception e) { l = hidden.get(i); }
            names[i] = l;
        }
        new AlertDialog.Builder(this).setTitle(R.string.title_unhide)
                .setItems(names, (d, w) -> {
                    List<String> h = store.hidden(); h.remove(hidden.get(w)); store.setHidden(h); rebuild();
                }).show();
    }

    private String sleepLabel() {
        long left = store.sleepAt() - System.currentTimeMillis();
        return store.sleepAt() == 0 || left <= 0 ? getString(R.string.set_sleep_timer)
                : getString(R.string.set_sleep_left, (int) Math.max(1, (left + 59_999) / 60_000));
    }

    private void sleepDialog() {
        int[] mins = {0, 15, 30, 60, 90, 120};
        String[] opts = new String[mins.length];
        for (int i = 0; i < mins.length; i++) {
            opts[i] = mins[i] == 0 ? getString(R.string.sleep_off)
                    : getResources().getQuantityString(R.plurals.sleep_option, mins[i], mins[i]);
        }
        new AlertDialog.Builder(this).setTitle(R.string.title_sleep).setItems(opts, (d, w) -> {
            AlarmManager am = getSystemService(AlarmManager.class);
            PendingIntent pi = PendingIntent.getBroadcast(this, 0, new Intent(this, SleepReceiver.class),
                    PendingIntent.FLAG_IMMUTABLE);
            am.cancel(pi);
            if (mins[w] == 0) {
                store.setSleepAt(0);
            } else {
                long at = System.currentTimeMillis() + mins[w] * 60_000L;
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                store.setSleepAt(at);
                toast(getResources().getQuantityString(R.plurals.toast_sleep, mins[w], mins[w]));
            }
            closePanel();
            updateStatusLine();
        }).show();
    }

    private void homeSetupDialog() {
        boolean on = HomeButtonService.instance != null;
        new AlertDialog.Builder(this).setTitle(R.string.title_home_button)
                .setMessage(on ? getString(R.string.home_button_on)
                        : getString(R.string.home_button_off, getString(R.string.a11y_label)))
                .setPositiveButton(R.string.btn_accessibility_settings, (d, w) -> safeStart(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
                .setNegativeButton(R.string.btn_close, null).show();
    }

    /** Google Home panel (lights and other smart devices), part of Google TV's dreamx app. */
    private static Intent smartHomeIntent() {
        return new Intent("com.google.android.libraries.tv.smarthome.intent.action.OPEN_SMART_HOME");
    }

    private void openGoogleHomePanel() {
        try {
            startActivity(smartHomeIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            try {
                startActivity(new Intent("android.app.action.OPEN_NOTIFICATION_HANDLER_PANEL")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e2) {
                toast(getString(R.string.toast_google_home_panel_missing));
            }
        }
    }

    /** Google TV's own home screen, or null on TVs that don't have it. */
    private Intent googleTvHomeIntent() {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .setPackage("com.google.android.apps.tv.launcherx");
        return getPackageManager().resolveActivity(i, 0) != null ? i : null;
    }

    private void openGoogleHome() {
        Intent i = googleTvHomeIntent();
        if (i == null) { toast(getString(R.string.toast_google_home_missing)); return; }
        store.setGoogleHomeBypassUntil(System.currentTimeMillis() + 5 * 60_000L);
        safeStart(i);
    }

    // ================================================================== wallpaper

    // ================================================================== live scene (time of day + weather)

    private static final String[] PHASES = {"dawn", "day", "dusk", "night"};

    /** spring, summer, autumn, winter (northern hemisphere), or "holiday" from Dec 20 to Jan 1. */
    private String season() {
        if (forcedSeason != null) return forcedSeason;
        java.util.Calendar c = java.util.Calendar.getInstance();
        int m = c.get(java.util.Calendar.MONTH), day = c.get(java.util.Calendar.DAY_OF_MONTH);
        if ((m == java.util.Calendar.DECEMBER && day >= 20) || (m == java.util.Calendar.JANUARY && day == 1)) return "holiday";
        if (m >= 2 && m <= 4) return "spring";
        if (m >= 5 && m <= 7) return "summer";
        if (m >= 8 && m <= 10) return "autumn";
        return "winter";
    }

    /** The animation layers for a scene: weather first, then life and season on top. */
    private List<Integer> layersFor(String phase, String weather, String season) {
        List<Integer> l = new ArrayList<>();
        boolean night = phase.equals("night"), day = phase.equals("day");
        boolean calm = weather.equals("clear") || weather.equals("partly");
        switch (weather) {
            case "snow": l.add(SceneView.SNOW); break;
            case "rain": l.add(SceneView.RAIN); break;
            case "storm": l.add(SceneView.STORM); break;
            case "fog": l.add(SceneView.FOG); if (night) l.add(SceneView.FIREFLIES); break;
            case "partly": case "cloudy": l.add(SceneView.CLOUDS); break;
        }
        if (calm) {
            if (night) {
                if (!l.contains(SceneView.FIREFLIES) && !season.equals("winter") && !season.equals("holiday")) l.add(SceneView.FIREFLIES);
            } else {
                if (day && weather.equals("clear")) l.add(SceneView.SUNBEAMS);
                l.add(SceneView.MOTES);
                l.add(SceneView.BIRDS);
            }
            if (!night) {
                if (season.equals("autumn")) l.add(SceneView.LEAVES);
                if (season.equals("spring")) l.add(SceneView.PETALS);
                if (season.equals("summer")) l.add(SceneView.MOTES);
                if (season.equals("winter")) l.add(SceneView.FLURRIES);
            }
            if (night && season.equals("winter")) l.add(SceneView.FLURRIES);
        }
        if (season.equals("holiday") && night && !weather.equals("snow")) l.add(SceneView.SNOW);
        return l;
    }

    private static int minutesOf(String isoLocal) {
        // "2026-10-25T07:21"
        int t = isoLocal.indexOf('T');
        String hm = isoLocal.substring(t + 1);
        return Integer.parseInt(hm.substring(0, 2)) * 60 + Integer.parseInt(hm.substring(3, 5));
    }

    private String phaseNow() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        int now = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
        int rise = store.sunrise() >= 0 ? store.sunrise() : 6 * 60 + 30;
        int set = store.sunset() >= 0 ? store.sunset() : 18 * 60;
        if (Math.abs(now - rise) <= 45) return "dawn";
        if (Math.abs(now - set) <= 45) return "dusk";
        return now > rise && now < set ? "day" : "night";
    }

    /** Weather kind as text, from the last weather report (clear when weather is off or stale). */
    private String weatherNow() {
        if (!store.weatherOn() || System.currentTimeMillis() - store.weatherTime() > 3 * 3600_000L) return "clear";
        switch (WeatherIcon.fromCode(store.weatherCode())) {
            case WeatherIcon.PARTLY: return "partly";
            case WeatherIcon.CLOUDY: return "cloudy";
            case WeatherIcon.FOG: return "fog";
            case WeatherIcon.RAIN: return "rain";
            case WeatherIcon.SNOW: return "snow";
            case WeatherIcon.STORM: return "storm";
            default: return "clear";
        }
    }

    /** Picks the scene, re-lights the forest and swaps the animation only when the scene changes. */
    private void applyScene() {
        if (bgView == null) return;
        String key;
        if (forcedScene != null) key = forcedScene;
        else if (!store.liveScene()) key = "day/snow";
        else key = phaseNow() + "/" + weatherNow();
        if (key.equals(sceneKey)) return;
        sceneKey = key;
        String phase = key.substring(0, key.indexOf('/')), weather = key.substring(key.indexOf('/') + 1);

        Bitmap ready = graded.get(store.background() + "|" + phase + "/" + weather);
        if (ready != null) { showScene(key, phase, weather, ready); return; }
        // Decoding and grading the photo takes a few hundred ms on a TV: draw the screen first, then fade it in.
        if (bgView.getDrawable() == null) bgView.setBackgroundColor(0xFF1B2233);
        new Thread(() -> {
            Bitmap bm = graded(phase, weather);
            runOnUiThread(() -> { if (key.equals(sceneKey) && bgView != null) showScene(key, phase, weather, bm); });
        }, "lumen-scene").start();
    }

    private void showScene(String key, String phase, String weather, Bitmap bm) {
        boolean first = bgView.getDrawable() == null;
        bgView.setImageBitmap(bm);
        if (first) { bgView.setAlpha(0f); bgView.animate().alpha(1f).setDuration(250).start(); }
        for (View v : sceneViews) root.removeView(v);
        sceneViews.clear();
        SceneView.Stack stack = new SceneView.Stack(this, layersFor(phase, weather, season()), bm);
        root.addView(stack, root.indexOfChild(bgView) + 1, new FrameLayout.LayoutParams(-1, -1));
        sceneViews.add(stack);
    }

    /** Folder for your own background pictures (copy JPG/PNG files here). */
    private java.io.File backgroundsDir() {
        java.io.File dir = getExternalFilesDir("backgrounds");
        if (dir != null && !dir.exists()) dir.mkdirs();
        return dir;
    }

    private List<String> backgroundFiles() {
        List<String> out = new ArrayList<>();
        java.io.File dir = backgroundsDir();
        java.io.File[] fs = dir != null ? dir.listFiles() : null;
        if (fs != null) for (java.io.File f : fs) {
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp")) out.add(f.getName());
        }
        Collections.sort(out);
        return out;
    }

    /** Your chosen picture (scaled to about screen size), or the built-in forest. */
    private Bitmap loadBackground(BitmapFactory.Options o) {
        String name = store.background();
        java.io.File dir = backgroundsDir();
        if (!name.isEmpty() && dir != null) {
            java.io.File f = new java.io.File(dir, name);
            if (f.exists()) {
                BitmapFactory.Options b = new BitmapFactory.Options();
                b.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getAbsolutePath(), b);
                int sample = 1;
                while (b.outWidth / (sample * 2) >= 1920 && b.outHeight / (sample * 2) >= 1080) sample *= 2;
                BitmapFactory.Options real = new BitmapFactory.Options();
                real.inSampleSize = sample;
                Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath(), real);
                if (bm != null) return bm.isMutable() ? bm : bm.copy(Bitmap.Config.ARGB_8888, false);
            }
        }
        return BitmapFactory.decodeResource(getResources(), R.drawable.forest, o);
    }

    private UploadServer uploadServer;

    private String tvAddress() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            android.net.LinkProperties lp = cm.getLinkProperties(cm.getActiveNetwork());
            if (lp != null) for (android.net.LinkAddress la : lp.getLinkAddresses())
                if (la.getAddress() instanceof java.net.Inet4Address) return la.getAddress().getHostAddress();
        } catch (Exception ignored) { }
        return null;
    }

    /** Shows the address to open on a phone; the page there sends a photo straight to the TV. */
    private void uploadDialog() {
        String ip = tvAddress();
        if (ip == null) { toast(getString(R.string.toast_connect_wifi)); return; }
        String url = "http://" + ip + ":" + UploadServer.PORT;
        TextView big = new TextView(this);
        big.setText(url);
        big.setTextColor(Color.WHITE);
        big.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        big.setGravity(Gravity.CENTER);
        big.setPadding(dp(24), dp(16), dp(24), dp(8));
        TextView how = new TextView(this);
        how.setText(R.string.upload_instructions);
        how.setTextColor(0xCCFFFFFF);
        how.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        how.setGravity(Gravity.CENTER);
        how.setPadding(dp(24), dp(4), dp(24), dp(16));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(big);
        box.addView(how);
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle(R.string.title_upload).setView(box)
                .setNegativeButton(R.string.btn_done, null).create();
        uploadServer = new UploadServer(this, backgroundsDir(), f -> runOnUiThread(() -> {
            store.setBackground(f.getName());
            graded.clear();
            sceneKey = null;
            applyScene();
            how.setText(getString(R.string.upload_received, f.getName()));
        }));
        uploadServer.start();
        dlg.setOnDismissListener(d -> {
            if (uploadServer != null) { uploadServer.stop(); uploadServer = null; }
            if (firstFocus != null) firstFocus.post(firstFocus::requestFocus);
        });
        dlg.show();
    }

    private void backgroundDialog() {
        List<String> files = backgroundFiles();
        List<String> names = new ArrayList<>();
        names.add(getString(R.string.bg_builtin));
        names.addAll(files);
        int current = files.indexOf(store.background()) + 1;
        java.io.File dir = backgroundsDir();
        if (files.isEmpty()) toast(getString(R.string.toast_add_pictures,
                dir != null ? dir.getAbsolutePath() : getString(R.string.bg_folder_fallback)));
        new AlertDialog.Builder(this).setTitle(R.string.title_background)
                .setSingleChoiceItems(names.toArray(new String[0]), current, (d, w) -> {
                    store.setBackground(w == 0 ? "" : files.get(w - 1));
                    d.dismiss();
                    graded.clear();
                    sceneKey = null;
                    applyScene();
                    if (firstFocus != null) firstFocus.post(firstFocus::requestFocus);
                })
                .setNegativeButton(R.string.btn_close, null).show();
    }

    /** The misty forest photo (CC0, Jay Mantri via Pexels) re-lit for the time of day and weather. */
    private synchronized Bitmap graded(String phase, String weather) {
        String key = store.background() + "|" + phase + "/" + weather;
        Bitmap cached = graded.get(key);
        if (cached != null) return cached;
        if (graded.size() > 3) { graded.clear(); }   // keep memory low on the TV
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inScaled = false;
        Bitmap src = loadBackground(o);
        Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);

        // Light of the hour: saturation, then per-channel scale and lift.
        float sat; float[] m; // m = {rScale, gScale, bScale, rAdd, gAdd, bAdd}
        switch (phase) {
            case "dawn":  sat = 0.5f; m = new float[]{0.86f, 0.78f, 0.84f, 14, 6, 14}; break;
            case "dusk":  sat = 0.45f; m = new float[]{0.74f, 0.60f, 0.72f, 12, 4, 20}; break;
            case "night": sat = 0.30f; m = new float[]{0.24f, 0.30f, 0.46f, 2, 6, 18}; break;
            default:      sat = 0.70f; m = new float[]{0.78f, 0.84f, 0.90f, 0, 2, 8}; break;
        }
        switch (weather) {
            case "snow":   // the original Winter Snowfall mauve, darker at night
                sat = 0.15f;
                m = phase.equals("night") ? new float[]{0.36f, 0.34f, 0.46f, 4, 4, 14}
                        : new float[]{0.64f, 0.62f, 0.68f, 8, 6, 16};
                break;
            case "cloudy": case "partly":
                sat *= weather.equals("cloudy") ? 0.55f : 0.8f;
                for (int i = 0; i < 3; i++) m[i] *= weather.equals("cloudy") ? 0.86f : 0.94f;
                break;
            case "rain":
                sat *= 0.45f;
                for (int i = 0; i < 3; i++) m[i] *= 0.74f;
                m[5] += 10;
                break;
            case "storm":
                sat *= 0.35f;
                for (int i = 0; i < 3; i++) m[i] *= 0.56f;
                m[5] += 12;
                break;
            case "fog":
                sat *= 0.4f;
                for (int i = 0; i < 3; i++) { m[i] *= 0.7f; m[i + 3] += phase.equals("night") ? 18 : 60; }
                break;
        }
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(sat);
        cm.postConcat(new ColorMatrix(new float[]{
                m[0], 0, 0, 0, m[3],
                0, m[1], 0, 0, m[4],
                0, 0, m[2], 0, m[5],
                0, 0, 0, 1, 0}));
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        paint.setColorFilter(new ColorMatrixColorFilter(cm));
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        c.drawBitmap(src, 0, 0, paint);

        // A soft glow in the sky at dawn and dusk.
        if (phase.equals("dawn") || phase.equals("dusk")) {
            int glow = phase.equals("dawn") ? 0x40FFB89A : 0x40FF9A6C;
            Paint g = new Paint();
            g.setShader(new android.graphics.RadialGradient(out.getWidth() * 0.72f, out.getHeight() * 0.18f,
                    out.getWidth() * 0.55f, glow, glow & 0x00FFFFFF, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, out.getWidth(), out.getHeight(), g);
        }
        // Darker top so the clock and weather read well over bright skies.
        Paint top = new Paint();
        top.setShader(new LinearGradient(0, 0, 0, out.getHeight() * 0.45f, 0x66000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, out.getWidth(), out.getHeight() * 0.45f, top);
        // Darker bottom so the apps read well.
        Paint shade = new Paint();
        shade.setShader(new LinearGradient(0, out.getHeight() * 0.55f, 0, out.getHeight(),
                0x00000000, 0x8C000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, out.getWidth(), out.getHeight(), shade);
        src.recycle();
        graded.put(key, out);
        return out;
    }

    // ================================================================== helpers

    private interface TextResult { void onText(String s); }

    private void textDialog(String title, String current, String hint, TextResult r) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(current);
        e.setHint(hint);
        e.setSelectAllOnFocus(true);
        e.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(e);
        AlertDialog dlg = new AlertDialog.Builder(this).setTitle(title).setView(box)
                .setPositiveButton(R.string.btn_save, (d, w) -> r.onText(e.getText().toString()))
                .setNegativeButton(R.string.btn_cancel, null).show();
        e.setOnEditorActionListener((v, action, ev) -> {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
    }

    private void safeStart(Intent i) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            toast(getString(R.string.toast_couldnt_open));
        }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
}
