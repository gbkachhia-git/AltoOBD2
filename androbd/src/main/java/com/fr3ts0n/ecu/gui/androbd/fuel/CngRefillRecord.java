package com.fr3ts0n.ecu.gui.androbd.fuel;

/** Full-to-full CNG refill record used to calculate real-world km/kg. */
public final class CngRefillRecord {
    private final double odometerKm;
    private final double kilograms;
    private final double totalCost;
    private final boolean filledToFull;

    public CngRefillRecord(double odometerKm, double kilograms, double totalCost, boolean filledToFull) {
        if (!Double.isFinite(odometerKm) || odometerKm < 0 ||
                !Double.isFinite(kilograms) || kilograms <= 0 ||
                !Double.isFinite(totalCost) || totalCost < 0)
            throw new IllegalArgumentException("Invalid refill values");
        this.odometerKm = odometerKm;
        this.kilograms = kilograms;
        this.totalCost = totalCost;
        this.filledToFull = filledToFull;
    }

    public double getOdometerKm() { return odometerKm; }
    public double getKilograms() { return kilograms; }
    public double getTotalCost() { return totalCost; }
    public boolean isFilledToFull() { return filledToFull; }

    /** Returns NaN unless both this and the previous refill were full fills. */
    public double economySince(CngRefillRecord previous) {
        if (previous == null || !filledToFull || !previous.filledToFull) return Double.NaN;
        double distance = odometerKm - previous.odometerKm;
        if (distance <= 0) return Double.NaN;
        return FuelEconomyCalculator.cngKmPerKg(distance, kilograms);
    }

    public double costPerKmSince(CngRefillRecord previous) {
        if (previous == null || !filledToFull || !previous.filledToFull) return Double.NaN;
        double distance = odometerKm - previous.odometerKm;
        return FuelEconomyCalculator.costPerKm(totalCost, distance);
    }
}
