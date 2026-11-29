package com.fr3ts0n.ecu.gui.androbd.fuel;

import org.junit.Test;
import static org.junit.Assert.*;

public class TripFuelTrackerTest {
    @Test public void separatesPetrolAndCngDistanceAndPetrolFuel() {
        TripFuelTracker t = new TripFuelTracker(); t.start();
        t.setFuelMode(FuelMode.PETROL);
        t.update(1000, 36, 6); t.update(2000, 36, 6); // 0.01 km, 0.00167 L
        t.setFuelMode(FuelMode.CNG);
        t.update(3000, 36, Double.NaN);
        t.update(4000, 36, Double.NaN);
        assertEquals(0.02, t.getTotalDistanceKm(), 1e-9);
        assertEquals(0.01, t.getPetrolDistanceKm(), 1e-9);
        assertEquals(0.01, t.getCngDistanceKm(), 1e-9);
        assertEquals(0.0016666667, t.getPetrolLitres(), 1e-8);
    }
    @Test public void ignoresLongDisconnectGap() {
        TripFuelTracker t = new TripFuelTracker(); t.start(); t.setFuelMode(FuelMode.PETROL);
        t.update(1000, 50, 5); t.update(20000, 50, 5);
        assertEquals(0, t.getTotalDistanceKm(), 0);
    }
    @Test public void cngEconomyUsesFullToFullRefills() {
        CngRefillRecord a = new CngRefillRecord(10000, 8, 600, true);
        CngRefillRecord b = new CngRefillRecord(10200, 8, 640, true);
        assertEquals(25, b.economySince(a), 0.0001);
        assertEquals(3.2, b.costPerKmSince(a), 0.0001);
    }
    @Test public void partialRefillDoesNotClaimAccurateEconomy() {
        CngRefillRecord a = new CngRefillRecord(10000, 8, 600, true);
        CngRefillRecord b = new CngRefillRecord(10100, 3, 240, false);
        assertTrue(Double.isNaN(b.economySince(a)));
    }
}
