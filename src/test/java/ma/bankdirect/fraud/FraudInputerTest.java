package ma.bankdirect.fraud;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class FraudInputerTest {

    private static final LocalDateTime TX = LocalDateTime.of(2020, 6, 21, 12, 14, 0);

    private FeatureBuilder base() {
        return new FeatureBuilder()
            .amt(50).category("home").gender("F")
            .transactionTime(TX).birthDate(LocalDate.of(1980, 1, 1)).cityPop(1000)
            .userLat(31.63).userLon(-8.0).merchLat(31.63).merchLon(-8.0);
    }

    @Test
    void ageEnJoursDivisesPar365_25() {
        int[] jours = {18542, 19087, 22367};
        double[] attendu = {50.76522929500342, 52.257357973990416, 61.23750855578371};
        for (int i = 0; i < jours.length; i++) {
            FraudInputer in = base().birthDate(TX.toLocalDate().minusDays(jours[i])).build();
            assertEquals(attendu[i], in.getAge(), 1e-9);
        }
    }

    @Test
    void premiereTransactionDonneNaN() {
        FraudInputer in = base().nPrevTx(0).build();
        assertTrue(Double.isNaN(in.getAmtRatio()));
        assertTrue(Double.isNaN(in.getSecSinceLast()));
    }

    @Test
    void ratioEtDelaiAvecHistorique() {
        FraudInputer in = base().nPrevTx(10).avgPrevAmt(25)
            .lastTxTime(LocalDateTime.of(2020, 6, 21, 10, 14, 0)).build();
        assertEquals(2.0, in.getAmtRatio(), 1e-12);
        assertEquals(7200.0, in.getSecSinceLast(), 1e-12);
    }

    @Test
    void distanceNulleSiMemePosition() {
        assertEquals(0.0, base().build().getDistanceKm(), 1e-9);
    }

    @Test
    void distanceHaversineConnue() {
        // 1 degré de longitude sur l'équateur = 6371 * pi / 180 km
        FraudInputer in = base().userLat(0.0).userLon(0.0).merchLat(0.0).merchLon(1.0).build();
        assertEquals(111.19492664455873, in.getDistanceKm(), 1e-6);
    }
}