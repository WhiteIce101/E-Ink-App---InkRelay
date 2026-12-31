# InkRelay

A Kotlin Android app for sending black-and-white photos to a DV4310-EI
264 × 176 e-paper display over NFC. Includes a dithered preview, drag and
pinch-to-zoom controls, fit/fill modes, and transfer progress. The app UI is in
Traditional Chinese.

## Usage

1. Use an NFC-enabled phone running Android 9 (API 28) or later and enable NFC.
2. Open the app, choose a photo, and adjust its framing in the preview.
3. Tap the NFC send button and hold the phone near the display's NFC coil until
   the transfer finishes, then check the display.

## NFC transfer logs

After sending an image, tap **查看上次 NFC 電源狀態** to view the SCAP, XVDD,
and UART readiness flags from the last transfer with recorded samples. Each dot
represents one register read. The timeline ends at the last read.

Enable USB debugging on your phone, connect it over USB, and run this command
in PowerShell before starting an NFC transfer:

```powershell
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" logcat -s InkRelayNfc:D
```

The log shows packet timing, SIC4310 power status and TxRU replies, and STM8
acknowledgements. Press Ctrl+C to stop viewing the log.

Tap **讀取板上 EEPROM** and hold the phone near the board to view pages
`00`–`33` in hex. If the tag is unformatted and contains no other user data,
**寫入電源紀錄** saves the first and last Power_Status flag values from the
latest transfer on page `33`. Tap the same board again to write and verify
the record.

## Build

Use JDK 17 and Android SDK 35. Set your SDK location through `ANDROID_HOME` or
`sdk.dir` in `local.properties`, then run:

```powershell
.\gradlew.bat assembleDebug
```

On macOS/Linux, use `./gradlew assembleDebug`. The debug APK is generated at
`app/build/outputs/apk/debug/app-debug.apk`.

## File tree

```text
InkRelay/
├── app/
│   ├── build.gradle.kts          # Android app configuration
│   └── src/main/
│       ├── AndroidManifest.xml   # App entry point and NFC requirements
│       └── java/dev/inkrelay/
│           ├── MainActivity.kt   # Photo editing, preview, and NFC lifecycle
│           └── Panel.kt          # Display protocol and image transfer
├── gradle/wrapper/               # Gradle wrapper JAR and configuration
├── gradlew                      # macOS/Linux build launcher
├── gradlew.bat                  # Windows build launcher
├── settings.gradle.kts          # Repositories and app module
└── README.md
```

Generated build files and local APKs are omitted from the tree.
