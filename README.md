# Zoo

<a href="https://github.com/suvo-sos/zoo/releases/latest/download/zoo.apk">
  <img alt="Download Zoo APK" src="https://img.shields.io/badge/Download%20Zoo%20APK-30D158?style=for-the-badge&logo=android&logoColor=white" height="52">
</a>

**Open source** (MIT) · Android

Control **OpenClaw** from a Dynamic-Island-style pill at the top of your phone — in-app, or floating over every app.

## Demo

[![Watch the Zoo demo video](assets/zoo-demo-thumbnail.jpg)](https://github.com/suvo-sos/zoo/raw/main/assets/zoo-demo.mp4)

[Watch the demo video](https://github.com/suvo-sos/zoo/raw/main/assets/zoo-demo.mp4)

## Features

- **Island overlay** — compact pill, tap to expand; swipe between Chat, History, and Gateway pages
- **Live chat** — streaming replies, model picker, reasoning levels (Low → Extra high)
- **Hands-free mode** — talk instead of typing; replies are read aloud, dots on the right show your voice level
- **Gateway connection** — pairing with approval, live ping monitor chart
- **Closed pill** — Zoo branding + claw/paper-plane animation idle, scribble loading + status while working, pixel-cube “Done” state

## Install

1. Tap the download button above (latest release APK).
2. Open it and allow installs from your browser/files app.
3. In Zoo, paste your gateway URL + token, tap **Connect**, then approve on the Mac: `openclaw devices approve <requestId>`.

## Build

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/zoo.apk
```

Kotlin + Jetpack Compose · package `com.zoo` · minSdk 26 · compile/target 37

## License

[MIT](LICENSE)
