# Record Collection

A self-hosted music player for Android, built for [Subsonic](http://www.subsonic.org/)-compatible servers (Navidrome, Airsonic, Subsonic, etc.).

---

## What it is

Record Collection is a record-first Android client for a large, self-hosted music library. It is built for listening to one record through, start to finish: browse the collection like a crate of LPs, pick one, and play it. There are no playlists, radio or auto-queue.

It connects to any Subsonic-compatible server, keeps a local catalogue of your records, and can stream or download them.

---

## Features

**Browsing the collection**
- **Records** — flip through the crate one sleeve at a time (Flip) or scan it as a grid. One control: sort by artist, title or year. Sorting ignores a leading "The", "A" or "An" and leading punctuation. A bar under the sleeve jumps by letter or decade.
- **Pull** — pull a record from the crate. It never offers what you just played, and the line under it states a real fact about the record. Shake the phone for another.
- **Curate** — a short conversation: it asks for a decade, then a mood, then puts one record in front of you. Moods are guessed from genre for now; real mood tags are planned.
- **Artists** — flip through artist photos the same way. Tap one to see their records, oldest to newest. Artists without a photo get an initials tile. Offline, only artists with a downloaded record are listed.
- **Artist page** — tap an artist name on a record or Now Playing to open the same oldest-to-newest view.
- **Back of the sleeve** — tap a cover to turn it over: format, bit depth and sample rate, bitrate, size and where it is stored.
- **Fast covers** — covers are cached on the phone at one size and preloaded ahead of the flip.

**Listening**
- **Exclusive USB DAC output** — sends audio straight to a USB Audio Class 1 or 2 DAC, bypassing Android's mixer. 24-bit where the DAC offers it (a 16-bit file goes untouched to a DAC with only 16-bit modes), and the DAC's own clock sets the pace. Gapless between tracks of the same format.
- **Honest signal path** — the pill on Now Playing says Bit-perfect, Exclusive, or Android audio, and the sheet behind it shows each step (source, decoder, volume, output) and why. Settings shows the rates and bit depths your DAC actually reports.
- **Bit-perfect via Android (experimental)** — on Android 14+, for DACs exclusive mode cannot drive, asks Android for its own bit-perfect mixer route.
- **Pauses when the DAC is unplugged** instead of carrying on out of the speaker.
- **Persistent playback** — Media3 `MediaSessionService`; resumes after restart.
- **Scrobbling** — optional, via the Subsonic API.

**Streaming, downloads and offline**
- **Streaming quality** per network type (Wi-Fi / mobile): original or Opus.
- **Downloads** — always the original file, as a foreground service with a progress notification, a Downloads screen, and a warning before a large download on mobile data.
- **On this phone / offline mode** — when there is no real connection, the app shows only the records stored on the phone.
- **Scan library** (Settings) — asks the server to rescan its files, re-reads the library and refreshes cover art.

---

## Requirements

- Android 8.0 (API 26) or later
- A running Subsonic-compatible server:
  - [Navidrome](https://www.navidrome.org/) (recommended)
  - [Airsonic-Advanced](https://github.com/airsonic-advanced/airsonic-advanced)
  - [Subsonic](http://www.subsonic.org/) 6.0+
  - Any server that implements the Subsonic REST API v1.16.1

---

## Installation

1. Download the latest APK from the [Releases](https://github.com/cj88-commits/record-collection/releases) page.
2. On your Android device, enable **Install unknown apps** for your browser or file manager.
3. Open the APK and follow the on-screen prompts.
4. Launch Record Collection, enter your server URL, username, and password, then tap **Test connection**.

---

## Building from source

**Prerequisites**

- Android Studio Ladybug (2024.2) or later
- JDK 17
- Android SDK with API 35 platform installed

**Steps**

```bash
git clone https://github.com/cj88-commits/record-collection.git
cd record-collection
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

To produce a release build, create `keystore.properties` in the project root:

```properties
storeFile=/path/to/your.keystore
storePassword=your-store-password
keyAlias=your-key-alias
keyPassword=your-key-password
```

Then run:

```bash
./gradlew assembleRelease
```

---

## Compatibility

| Server | Status |
|--------|--------|
| Navidrome | Tested |
| Airsonic-Advanced | Should work |
| Subsonic | Should work |
| Jellyfin (Subsonic API) | Should work |

### Tested devices

| Phone | Android | DAC | Result |
|-------|---------|-----|--------|
| OPPO CPH2697 | 16 | Fosi Audio DS2 (USB Audio Class 2) | Exclusive, bit-perfect at 44.1 and 48 kHz, 16- and 24-bit. 96 kHz and above not yet tested. |
| OPPO CPH2697 | 16 | UGREEN USB-C to 3.5 mm DAC (USB Audio Class 1) | Exclusive output, 16- and 24-bit stereo. |
| OPPO CPH2697 | 16 | Fosi Audio DS2, Android bit-perfect route | Not available: this phone offers no bit-perfect mixer mode for USB. |

Other phones and DACs should work if the DAC follows the USB Audio Class standard, but have not been tried. Reports are welcome.

Connections over Tailscale (including self-signed certificates on private IP ranges) are supported.

---

## Known limitations

- **Exclusive mode needs a standard USB Audio DAC** (Class 1 or 2, stereo, 16- or 24-bit). Class 2 is tested on a Fosi DS2 up to 48 kHz; a DAC that is neither plays through Android, or through the experimental Android bit-perfect route on Android 14+, which many phones do not support.
- **Bit-perfect needs the phone volume at maximum** (or "Fixed at 100%"); below that the volume is applied in software and the pill says so.
- **Curate moods are provisional** — guessed from the genre tag (or the artist's other records), so only part of the library has one.
- **No podcasts, no playlists** — music only, and records are played whole.
- **Transcoding depends on the server** — format and bitrate options for streaming only work if your server supports transcoding.

---

## Screenshots

See [recordcollection.netlify.app](https://recordcollection.netlify.app) for screenshots.

---

## License

This project is licensed under the Apache License 2.0. See the [LICENSE](LICENSE) file for details.
