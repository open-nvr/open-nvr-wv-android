# OpenNVR for Android (WebView app)

An Android app for [OpenNVR](https://github.com/open-nvr/open-nvr), the open-source video recorder you run on your own server. It opens your server's web interface in a full-screen app, so you get live view, playback, alerts and search on your phone with nothing extra to install on the server.

This is the WebView app: it shows your server's own web interface, so every server update is in the app straight away. A separate native app is planned.

## Install

- **Google Play:** [OpenNVR on Google Play](https://play.google.com/store/apps/details?id=org.opennvr.android)
- **APK:** download `app-opennvr-release.apk` from the [latest release](https://github.com/open-nvr/open-nvr-wv-android/releases/latest) and open it on your phone. Android asks once to allow installs from your browser or file manager.

The Play version and the APK are signed with the same key, so either one installs over the other and keeps your settings.

Needs Android 8.0 or newer and an OpenNVR server the phone can reach (on the same network, over a VPN, or from the internet).

## Using it

1. Open the app and enter your server's address, for example `192.168.1.50` or `nvr.example.com`. The app always connects over HTTPS.
2. If the server's certificate isn't from a public authority (the usual case for a server on your own network), the app shows its fingerprint and asks whether to trust it. After that it accepts only that exact certificate for that server. If the certificate changes, the app asks again.
3. Sign in with your OpenNVR account.

To switch to another server, press Back until you reach the first page: the app then offers **Reload**, **Change server** and **Exit**. **Change server** is also on the screen shown when the server can't be reached.

## On a television

On Android TV and Google TV the same app starts with screens made for the remote, because the web interface needs touch or a mouse:

- **Cameras:** every camera as a tile with a recent picture. OK opens it live, full screen; left and right step through the cameras.
- **Multi-view:** four cameras at once, live. Press past the left or right edge for the next four.
- **Tour:** cycles through the cameras, 15 seconds each, skipping the ones that are offline.
- **Alerts** and **Events:** newest first, with the picture of the selected entry. Events can be narrowed by day, camera and kind of object. OK plays the recording around that moment.
- **Recordings:** from a live camera, press OK and choose **Recordings**. Left and right move 10 seconds (hold for a minute at a time), up and down change the speed from 0.5× to 8×, OK pauses. Hold OK to jump to an hour or another day. The bar along the bottom shows the day and where there is footage.

Sign in on the first screen with the server address, your user name and password, and the code from your authenticator app if your account uses one. An account that has not yet set up two-step sign-in must do that once in the web interface or on a phone.

The television screens are new. They have run on one Android TV set against a test server; H.265 recordings, tour mode and sound are not yet checked.

## Privacy

The app talks only to the server you enter. It has no analytics, ads, tracking or crash reporting. See [PRIVACY.md](PRIVACY.md).

## Building

Requires JDK 17 and the Android SDK (compile SDK 36).

```sh
./gradlew assembleOpennvrDebug          # debug APK
./gradlew bundleOpennvrRelease          # Play bundle (.aab)
./gradlew assembleOpennvrRelease        # release APK
```

Release builds are signed only when a `keystore.properties` file exists next to `build.gradle`:

```properties
storeFile=your-key.jks
storePassword=...
keyAlias=...
keyPassword=...
```

The keystore and `keystore.properties` are never committed (see `.gitignore`).

## Contributing

Bugs and ideas: [open an issue](https://github.com/open-nvr/open-nvr-wv-android/issues). Problems with OpenNVR itself, such as what a page shows or does, belong in the [main repository](https://github.com/open-nvr/open-nvr/issues).

## Licence

[AGPL-3.0-or-later](LICENSE), the same as OpenNVR.
