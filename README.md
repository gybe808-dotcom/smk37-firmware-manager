# SMK-37 Firmware Manager

An Android app that installs custom and official firmware on the **M-VAVE SMK-37 Elite / Pro**, the
**EROK MKE-P37**, the **Donner Starrykey-37 Play** and the **M-VAVE FM-1**, from your phone, over a USB cable.

No computer needed. That's the point: Windows and this keyboard don't always get along, but Android's
built-in MIDI support talks to it just fine.

<p align="center"><img src="docs/screenshot.png" width="300" alt="The app: the keyboard card, genkigenki's catalog of firmwares for the SMK-37 Elite, and the Install button"></p>

> Unofficial and experimental. Not affiliated with M-VAVE, genkigenki, Baud Girl or any firmware author.
> Installing firmware is at your own risk.

## What it does

- **genkigenki's catalog, built in.** Every firmware on [genkigenki's SMK37 site](https://genkigenki.github.io/smk37/)
  (Makkuro37, Vector37, Speak37, Snoop37, X0X, ChoralRoot, ORBIT and more), filtered for your model, with
  descriptions and source links. Packages are downloaded from his site when you install them and checked
  against the SHA-256 his site lists.
- **Your own files.** Import any `.fwsc` package, like M-VAVE's official firmware or
  [Baud Girl's SMK-37+VA](https://baudgirl.com/work/SMK-37+VA). Each file is checked when you import it: which
  keyboard it's for, official or custom, and whether its internal checksums agree.
- **Install**, with progress, through the keyboard's own update mode (the same method as genkigenki's web
  installer).
- **Resume** an update that was interrupted (for example, a cable that came loose).
- **Check keyboard** shows what firmware it runs, or whether it's stuck in update mode.
- **Backups.** Saves the keyboard's whole memory (firmware, patches, patterns, settings) from the phone, checked
  against the chip's own checksum, in M-Flasher's format. Restore it later with M-Flasher to get everything back
  exactly as it was.

## Get the app

1. Download the latest `.apk` from the [Releases](../../releases) page.
2. Open it on your phone. Android asks you to allow installs from that source: allow it, then tap **Install**.
   Play Protect may warn about an unknown app: choose **Install anyway** (it says that about anything not from
   the Play Store).

Needs Android 8.0 or newer with USB host support (nearly every phone), and a **USB-C OTG** cable or adapter.

## Using it

1. Connect the keyboard to the phone. Close other MIDI apps and any Chrome tab using the keyboard.
2. Tap **Check keyboard**. The dot turns green and shows the firmware, for example `SMK-37 Elite_016`.
3. Pick a firmware in **Catalog** or **My files**, and tap **Install**. Keep the cable connected and the app
   open until it says Done.

Tap a selected firmware again (or tap and hold) for its details. The **⋮** menu has Resume, the log, and
"Allow other update modes".

### Backups

**Backups → Back up keyboard.** The firmware can't read its own memory over MIDI, so the app sends it a small
helper (m-bootloader's stage, about 8 KB) through its update route. The keyboard restarts into it, the app
reads the whole 1 MB and checks it against the chip's own CRC-32, then sends the keyboard back to its firmware.
Your firmware, patches and settings stay as they are. With m-bootloader installed, it can also read from
m-bootloader's MIDI MODE (hold **SEQ PLAY** at power-on), even with no working firmware.

- Backups are kept in the app. Use **Details → Save a copy** to put one somewhere safe (Google Drive,
  Downloads): uninstalling the app deletes its backups.
- The `.bin` is the raw flash, as M-Flasher saves it. **To restore**, use M-Flasher
  ([on a computer](https://github.com/jvitkauskas/m-flasher), or
  [in Chrome](https://jvitkauskas.github.io/m-apps/flasher/web/)) → Restore a backup. The app doesn't restore
  (yet).
- A backup brings back *everything* as it was, firmware included. It can't move patches from one firmware to
  another: each firmware stores them its own way.
- It can't start on ChanceTheMaker's `SMK-37_9xx` firmware, whose updater only takes its own packages: use
  m-bootloader's MIDI mode or M-Flasher there.

### Baud Girl's SMK-37+VA

Her package is built in M-VAVE's own layout and brings its own update mode, so the app asks you to
**Allow and install** it. Two things to know:

- A first install of SMK-37+VA **erases the preset bank**. Her own web installer backs presets up first and puts
  them back afterwards. This app doesn't. After installing, open
  [her install page](https://baudgirl.com/work/SMK-37+VA/install) in Chrome on the phone: it finds SMK-37+VA
  with empty presets and offers **Install the factory presets** (or your backup file, if you have one).
- Her Device Manager page adds the 8-Bit and Virtual Analog preset packs.

### Getting back to stock

Import M-VAVE's official firmware for your model (for the Elite: `SMK-37 Elite` V016, from M-VAVE's download
page) under **My files**, and install it.

## Before you experiment: get a safety net

Strongly recommended, from Chrome on your phone, with
[M-Flasher for the web](https://jvitkauskas.github.io/m-apps/flasher/web/) by jvitkauskas:

1. **Save a full backup** of the keyboard's flash (presets included).
2. **Install m-bootloader.** Then holding **SEQ REC** at power-on gives download mode, and **SEQ PLAY** gives a
   recovery menu, even if no firmware starts.

M-Flasher's web version is a beta: read its notes first. With m-bootloader installed, M-VAVE's own updater may
stop with `FAILED -5` (nothing changes). M-Flasher can install the firmware instead.

## Safety rules

The app refuses before sending anything if:

- the file's checksums don't agree (damaged download)
- the package is for another device (FM-1 and SMK-37 firmware never mix; Elite / Pro / MKE-P37 builds are the
  same keyboard under different names, and are allowed)
- the keyboard runs M-VAVE firmware older than V016 (update with M-VAVE's updater first)
- the keyboard runs a firmware with its own updater (ChanceTheMaker's `SMK-37_9xx` builds)

If the keyboard switches to an update mode the app doesn't know, it stops **before writing** and names it in
the log. Writing to it needs "Allow other update modes", which turns itself off when the app closes.

**Limits:** installing doesn't back up presets by itself: make a backup first (Backups tab). Backups are
restored with M-Flasher.

## How it works

The keyboard speaks a SysEx protocol over USB-MIDI (M-UPGRADE compatible): the running firmware checks the
package and restarts into its update loader, which then asks for the firmware piece by piece and writes it.
The flashing code is a Java port of the installer used on genkigenki's site (from Felucca / SLOOP by Leo
Kuroshita, GPL-3.0), on Android's `android.media.midi`.

- `app/src/main/java/org/smk37/fwmanager/core/`: the protocol, the `.fwsc` format and the catalog, in plain
  Java with no Android code, so it can be tested on any computer.
- `app/src/main/java/org/smk37/fwmanager/`: the Android side (MIDI, storage, screens).

### Tests

Every push runs them on GitHub Actions. To run them yourself (JDK 17+):

```sh
git clone --depth 1 https://github.com/genkigenki/smk37 /tmp/smk37
mkdir -p /tmp/cls
javac -d /tmp/cls app/src/main/java/org/smk37/fwmanager/core/*.java \
  tests/CrossCheck.java tests/CatalogCheck.java tests/org/smk37/fwmanager/core/SimTest.java
java -cp /tmp/cls CatalogCheck /tmp/smk37                                 # every catalog package verified
java -cp /tmp/cls CrossCheck /tmp/smk37/firmware                          # compare with the JavaScript's output
java -cp /tmp/cls org.smk37.fwmanager.core.SimTest /tmp/smk37/firmware    # a simulated keyboard, 15 scenarios
java -cp /tmp/cls org.smk37.fwmanager.core.BackupSimTest app/src/main/assets/mboot   # backups, 14 checks
```

(Add `tests/org/smk37/fwmanager/core/BackupSimTest.java` to the `javac` line for the last one.)

`SimTest` takes an optional second argument, the path to Baud Girl's `SMK-37VA-102.fwsc`, for her scenarios.

### Building

Open the folder in Android Studio and use **Build → Generate App Bundles or APKs → Generate APKs**. No
libraries besides the Android framework. GitHub Actions also builds a debug APK on every push (under the run's
Artifacts).

### Releases (for the maintainer)

Releases are built and signed by GitHub Actions, always with the same key, so new versions install over old
ones. The key lives in the repository's secrets: `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`,
`SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`. To release, update `versionCode` / `versionName` in
`app/build.gradle`, then go to **Actions → Release → Run workflow**. A draft release with the signed APK
appears under Releases, tagged `v<versionName>`, ready to publish.

## Credits

- **Leo Kuroshita (@kurogedelic), Hügelton Instruments**: the Felucca / SLOOP installer this app's flashing code
  is ported from.
- **genkigenki**: the SMK-37 ports and the catalog the app reads.
- **Julius Vitkauskas (jvitkauskas)**: M-Flasher and m-bootloader, the safety net. The backup code is ported
  from M-Flasher for the web, and the backup helper in `app/src/main/assets/mboot` is m-bootloader's stage (MIT
  License, see the `LICENSE.txt` there).
- **Baud Girl (Madeline)**: SMK-37+VA.
- And every firmware author in the catalog: each firmware is theirs, under its own license.

## License

GPL-3.0-only (see [LICENSE](LICENSE)), because the protocol code is derived from a GPL-3.0 installer.
Firmware packages are not part of this repository: the app downloads them from their publishers.
