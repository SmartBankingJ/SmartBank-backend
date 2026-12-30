package ma.bankdirect.fraud;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class FraudDetectorParityTest {

    private static FraudDetector detector;
    private static final float NAN = Float.NaN;

    @BeforeAll
    static void init() { detector = new FraudDetector(); }

    @AfterAll
    static void end() throws Exception { detector.close(); }

    @Test
    void ligneFraudeManquee() {      // position 1685 : faux négatif, sous le seuil
        float[] row = {24.84f, 0f, 23f, 2049f, 0.3952645135016379f, 67219f,
            50.76522929500342f, 22f, 6f, 80.64913963942968f,
            0,0,0,0,0,1,0,0,0,0,0,0,0,0};          // health_fitness
        assertEquals(0.034924924, detector.score(row), 1e-5);
    }

    @Test
    void ligneNormale() {            // position 0
        float[] row = {2.86f, 1f, 333497f, 1561f, 0.0406814608971524f, 91343f,
            52.257357973990416f, 12f, 6f, 24.56146172635633f,
            0,0,0,0,0,0,0,0,0,0,1,0,0,0};          // personal_care
        assertEquals(1.9788742e-05, detector.score(row), 1e-5);
    }

    @Test
    void premiereTransactionAvecNaN() {   // position 10036
        float[] row = {315.45f, 1f, 7728f, 0f, NAN, NAN,
            61.23750855578371f, 0f, 2f, 31.57552732370989f,
            0,0,0,0,1,0,0,0,0,0,0,0,0,0};          // grocery_pos
        assertEquals(0.99975437, detector.score(row), 1e-5);
    }
}