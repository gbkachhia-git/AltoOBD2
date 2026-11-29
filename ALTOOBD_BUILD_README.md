# AltoOBD – Offline Edition

This source tree combines the uploaded AndrOBD application source with the supplied `AndrOBD-libplugin` module.

## App identity
- Display name: AltoOBD
- Application ID: `com.gaurang.altoobd` (separate install from original AndrOBD)
- Version: 1.0.0
- Minimum Android: API 23
- Target/compile SDK: API 37 (as configured by the supplied project)

## Build a debug APK
Use JDK 17 or newer and install Android SDK Platform 37 + Build Tools via Android Studio. From this directory run:

```bash
./gradlew :androbd:assembleDebug
```

APK output (if build succeeds): `androbd/build/outputs/apk/debug/androbd-debug.apk`.

## Included plugin
The supplied `AndrOBD-libplugin-master.zip` has been unpacked into `plugin/`, which is the project module included by `settings.gradle` and consumed by `androbd`.

## Scope and known limitations
- This is an integrated source project, not a verified APK. A build and Android-device test are still required.
- No Lovato EXR live-data support is claimed: a dedicated compatible Lovato diagnostic interface is not available.
- CNG km/kg must be derived from full-to-full refill records; generic ELM327 data is not a reliable source of CNG mass consumption.
- The fuel-mode/trip calculation helpers in the project are not yet a complete persistent trip/refill user interface.
- Existing upstream Wi-Fi-capable source paths may remain in the codebase. The app manifest omits INTERNET permission, but this is not a claim that all Wi-Fi/plugin code has been removed.

Upstream licensing and notices are retained. Review `LICENSE` before redistribution.
