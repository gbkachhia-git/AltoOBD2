/*
 * AltoOBD offline fuel-economy calculation helpers.
 * Derived values are only as accurate as the supplied ECU readings or manual records.
 */
package com.fr3ts0n.ecu.gui.androbd.fuel;

/** Pure calculation helpers for petrol (km/L) and CNG (km/kg) trip records. */
public final class FuelEconomyCalculator {
    private FuelEconomyCalculator() { }

    /** Petrol economy from a measured trip distance and fuel volume. */
    public static double petrolKmPerLitre(double distanceKm, double fuelLitres) {
        return ratio(distanceKm, fuelLitres);
    }

    /** CNG economy from a measured trip distance and gas mass. */
    public static double cngKmPerKg(double distanceKm, double fuelKg) {
        return ratio(distanceKm, fuelKg);
    }

    /** Fuel cost per kilometre, in the same currency as totalCost. */
    public static double costPerKm(double totalCost, double distanceKm) {
        return ratio(totalCost, distanceKm);
    }

    /**
     * Integrate OBD speed (km/h) over an elapsed interval to estimate distance (km).
     * Use short sampling intervals; this is an estimate, not odometer-grade distance.
     */
    public static double distanceFromSpeed(double speedKph, double elapsedSeconds) {
        if (!Double.isFinite(speedKph) || !Double.isFinite(elapsedSeconds)
                || speedKph < 0 || elapsedSeconds < 0) {
            throw new IllegalArgumentException("Speed and elapsed time must be finite and non-negative");
        }
        return speedKph * elapsedSeconds / 3600.0;
    }

    /**
     * Convert OBD PID 01 5E fuel rate (litres/hour) to consumed litres for an interval.
     * This PID is optional and must first be confirmed as supported by the ECU.
     */
    public static double litresFromFuelRate(double litresPerHour, double elapsedSeconds) {
        if (!Double.isFinite(litresPerHour) || !Double.isFinite(elapsedSeconds)
                || litresPerHour < 0 || elapsedSeconds < 0) {
            throw new IllegalArgumentException("Fuel rate and elapsed time must be finite and non-negative");
        }
        return litresPerHour * elapsedSeconds / 3600.0;
    }

    /** Average petrol consumption from an ECU fuel-rate integration. */
    public static double petrolEconomyFromFuelRate(double distanceKm, double litresPerHour,
                                                    double elapsedSeconds) {
        return petrolKmPerLitre(distanceKm, litresFromFuelRate(litresPerHour, elapsedSeconds));
    }

    private static double ratio(double numerator, double denominator) {
        if (!Double.isFinite(numerator) || !Double.isFinite(denominator)
                || numerator < 0 || denominator <= 0) {
            return Double.NaN;
        }
        return numerator / denominator;
    }
}
