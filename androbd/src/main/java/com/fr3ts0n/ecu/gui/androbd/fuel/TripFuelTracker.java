package com.fr3ts0n.ecu.gui.androbd.fuel;

/**
 * In-memory trip accumulator. Call update() with consecutive OBD samples.
 * Petrol litres are accumulated only when the driver has selected PETROL and
 * a valid ECU fuel-rate sample is available. CNG consumption is deliberately
 * not inferred from generic OBD data; use full-to-full refill records instead.
 */
public final class TripFuelTracker {
    private FuelMode mode = FuelMode.UNKNOWN;
    private double petrolDistanceKm;
    private double cngDistanceKm;
    private double unknownDistanceKm;
    private double petrolLitres;
    private double totalDistanceKm;
    private long lastSampleMillis = -1;
    private boolean active;

    public void start() {
        petrolDistanceKm = cngDistanceKm = unknownDistanceKm = petrolLitres = totalDistanceKm = 0;
        lastSampleMillis = -1;
        mode = FuelMode.UNKNOWN;
        active = true;
    }

    public void stop() { active = false; lastSampleMillis = -1; }

    public void setFuelMode(FuelMode fuelMode) {
        if (fuelMode == null) throw new IllegalArgumentException("Fuel mode is required");
        mode = fuelMode;
    }

    /**
     * Add one OBD sample. speedKph is required; fuelRateLph may be NaN when
     * PID 01 5E is unsupported. Intervals over 10 seconds are discarded to
     * avoid integrating across disconnects or app pauses.
     */
    public void update(long timestampMillis, double speedKph, double fuelRateLph) {
        if (!active) return;
        if (timestampMillis < 0 || !Double.isFinite(speedKph) || speedKph < 0)
            throw new IllegalArgumentException("Invalid timestamp or speed");
        if (lastSampleMillis >= 0) {
            long elapsed = timestampMillis - lastSampleMillis;
            if (elapsed > 0 && elapsed <= 10_000) {
                double seconds = elapsed / 1000.0;
                double distance = FuelEconomyCalculator.distanceFromSpeed(speedKph, seconds);
                totalDistanceKm += distance;
                switch (mode) {
                    case PETROL:
                        petrolDistanceKm += distance;
                        if (Double.isFinite(fuelRateLph) && fuelRateLph >= 0)
                            petrolLitres += FuelEconomyCalculator.litresFromFuelRate(fuelRateLph, seconds);
                        break;
                    case CNG: cngDistanceKm += distance; break;
                    default: unknownDistanceKm += distance; break;
                }
            }
        }
        lastSampleMillis = timestampMillis;
    }

    public double getTotalDistanceKm() { return totalDistanceKm; }
    public double getPetrolDistanceKm() { return petrolDistanceKm; }
    public double getCngDistanceKm() { return cngDistanceKm; }
    public double getUnknownDistanceKm() { return unknownDistanceKm; }
    public double getPetrolLitres() { return petrolLitres; }
    /** Returns NaN if ECU fuel-rate data was unavailable or no petrol was consumed. */
    public double getPetrolTripAverageKmPerLitre() {
        return FuelEconomyCalculator.petrolKmPerLitre(petrolDistanceKm, petrolLitres);
    }
    /** CNG km/kg is refill-based; never fabricate it from generic ELM327 readings. */
    public double getCngTripAverageKmPerKg(double kgConsumedForThisTrip) {
        return FuelEconomyCalculator.cngKmPerKg(cngDistanceKm, kgConsumedForThisTrip);
    }
}
