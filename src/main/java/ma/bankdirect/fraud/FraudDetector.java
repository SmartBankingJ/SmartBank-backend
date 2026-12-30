package ma.bankdirect.fraud;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class FraudDetector implements AutoCloseable {

    private static final String MODEL_PATH = "/ml/fraud_xgb.onnx";
    private static final String META_PATH = "/ml/fraud_meta.json";

    // Contenu de fraud_meta.json ; Gson ignore les champs qu'on ne déclare pas
    private static class Meta {
        List<String> features;
        double threshold;
        @SerializedName("gender_codes")
        Map<String, Integer> genderCodes;
        List<String> categories;
    }

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String inputName;
    private final Meta meta;

    // À créer UNE seule fois au démarrage du serveur, puis à réutiliser
    public FraudDetector() {
        try {
            this.meta = loadMeta();
            this.env = OrtEnvironment.getEnvironment();
            this.session = env.createSession(readResource(MODEL_PATH), new OrtSession.SessionOptions());
            this.inputName = session.getInputNames().iterator().next();
        } catch (IOException | OrtException e) {
            throw new IllegalStateException("Impossible de charger le modèle de fraude", e);
        }
    }

    public FraudResult predict(FraudInputer in) {
        double score = score(encode(in));
        return new FraudResult(score >= meta.threshold, score);
    }

    // Visible pour les tests : score à partir des 24 features déjà encodées
    double score(float[] row) {
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, new float[][] { row });
             OrtSession.Result out = session.run(Map.of(inputName, tensor))) {
            return fraudProbability(out);
        } catch (OrtException e) {
            throw new IllegalStateException("Échec de la prédiction", e);
        }
    }

    // Transforme FraudInputer en vecteur de 24 floats, dans l'ordre exact de meta.features
    private float[] encode(FraudInputer in) {
        if (!meta.categories.contains(in.getCategory()))
            throw new IllegalArgumentException("Catégorie inconnue : " + in.getCategory());
        Integer g = meta.genderCodes.get(in.getGender());
        if (g == null)
            throw new IllegalArgumentException("Genre inconnu : " + in.getGender());

        Map<String, Float> f = new HashMap<>();
        f.put("amt", (float) in.getAmt());
        f.put("gender", (float) g);
        f.put("city_pop", (float) in.getCityPop());
        f.put("n_prev_tx", (float) in.getNPrevTx());
        f.put("amt_ratio", (float) in.getAmtRatio());
        f.put("sec_since_last", (float) in.getSecSinceLast());
        f.put("age", (float) in.getAge());
        f.put("transaction_hour", (float) in.getTransactionTime().getHour());
        f.put("transaction_dayofweek", (float) (in.getTransactionTime().getDayOfWeek().getValue() - 1));
        f.put("distance", (float) in.getDistanceKm());
        for (String c : meta.categories)
            f.put("category_" + c, c.equals(in.getCategory()) ? 1f : 0f);

        float[] row = new float[meta.features.size()];
        for (int i = 0; i < row.length; i++) {
            Float v = f.get(meta.features.get(i));
            if (v == null)
                throw new IllegalStateException("Feature manquante : " + meta.features.get(i));
            row[i] = v;
        }
        return row;
    }

    // Sortie 0 = label, sortie 1 = probabilités (tableau [N,2] avec ton export)
    private double fraudProbability(OrtSession.Result out) throws OrtException {
        if (out.size() < 2)
            throw new IllegalStateException("Le modèle n'a pas de sortie de probabilités");
        Object probs = out.get(1).getValue();

        if (probs instanceof float[][]) {                 // ZipMap désactivé
            return ((float[][]) probs)[0][1];
        }
        if (probs instanceof List<?>) {                   // liste de dictionnaires {classe -> proba}
            Object first = ((List<?>) probs).get(0);
            if (first instanceof Map<?, ?>) {
                Object p = ((Map<?, ?>) first).get(1L);
                if (p == null) p = ((Map<?, ?>) first).get(1);
                if (p instanceof Number) return ((Number) p).doubleValue();
            }
        }
        throw new IllegalStateException("Format de sortie inattendu : " + probs.getClass());
    }

    private Meta loadMeta() throws IOException {
        try (InputStream is = FraudDetector.class.getResourceAsStream(META_PATH)) {
            if (is == null) throw new IOException("Ressource introuvable : " + META_PATH);
            try (Reader r = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                return new Gson().fromJson(r, Meta.class);
            }
        }
    }

    private byte[] readResource(String path) throws IOException {
        try (InputStream is = FraudDetector.class.getResourceAsStream(path)) {
            if (is == null) throw new IOException("Ressource introuvable : " + path);
            return is.readAllBytes();
        }
    }

    @Override
    public void close() throws OrtException {
        session.close();
    }
}