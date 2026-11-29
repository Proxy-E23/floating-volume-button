# Floating Volume Button

A tiny Android app with a single job: a discreet floating button that expands into **+** and **−** to raise or lower the volume.

```
  +
  ♪   ← tap this
  −
```

No ads, no internet access, no tracking, and the smallest set of permissions possible.

Available in English and Spanish (it follows your phone's language).

## Features

- Small, semi-transparent button that stays out of the way
- Tap it and **+** and **−** slide out from it; they collapse by themselves after 3 seconds
- Hold **+** or **−** to keep changing the volume
- Drag it anywhere on the screen
- Adapts to the screen edges: vertical in the middle of the screen, a horizontal row along the top or bottom edge, and it steps aside in the corners so everything fits
- Stop it from the notification, without opening the app
- Controls the media volume and shows the current level (in %) on the main button
- Works over any app

## Permissions

| Permission | Why it is needed |
|---|---|
| Display over other apps (`SYSTEM_ALERT_WINDOW`) | To draw the floating button on top of other apps. You grant it manually the first time. |
| Foreground service (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`) | To keep the button alive in the background. Shows a minimal, silent notification. |
| Notifications (`POST_NOTIFICATIONS`, Android 13+) | To show that notification with its **Stop** button. The button works even if you deny it. |

Changing the volume does not require any permission. The app does not request internet, storage, microphone, contacts or anything else.

## Usage

1. Open the app. The first time, Android asks you to allow **Display over other apps**. Enable it and open the app again.
2. The floating button appears. Tap it to show **+** and **−**.
3. To turn the button off, tap **Stop** in the notification or open the app again.

## Install

Download the APK from the latest build in the **Actions** tab (artifact `floating-volume-button-apk`) or from the **Releases** page, then open it on your phone. Android may ask you to allow installing apps from unknown sources.

Requires Android 8.0 (API 26) or newer.

## Build from source

The repository includes a GitHub Actions workflow that builds a debug APK on every push to `main`. To build locally you need JDK 17, the Android SDK and Gradle 8.9 or newer:

```
gradle assembleDebug
```

The APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

## Project structure

```
app/src/main/java/com/floatingvolumebutton/
├── MainActivity.kt      Turns the floating button on or off
└── FloatingService.kt   Draws the buttons, changes the volume and handles the layout
app/src/main/res/
├── values/strings.xml      English texts (default)
├── values-es/strings.xml   Spanish texts
├── drawable/               App icon and notification icon (vector)
└── mipmap-anydpi-v26/      Adaptive launcher icon (supports themed icons)
```

## Adding a language

Copy `app/src/main/res/values/strings.xml` into a new folder named `values-<language code>` (for example `values-fr` or `values-pt`) and translate the texts. Android picks the right one automatically.

## License

[MIT](LICENSE)
