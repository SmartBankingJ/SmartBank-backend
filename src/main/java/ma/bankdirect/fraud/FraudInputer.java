package ma.bankdirect.fraud;

import java.time.*;
import java.util.*;


public class FraudInputer {
    public static final List<String> CATEGORIES = List.of(
        "entertainment", "food_dining", "gas_transport", "grocery_net",
        "grocery_pos", "health_fitness", "home", "kids_pets", "misc_net",
        "misc_pos", "personal_care", "shopping_net", "shopping_pos", "travel");

    private final double amt;
    private final String category;
    private final LocalDateTime transactionTime;
    private final double merchLat, merchLon;
    private final String gender;            // "F" ou "M"
    private final LocalDate birthDate;
    private final int cityPop;
    private final double userLat, userLon;
    private final int nPrevTx;
    private final double avgPrevAmt;
    private final LocalDateTime lastTxTime;

    public double amtRatio;
    public double age;
    public double secSinceLast;
    public double distanceKm;

    public FraudInputer(FeatureBuilder b) {
        if (!CATEGORIES.contains(b.category())) {
            throw new IllegalArgumentException("Invalid category: " + b.category());
        }
        if (b.amt() < 0) {
            throw new IllegalArgumentException("Invalid amount: " + b.amt());
        }
        if (b.cityPop() < 0) {
            throw new IllegalArgumentException("Invalid city population: " + b.cityPop());
        }
        if (b.nPrevTx() < 0) {
            throw new IllegalArgumentException("Invalid number of previous transactions: " + b.nPrevTx());
        }
        Objects.requireNonNull(b.transactionTime(), "transactionTime");
        Objects.requireNonNull(b.birthDate(), "birthDate");
        if( !(b.gender().equals("F"))&&!(b.gender().equals("M")) ) {
            throw new IllegalArgumentException("Invalid gender: " + b.gender());
        }
        this.amt = b.amt();
        this.category = b.category();
        this.transactionTime = b.transactionTime();
        this.merchLat = b.merchLat();
        this.merchLon = b.merchLon();
        this.gender = b.gender();
        this.birthDate = b.birthDate();
        this.cityPop = b.cityPop();
        this.userLat = b.userLat();
        this.userLon = b.userLon();
        this.nPrevTx = b.nPrevTx();
        this.avgPrevAmt = b.avgPrevAmt();
        this.lastTxTime = b.lastTxTime();

        this.amtRatio = amtRatio();
        this.age = age();
        this.secSinceLast = secSinceLast();
        this.distanceKm = distanceKm();
    }

    public double getAmt() { return amt; }
    public String getCategory() { return category; }
    public String getGender() { return gender; }
    public int getCityPop() { return cityPop; }
    public int getNPrevTx() { return nPrevTx; }
    public LocalDateTime getTransactionTime() { return transactionTime; }
    public double getAmtRatio() { return amtRatio; }
    public double getAge() { return age; }
    public double getSecSinceLast() { return secSinceLast; }
    public double getDistanceKm() { return distanceKm; }


    // les features dérivées ajoutées pour ameliorer le modele de detection de fraude
    private double amtRatio() {
        return nPrevTx == 0 ? Double.NaN : amt / avgPrevAmt;
    }

    private double secSinceLast() {
        return lastTxTime == null ? Double.NaN
            : Duration.between(lastTxTime, transactionTime).getSeconds();
    }

    private double age() {
        return Duration.between(birthDate.atStartOfDay(), transactionTime).toDays() / 365.25;
    }
    private double distanceKm() {
        double r = 6371.0;
        double dLat = Math.toRadians(merchLat - userLat);
        double dLon = Math.toRadians(merchLon - userLon);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                 + Math.cos(Math.toRadians(userLat)) * Math.cos(Math.toRadians(merchLat))
                 * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }}
