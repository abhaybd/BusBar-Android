# BusBar for Android

BusBar shows the next departure at your selected stop in an ongoing Android notification. Open the app for the upcoming departures, or add the home-screen widget to see the next departure time.

This is the Android counterpart to [BusBar for macOS](https://github.com/abhaybd/BusBar).

## Build and install

Requires Android 8.0 or newer on the device, JDK 17, and Android SDK Platform 36 to build. Open the repository in Android Studio or use the Gradle wrapper:

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Set up

1. Open BusBar and tap **Add a stop**. Search nearby using Android location, browse Princeton’s TigerTransit stops by name, or enter a stop ID.
2. For NJ Transit and other Transitland agencies, save your [Transitland API key](https://www.transit.land/documentation/rest-api#configuring-access) in **Settings**. TigerTransit uses [Princeton’s TripShot schedule](https://princeton-mv.tripshot.com/v1/gtfs.zip) and works without a key.
3. Use **Manage stops** to rename stops and choose which routes to show. The active stop defaults to the closest saved stop with upcoming departures when location is available. Use the stop picker to pin a particular stop.
4. Tap **Enable** under **Arrival notification** and allow notifications when Android asks. Use **Pause** in the notification to stop tracking. To resume tracking after a reboot, turn on **Resume after restart** in Settings.
5. Tap **Add widget** or select **BusBar** from your launcher’s widget picker.

Choose **Settings → Appearance** to use System, Light, or Dark for both the app and the widget.

**Settings → Nearby radius** defaults to 50 miles. When your location is outside the radius of every saved stop, the app and widget show **No saved stop nearby** and BusBar hides the arrival notification. Open BusBar when you’re back nearby to resume tracking.

TigerTransit departures are scheduled. Transitland departures display live predictions where the feed provides them. Live tracking attempts to refresh about every 45 seconds while Android allows it. Android can defer refreshes during sleep and allows users to swipe away the ongoing notification on unlocked devices starting with Android 14. The widget shows an absolute departure time. When live tracking is off, Android schedules widget updates at intervals of at least 15 minutes. Tap the widget to open BusBar and use **Refresh** to fetch departures immediately.

The Android location grant is optional. BusBar uses it while the app is open and can continue using it during live tracking started from the app. After a reboot, open BusBar to resume live location updates. A nearby Transitland search sends the search coordinates to Transitland. Saved stops, the last location, and the API key are stored in private app storage.

## License

[MIT](LICENSE)
