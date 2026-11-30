# AltoOBD four-parameter dashboard source

The dashboard implementation is in:

`androbd/src/main/java/com/fr3ts0n/ecu/gui/androbd/DashBoardActivity.java`

The dashboard entry point is wired from `MainActivity.setDataViewMode(DASHBOARD)` and uses the existing AndrOBD ELM/OBD process-variable list.

## Default tiles

1. Engine RPM — Mode 01 PID 0C.
2. Engine coolant temperature — Mode 01 PID 05.
3. Current petrol consumption — Mode 01 PID 5E (fuel rate, L/h) together with PID 0D (vehicle speed, km/h). At standstill it displays L/h; while moving it calculates km/L as speed / fuel-rate.
4. Trip-average petrol consumption — integrates supported PID 5E fuel rate and PID 0D speed samples while PETROL mode is explicitly selected.

## Fuel-mode safety

The dashboard starts in `UNKNOWN` fuel mode. Tap the fuel-mode button and select PETROL only while the car is actually running on petrol. Select CNG while running on CNG, or UNKNOWN if unsure. The generic ELM327 link does not reliably identify the Lovato EXR fuel mode, and the app does not infer petrol usage while CNG is active.

The fuel-rate PID 01 5E is optional. If the Alto ECU does not expose it, petrol consumption displays `Not supported`; the app does not silently substitute a fabricated or unlabelled estimate. This initial dashboard uses the direct ECU fuel-rate PID only; no MAF-derived fallback is presented as measured data.

## Additional gauges

`+ Add Gauge` lists additional numeric parameters present in the current OBD data list. It adds the selected parameter and requests its PID while the dashboard is open. Only ECU-supported parameters can appear.

## Important validation note

This source update has not been compiled or run on a device in this environment. The Gradle wrapper could not download Gradle because network/DNS access to `services.gradle.org` was unavailable, and no Android SDK was installed in the workspace. Build with JDK 17 and Android SDK Platform 37 using:

```bash
./gradlew :androbd:assembleDebug
```

Then test BLE connection, PID support, live updates, petrol/CNG mode switching, and trip calculations in the vehicle. Do not treat the APK as verified until those checks pass.
