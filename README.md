# ZV Companion

An open-source Android companion app for the **Sony ZV-E10**. It imports photos and videos,
works as a remote control with live view, and sends your phone's location to the camera. No
Sony account or Sony app needed.

> Not affiliated with or endorsed by Sony. "Sony" and "ZV-E10" are trademarks of Sony Group Corporation.

## Features

- **Import over USB (MTP) or Wi-Fi.** Browse the card by day, see what is new, and import JPG, RAW (ARW)
  and MP4 files. New files land in `DCIM/ZV-E10`; RAW files go to `Documents/ZV-E10 RAW`.
- **Geotagging.** The app can record your route while you shoot. On import it writes the
  location into JPG EXIF data and MP4 files, and saves an `.xmp` sidecar next to each RAW file.
  It uses the time zone of the place where you were.
- **Location to the camera over Bluetooth.** The app pairs with the camera like Sony's own app.
  It then keeps sending GPS position and time, so the camera geotags every shot itself, RAW included.
- **Remote control with live view** (camera in *Smartphone Connect*). Set aperture, shutter speed, ISO,
  exposure compensation, white balance and focus mode. Take photos, and start or stop video recording.
- **Map** of your route and your geotagged shots, by day (OpenStreetMap).
- **Overview screen and home screen widget.** See the camera's battery and free space, the
  Bluetooth link, and a one-tap route switch.
- English and Dutch.

## Requirements

- Android 10 (API 29) or newer.
- A Sony ZV-E10. Other Sony cameras that speak the same protocols may work, but are untested.

## Building

```sh
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # unit tests
```

The build needs JDK 17 and the Android SDK (set `sdk.dir` in `local.properties` or `ANDROID_HOME`).

## Using it

| What | On the camera | In the app |
|---|---|---|
| USB import | MENU → Network → USB Connection → **MTP** | Connect the cable; the app opens by itself |
| Wi-Fi import | ▶ playback → send button (*Send to Smartphone*) | Import → enter the network name and password once → Connect |
| Remote control | MENU → Network → **Smartphone Connect** | Remote → Connect |
| Location to camera | MENU → Network → Bluetooth Settings: Bluetooth On, Location Info Link On, Pairing | Location → Find camera |

## How it talks to the camera

- **USB:** standard MTP through Android's `MtpDevice`. Before the session starts, one raw PTP
  request reads the battery level.
- **Wi-Fi:** PTP/IP on port 15740, with Sony's SDIO extensions:
  - `0x9210` opens the session (contents transfer or remote), followed by the `0x9201` handshake.
  - `0x9209` reads all settings and `0x9205` changes one.
  - `0x9207` presses the shutter and movie buttons.
  - Live view comes from object handle `0xFFFFC002`.
- **Bluetooth LE:**
  - Location service `8000DD00-…`: the app writes 95-byte location packets to `DD11`, after the lock and enable writes on `DD30`/`DD31` (where the camera has them).
  - Pairing service `8000EE00-…`.

Wireless deleting is not possible on the ZV-E10: the camera opens the card read-only over Wi-Fi.

## Privacy

Everything stays on your phone. The app has no account, no analytics and no server. Network
traffic goes only to the camera and, for the map, to OpenStreetMap tile servers.

## License

MIT, see [LICENSE](LICENSE).
