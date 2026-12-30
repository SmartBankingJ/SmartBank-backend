package ma.bankdirect.fraud;

import java.time.LocalDate;
import java.time.LocalDateTime;

public class FeatureBuilder {
        private double amt, merchLat, merchLon, userLat, userLon, avgPrevAmt;
        private String category, gender;
        private LocalDateTime transactionTime, lastTxTime;
        private LocalDate birthDate;
        private int cityPop, nPrevTx;

        public double amt(){return amt;}
        public double merchLat(){return merchLat;}
        public double merchLon(){return merchLon;}
        public double userLat(){return userLat;}
        public double userLon(){return userLon;}
        public double avgPrevAmt(){return avgPrevAmt;}
        public String category(){return category;}
        public String gender(){return gender;}
        public LocalDateTime transactionTime(){return transactionTime;}
        public LocalDateTime lastTxTime(){return lastTxTime;}
        public LocalDate birthDate(){return birthDate;}
        public int cityPop(){return cityPop;}
        public int nPrevTx(){return nPrevTx;}

        public FeatureBuilder amt(double v) { this.amt = v; return this; }
        public FeatureBuilder category(String v) { this.category = v; return this; }
        public FeatureBuilder gender(String v) { this.gender = v; return this; }
        public FeatureBuilder transactionTime(LocalDateTime v) { this.transactionTime = v; return this; }
        public FeatureBuilder lastTxTime(LocalDateTime v) { this.lastTxTime = v; return this; }
        public FeatureBuilder birthDate(LocalDate v) { this.birthDate = v; return this; }
        public FeatureBuilder cityPop(int v) { this.cityPop = v; return this; }
        public FeatureBuilder nPrevTx(int v) { this.nPrevTx = v; return this; }
        public FeatureBuilder avgPrevAmt(double v) { this.avgPrevAmt = v; return this; }
        public FeatureBuilder merchLat(double v) { this.merchLat = v; return this; }
        public FeatureBuilder merchLon(double v) { this.merchLon = v; return this; }
        public FeatureBuilder userLat(double v) { this.userLat = v; return this; }
        public FeatureBuilder userLon(double v) { this.userLon = v; return this; }

        public FraudInputer build(){
            return new FraudInputer(this);
        }
}
