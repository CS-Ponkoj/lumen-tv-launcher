# Lumen: an ad-free, glass-style Google TV launcher

A small (~360 KB) home screen for Android / Google TV with a frosted-glass look.
No ads, no recommendations, no tracking. Internet is used only for the optional weather and the local photo upload (see below).

![Lumen on a clear autumn day](docs/home-day.jpg)

## Features
Lumen 2 has one look, **Winter Snowfall**: a misty forest with gently falling snow, laid out like Google TV.

- **Info panel** (top left): clock and date, optional live weather, a status line
  (Wi-Fi · data used today · sleep timer) and a greeting
- **Pills** (top right): Inputs, Wi-Fi, Settings
- **Favourites tray** with the selected app's name in large type, then **Recent** and **All apps**
- **Live scene**: the picture is re-lit for dawn, day, dusk and night, with animated weather
  (snow, rain, storm, fog, clouds), sunbeams and birds on clear days, fireflies on clear nights,
  and seasonal leaves, blossom and flurries
- **Your own background**: Settings → Upload picture from phone shows an address; open it on your
  phone (same Wi-Fi), pick a photo and it becomes the background. Or copy pictures to `Android/data/com.home.tvlauncher/files/backgrounds/`
  on the TV, then Settings → Background picture. The live scene keeps working on top of it.
- Long-press OK on an app: add to favourites, move, rename, hide, app info
- Settings panel: language, weather city and units, clock format, hidden apps, input names,
  sleep timer, screensaver, navigation sounds
- **Five languages**: English, Français, Español, Italiano, Deutsch (see [Languages](#languages))
- Optional accessibility service so the remote's Home button opens Lumen
- Internet is used **only** for the optional weather and the local photo upload (see Network and privacy)

Looking for the themes, wallpapers and card styles of Lumen 1? They live on the
[`v1` branch](../../tree/v1).

## Languages
Lumen speaks English, French, Spanish, Italian and German. Settings → Language offers:

- **System language (…)**: follows the TV's language, shown in brackets. When Lumen has no
  translation for it, this line is greyed out and Lumen uses English.
- **Available translations**: pick one to keep Lumen in that language whatever the TV is set to.

Dates, the weather line and the city names from the weather service follow the language you choose.

### Add a translation
No Java to touch: every text the app shows lives in `res/values/strings.xml`.

1. Copy `res/values/strings.xml` to `res/values-xx/strings.xml`, where `xx` is the language code
   (`pt`, `nl`, `pl`...; `pt-rBR` for a regional variant).
2. Translate the text between the tags. Leave out the entries marked `translatable="false"`.
   Keep the placeholders (`%1$s`, `%1$d`, `%d`, `%%`) as they are; you can move them within the sentence.
   Write an apostrophe as `’` or `\'`, and a line break as `\n`. For `plurals`, give the forms your
   language needs (`one`, `few`, `many`, `other`...).
3. Add `<item>xx</item>` to `res/values/languages.xml`. That is the list shown in Settings → Language,
   each language named in its own language.
4. Build. The build checks your file and stops with a clear message if an entry is missing or extra,
   a placeholder differs from the English, or the language is not in `languages.xml`.
   You can run the check alone: `python3 tools/check-translations.py`

When you add a feature, put its text in `res/values/strings.xml` and read it with `getString(R.string...)`.
`tools/check-strings.py` fails the build if words a person would read are written in the Java code;
a line that really needs one can end with `// i18n-ignore`.

## Tested on
TCL Smart TV Pro (G03_4K_US), Google TV 11 (Android 11), firmware GTV93, debloated with
[cleanyourtv](https://github.com/Gathin23/cleanyourtv). Also runs in the Android TV 11 emulator.

## Network and privacy
- **Weather** (optional, off until you set a city): your city name is sent to
  [Open-Meteo](https://open-meteo.com/) for the forecast. No account, no key.
- **Upload picture from phone**: a small web page served on your home network only while that screen
  is open on the TV; it accepts one image at a time and closes when you press Done.
- Nothing else: no ads, no analytics, no tracking, no accounts.

## Install on your TV
1. Download `lumen.apk` from the [latest release](../../releases/latest).
2. Get it onto the TV, either:
   - **From a PC with ADB:** enable *Developer options* and *USB debugging* on the TV, then
     `adb connect <tv-ip>` and `adb install lumen.apk`, or
   - **On the TV:** install the *Downloader* app from the Play Store, allow it to install unknown apps,
     and open the release link.
3. Open **Lumen** from your apps.
4. To make the remote's Home button open it: Settings → System → Accessibility →
   turn on **Lumen - Home button** (or use the side panel → Home button setup).
5. Some TVs (TCL among them) switch that off at every restart. To have Lumen turn it back on whenever
   it opens, grant it once over ADB:
   `adb shell pm grant com.home.tvlauncher android.permission.WRITE_SECURE_SETTINGS`
6. TCL TVs also block apps from starting by themselves. Allow Lumen to, and save it so it survives a
   restart (the second command matters: without it the TV forgets the first). The TV then goes to Lumen
   on its own after every restart:
   `adb shell cmd appops set com.home.tvlauncher APP_AUTO_START allow`
   `adb shell cmd appops write-settings`

To undo: turn that service off, or uninstall the app.

Should work on Android TV / Google TV 9 and newer.

## Build from source (no Gradle)
Needs JDK 17 and Android SDK `build-tools;34.0.0` + `platforms;android-30`.

```sh
sh build.sh              # Windows (Git Bash); outputs build/lumen.apk
adb install -r build/lumen.apk
```

On Linux, `build-linux.sh` does the same and lets you pick the SDK, JDK and signing key:

```sh
JAVA_HOME=/path/to/jdk-17 ANDROID_SDK=~/Android/Sdk \
KEYSTORE=my.keystore KS_PASS=... KS_ALIAS=... ./build-linux.sh
```

Both builds first check that no text is written in the code and that every translation is complete
(`tools/check-strings.py` and `tools/check-translations.py`, Python 3).

Then on the TV: Settings → System → Accessibility → turn on **Lumen - Home button**.

## License
MIT  see [LICENSE](LICENSE).
