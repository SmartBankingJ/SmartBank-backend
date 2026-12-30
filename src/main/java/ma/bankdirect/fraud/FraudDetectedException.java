package ma.bankdirect.fraud;

public class FraudDetectedException extends RuntimeException {
    private final FraudResult result;

    public FraudDetectedException(FraudResult result) {
        super("Transaction bloquée : fraude suspectée");
        this.result = result;
    }
    public FraudResult getResult() { return result; }
}