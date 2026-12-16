# MegaOpen Companion

The board's app on the Android head unit (package `ua.megaopen.companion`): the
panel alerts out loud, the board's status and settings, what plays on the head unit for the panel,
the board's logs and updates (GitHub), and the 3D car with the car's data.
The board is reached on the head unit's USB only (MegaOpen 2.0: no WiFi or
Bluetooth in the board's main image, `docs/design/megaopen-2.0.md` §14).

Four sections: «Огляд» (the car and its block sets), «Машинка» (the car full
size), «Налаштування» and «Сервіс» (each a list of pages). One 3D scene moves
between them; the update runs in the app's scope, not the page's.

Design, layers, screens and configuration: `docs/design/companion-app.md`
(the structure in `companion-architecture.md`, the layouts in
`companion-mockups.md`); the link: `docs/design/usb-link.md`.

Build: JDK 17, Gradle 8.9 (no wrapper jar), an Android SDK with platform 34.

    gradle -p android testDebugUnitTest lintRelease assembleRelease

The «Діагностика» page (RenScan) is a web page the app hosts: its source is
`android/renscan/`, its build is kept in `app/src/main/assets/renscan/` and
Gradle only packs it. After changing the source: `cd android/renscan && npm ci
&& npm test && npm run assets` (`docs/design/renscan-in-companion.md` §2.3).

CI runs the same (`ci.yml` job `android`; `release.yml` signs with the release
key from the repo secrets and publishes `megaopen-companion-X.Y.Z.apk`). The
version is `MEGAOPEN_VERSION` from `src/Version.h`.

Signing: release.yml decodes `ANDROID_KEYSTORE_B64` (PKCS#12, alias `megaopen`,
password `ANDROID_KEYSTORE_PASS`) and checks the APK's certificate (SHA-256
`c6dd740b…f8c6ae`). Lose the key and every install needs an uninstall once; the
owner keeps a copy off GitHub.
