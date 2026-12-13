package com.home.tvlauncher;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;

import java.util.Locale;

/**
 * The language Lumen shows: the TV's own language when Lumen has a translation for it,
 * otherwise English, unless one was chosen in Settings → Language.
 * Every screen, service and receiver that shows text wraps its Context with {@link #wrap}.
 * The translations offered are listed once, in res/values/languages.xml.
 */
final class Lang {
    /** The stored choice that follows the TV's language. */
    static final String SYSTEM = "";
    /** The language used when the TV's language has no translation. */
    static final String FALLBACK = "en";

    private Lang() { }

    /** Language tags of the translations, in the order shown in Settings. */
    static String[] translations(Context c) {
        return c.getResources().getStringArray(R.array.translations);
    }

    /** The TV's own language, whatever Lumen is set to. */
    static Locale systemLocale() {
        return Resources.getSystem().getConfiguration().getLocales().get(0);
    }

    /** The translation that matches the TV's language ("pt-BR" first, then "pt"), or null if there is none. */
    static String systemTranslation(Context c) {
        Locale sys = systemLocale();
        String full = sys.toLanguageTag();
        String lang = sys.getLanguage();
        String match = null;
        for (String t : translations(c)) {
            if (t.equalsIgnoreCase(full)) return t;
            if (t.equalsIgnoreCase(lang)) match = t;
        }
        return match;
    }

    /** The translation Lumen shows now: the one chosen, or the TV's, or English. */
    static String effective(Context c) {
        String chosen = new Store(c).language();
        if (!chosen.isEmpty()) return chosen;
        String sys = systemTranslation(c);
        return sys != null ? sys : FALLBACK;
    }

    /** The locale Lumen should use now. Following the TV keeps its region, for date and number formats. */
    static Locale current(Context c) {
        String chosen = new Store(c).language();
        if (chosen.isEmpty() && systemTranslation(c) != null) return systemLocale();
        return Locale.forLanguageTag(effective(c));
    }

    /** A Context whose resources, dates and numbers are in Lumen's language. */
    static Context wrap(Context base) {
        Locale l = current(base);
        Locale.setDefault(l);
        Configuration conf = new Configuration(base.getResources().getConfiguration());
        conf.setLocale(l);
        return base.createConfigurationContext(conf);
    }

    /** A language's name in that language: "Français", "Português". */
    static String nativeName(Locale l) {
        String n = l.getDisplayLanguage(l);
        return n.isEmpty() ? l.toLanguageTag() : n.substring(0, 1).toUpperCase(l) + n.substring(1);
    }

    static String nativeName(String tag) {
        return nativeName(Locale.forLanguageTag(tag));
    }

    /** The value shown on the Settings row: "System (Français)", or the language in use. */
    static String settingsValue(Context c) {
        String chosen = new Store(c).language();
        if (chosen.isEmpty() && systemTranslation(c) != null)
            return c.getString(R.string.value_language_system, nativeName(systemLocale()));
        return nativeName(effective(c));
    }

    /** Open-Meteo geocoding returns place names in Lumen's language. */
    static String geocodingLanguage() {
        return Locale.getDefault().getLanguage();
    }
}
