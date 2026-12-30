package ma.bankdirect.fraud;

public class FraudResult {
    private final boolean isFraud;
    private final double score;

    public FraudResult(boolean isFraud, double score) {
        this.isFraud = isFraud;
        this.score = score;
    }

    public boolean getResult() { return isFraud; }
    public double getScore() { return score; }
}
