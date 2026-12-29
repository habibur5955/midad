<img src="docs/icon.svg" width="120" alt="Midad icon: the Arabic letter meem with a nuqta">

# Midad مداد

Arabic and English calligraphy for Android tablets and phones. Midad means ink.

It writes the way a flat reed pen does. Thick and thin come from the direction of your stroke, and pressure opens the nib if you want it to.

**[Download the latest version](https://github.com/habibur5955/midad/releases/latest)**

Open the page on your Android device, tap the `.apk` file under Assets, then open it to install. Android warns you because the app isn't from the Play Store.

## What it does

- Arabic pens: Thuluth, Jali, Naskh, Diwani, Ruqah, Farsi, Kufi, Maghribi and Sunbuli
- English pens: Italic, Foundational, Uncial, Blackletter, Capitals, Copperplate and Spencerian
- Art pens: dry reed, brush, chalk, shadowed, two-tone and more
- Papers, photo backgrounds, layers, and guides measured in nuqtas or nib widths
- Replay your writing and save it as a video
- Kashida stretch, mirror, and a practice mode that compares your writing with a model
- Export as PNG, SVG or PDF

It works offline, has no ads or accounts, and collects nothing about you.

## What you need

Android 11 or newer. A tablet with a pressure pen is best. Your finger works too.

The pencil button is supported on the OnePlus Pencil 2 Pro and on pens that use Android's standard stylus button.

## Build it

You need JDK 17 or newer and the Android SDK.

```
./gradlew assembleDebug
```

The release build is only signed when the maker's key is present. The key isn't in this repository.

The code's package is still `app.qalam`, from the app's first name.

## License

Midad is open source under the [MIT License](LICENSE). You can use, change and share it, including on other platforms, as long as you keep the copyright and license notice.

Everything you make with Midad is yours.

© 2026 Habib

Made by Habib · [SlashPie](https://slashpie.com) · info@slashpie.com
