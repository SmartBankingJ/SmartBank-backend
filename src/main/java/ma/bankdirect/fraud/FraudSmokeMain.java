package ma.bankdirect.fraud;

import java.time.LocalDate;
import java.time.LocalDateTime;

public class FraudSmokeMain {
    public static void main(String[] args) {
        FraudDetector detector = new FraudDetector();

        FraudInputer normal = new FeatureBuilder()
            .amt(25).category("grocery_pos").gender("M")
            .transactionTime(LocalDateTime.of(2026, 12, 8, 14, 30))
            .lastTxTime(LocalDateTime.of(2026, 12, 7, 18, 0))
            .birthDate(LocalDate.of(1998, 5, 12)).cityPop(900000)
            .nPrevTx(50).avgPrevAmt(30)
            .userLat(31.63).userLon(-8.00)
            .merchLat(31.64).merchLon(-8.01)
            .build();

        FraudInputer suspect = new FeatureBuilder()
            .amt(1500).category("shopping_net").gender("M")
            .transactionTime(LocalDateTime.of(2026, 12, 8, 3, 10))
            .lastTxTime(LocalDateTime.of(2026, 12, 8, 3, 8))
            .birthDate(LocalDate.of(1998, 5, 12)).cityPop(900000)
            .nPrevTx(2).avgPrevAmt(30)
            .userLat(31.63).userLon(-8.00)
            .merchLat(48.85).merchLon(2.35)
            .build();

        FraudResult r1 = detector.predict(normal);
        FraudResult r2 = detector.predict(suspect);
        System.out.println("Normale  : score=" + r1.getScore() + " fraude=" + r1.getResult());
        System.out.println("Suspecte : score=" + r2.getScore() + " fraude=" + r2.getResult());
    }
}