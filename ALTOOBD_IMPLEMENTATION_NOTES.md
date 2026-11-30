# AltoOBD – Offline Edition (implementation notes)

Base: uploaded AndrOBD source archive, retaining its upstream GPL-3.0-or-later notices.
Vehicle target: Maruti Suzuki Alto 800 (2015), aftermarket CNG, ELM327 BLE.

## Changes in this source patch

- Removed `INTERNET` and `ACCESS_NETWORK_STATE` from the app manifest.
- Disabled Android Auto Backup (`allowBackup=false`) so app-private trip/settings data is not automatically cloud-backed-up by Android.
- Renamed the app label to `AltoOBD` and updated its description.
- Added pure Java fuel calculation helpers for petrol km/L, CNG km/kg, cost/km, speed-integrated distance, and optional PID 01 5E fuel-rate integration, with unit tests.
- Kept Bluetooth/BLE permissions and legacy location permissions needed by BLE scanning on Android 6–11. Kept wake lock and foreground-service/notification permissions used for ongoing OBD operation.

## Important scope / limitations

This is an initial privacy and calculation foundation, not yet the completed custom dashboard or a verified APK. The current upstream app still contains the plugin framework and Wi-Fi-capable protocol/library code. The app manifest no longer grants Internet access, but a full offline assurance requires removing the plugin broadcast/integration path and Wi-Fi transports, inspecting the final merged manifest and dependency graph, then testing on-device. No analytics/ad SDKs were found in the app module's direct dependency list or source scan, but the missing plugin submodule prevents a complete dependency audit.

The uploaded ZIP omits the Git submodule contents at `plugin/`. `.gitmodules` points to `https://github.com/fr3ts0n/AndrOBD-libplugin.git`. This environment cannot resolve GitHub, so the exact submodule revision could not be fetched. The Android Gradle plugin also requires external Maven/Google artifacts, and no Android SDK/Gradle installation is available here. Therefore an APK cannot honestly be built or tested in this session.

## Fuel data policy

- Petrol: use PID `01 5E` only if the Alto ECU advertises/supports it; otherwise do not label a calculated value as measured ECU fuel consumption.
- Distance: integrate PID `01 0D` speed as an estimate, or use odometer/trip distance if available.
- Aftermarket CNG: generic ELM327 access normally does not expose the gas kit's injector/pressure/temperature/fuel-mass values. Until the exact CNG ECU/interface is confirmed, record CNG refills and fuel mode manually (full-to-full is preferred for km/kg).
- Never infer CNG use from petrol fuel-rate PID. Keep petrol and CNG figures separate.

## Next engineering steps

1. Restore the missing plugin submodule at the pinned commit and remove plugin manager/broadcast integrations from the app.
2. Remove Wi-Fi transport/UI while preserving Bluetooth Classic, BLE, and optional USB only if desired.
3. Implement local trip/refill database and petrol/CNG mode controls.
4. Add dashboard templates, reorder/resize, gauge styling, pages, and local profile import/export.
5. Build debug/release APK; inspect merged manifest and APK permissions; test BLE pairing, PID discovery, CSV export, offline operation, and Android 12+ permission flow on the actual phone.

## Added in this continuation

- Added `FuelMode` (PETROL/CNG/UNKNOWN) and `TripFuelTracker` to accumulate trip distance by manually selected fuel mode.
- Petrol trip-average km/L is calculated only from speed-integrated distance and supported PID 01 5E fuel-rate samples received while PETROL mode is selected.
- CNG distance is tracked separately, but CNG km/kg is only calculated from full-to-full refill records (`CngRefillRecord`); partial-fill intervals are not reported as accurate mileage.
- Long OBD sample gaps (>10 seconds) are discarded rather than integrating distance/fuel across a disconnect.
- Added JVM tests for mode-separated accumulation, disconnect gaps, full-to-full CNG economy, and partial-refill handling.

These are calculation/data-layer additions. They are not yet wired into a user-facing trip screen, persistent local database, or dashboard gauges. That integration remains a separate implementation step. No Lovato EXR live data is claimed because the user has no Lovato diagnostic cable/interface.


## Four-parameter dashboard continuation (2026-11-30)

- Replaced the old selection-only gauge screen with a dedicated four-tile dashboard: RPM (01 0C), coolant temperature (01 05), current petrol consumption (01 5E + 01 0D), and trip-average petrol consumption.
- Dashboard mode can be opened without preselecting list rows. It requests the relevant supported PIDs and offers an Add Gauge list for other numeric PIDs available from the ECU.
- Petrol calculations require the driver to explicitly select PETROL mode. The default is UNKNOWN to avoid counting Lovato CNG operation as petrol. The direct fuel-rate PID 01 5E is optional; unsupported data is shown as unsupported.
- See `ALTOOBD_DASHBOARD_README.md` for the behavior and limitations.
- This source revision has not been compiled or vehicle-tested: Gradle distribution download failed due unavailable network/DNS, and no Android SDK is installed in the build environment.
