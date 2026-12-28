# PulKom Print

Mobile Printing Made Simple: print from an Android phone to a USB printer over an OTG cable. No Wi-Fi, no computer.

## What it does

- Prints PDF files and photos, and anything shared from another app.
- Several files in one job, 2 or 4 pages per sheet, printing on both sides by hand.
- Camera copy with page straightening, passport photos and ID cards at true size.
- Printing carries on in the background, and the app says when the printer needs paper or attention.
- Epson nozzle check and head cleaning. Scanning on the HP LaserJet M1005's glass.
- Updates itself from this repository's releases.

## Printers

| Printer | Language | Status |
| --- | --- | --- |
| Epson L3010 and other ESC/P-R inkjets | ESC/P-R | Printing confirmed on an L3010 |
| HP LaserJet M1005, M1120, M1319 | XQX (JBIG) | Output matches the reference driver byte for byte; not yet tried on a real printer |

The HP scanner protocol follows the one worked out by the SANE project's `hpljm1005` backend.

## Install

Download the newest `PulKom-Print.apk` from [Releases](../../releases/latest) and open it on the phone. After that the app offers new versions itself.

## Build

```
./gradlew :app:assembleDebug
```

A release build needs your own signing key in `signing/keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`); that folder is not in the repository.
