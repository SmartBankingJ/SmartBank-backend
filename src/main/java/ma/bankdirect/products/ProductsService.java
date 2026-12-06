package ma.bankdirect.products;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import ma.bankdirect.auth.AuthFailure;

/** HTTP route behavior and input validation for authenticated Menu services. */
public final class ProductsService {
    private final ProductsRepository repository;
    public ProductsService(ProductsRepository repository) { this.repository = repository; }

    public Object handle(String method, String path, long customerId, JsonObject body) throws SQLException {
        String[] parts = path.split("/");
        if (parts.length == 3 && "GET".equals(method) && "cards".equals(parts[2]))
            return Map.of("cards", repository.cards(customerId));
        if (parts.length == 3 && "GET".equals(method) && "checkbooks".equals(parts[2]))
            return Map.of("requests", repository.checkbooks(customerId));
        if (parts.length == 3 && "POST".equals(method) && "checkbooks".equals(parts[2])) {
            long accountId = number(body, "accountId");
            String type = string(body, "chequeType");
            int count = integer(body, "chequeCount");
            if (!"Normal".equals(type) && !"Barré".equals(type)) throw invalid("Type de chéquier invalide.");
            if (count != 25 && count != 50) throw invalid("Choisissez 25 ou 50 chèques.");
            return repository.createCheckbook(customerId, accountId, type, count);
        }
        if (parts.length == 3 && "GET".equals(method) && "oppositions".equals(parts[2]))
            return Map.of("requests", repository.oppositions(customerId));
        if (parts.length == 3 && "GET".equals(method) && "recharge-cards".equals(parts[2]))
            return Map.of("cards", repository.prepaidAccounts(customerId));
        if (parts.length == 3 && "GET".equals(method) && "recharge-history".equals(parts[2]))
            return Map.of("recharges", repository.rechargeHistory(customerId));
        if (parts.length == 5 && "GET".equals(method) && "accounts".equals(parts[2]) && "rib".equals(parts[4])) {
            Map<String, Object> result = repository.accountDetails(customerId, pathId(parts[3]));
            if (result == null) throw new AuthFailure(404, "ACCOUNT_NOT_FOUND", "Ce compte est introuvable.");
            return result;
        }
        if (parts.length == 5 && "cards".equals(parts[2])) {
            long cardId = pathId(parts[3]);
            if ("PUT".equals(method) && "settings".equals(parts[4])) {
                JsonElement optionsElement = body.get("options");
                if (optionsElement == null || !optionsElement.isJsonObject()) throw invalid("Paramètres de carte invalides.");
                JsonObject optionsJson = optionsElement.getAsJsonObject();
                Map<String, Boolean> options = new LinkedHashMap<>();
                options.put("carte.bloquee", bool(body, "blocked"));
                for (String key : ProductsRepository.OPTION_KEYS) options.put(key, bool(optionsJson, key));
                if (optionsJson.size() != ProductsRepository.OPTION_KEYS.size()) throw invalid("Paramètres de carte incomplets.");
                repository.saveOptions(customerId, cardId, options);
                return Map.of("message", "Paramètres enregistrés.", "blocked", options.get("carte.bloquee"));
            }
            if ("PUT".equals(method) && "limits".equals(parts[4])) {
                JsonElement limitsElement = body.get("limits");
                if (limitsElement == null || !limitsElement.isJsonObject()) throw invalid("Plafonds invalides.");
                JsonObject limitsJson = limitsElement.getAsJsonObject();
                Map<String, Integer> limits = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> entry : ProductsRepository.LIMIT_MAXIMA.entrySet()) {
                    int amount = integer(limitsJson, entry.getKey());
                    if (amount < 0 || amount > entry.getValue()) throw invalid("Un plafond dépasse la limite autorisée.");
                    limits.put(entry.getKey(), amount);
                }
                if (limitsJson.size() != ProductsRepository.LIMIT_MAXIMA.size()) throw invalid("Plafonds incomplets.");
                repository.saveLimits(customerId, cardId, limits);
                return Map.of("message", "Plafonds enregistrés.");
            }
            if ("POST".equals(method) && "oppositions".equals(parts[4])) {
                String incident = string(body, "incidentType");
                if (!java.util.Set.of("Volée", "Perdue", "Endommagée", "Utilisation frauduleuse").contains(incident))
                    throw invalid("Motif d'incident invalide.");
                String dateText = string(body, "incidentDate");
                LocalDate date;
                try { date = LocalDate.parse(dateText); }
                catch (DateTimeParseException e) { throw invalid("Date d'incident invalide."); }
                if (date.isAfter(LocalDate.now())) throw invalid("La date d'incident ne peut pas être future.");
                String timeText = string(body, "incidentTime");
                try { LocalTime.parse(timeText); }
                catch (DateTimeParseException e) { throw invalid("Heure d'incident invalide."); }
                String city = optionalString(body, "city", "");
                String country = string(body, "country");
                if (city.length() > 100 || country.isBlank() || country.length() > 100) throw invalid("Ville ou pays invalide.");
                return repository.createOpposition(customerId, cardId, incident, bool(body, "secretLost"),
                        date, timeText, city, country);
            }
        }
        if ("GET".equals(method) && path.startsWith("/products/")) throw new AuthFailure(404, "NOT_FOUND", "Ressource Menu introuvable.");
        throw new AuthFailure(405, "METHOD_NOT_ALLOWED", "Méthode non autorisée pour cette ressource.");
    }

    private static long pathId(String value) {
        try { long id = Long.parseLong(value); if (id < 1) throw new NumberFormatException(); return id; }
        catch (NumberFormatException e) { throw invalid("Identifiant de ressource invalide."); }
    }
    private static long number(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        try { if (value == null || !value.isJsonPrimitive()) throw new NumberFormatException(); return value.getAsLong(); }
        catch (RuntimeException e) { throw invalid("Champ numérique invalide : " + key + "."); }
    }
    private static int integer(JsonObject object, String key) {
        long value = number(object, key);
        if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) throw invalid("Valeur numérique invalide : " + key + ".");
        return (int) value;
    }
    private static String string(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw invalid("Champ invalide : " + key + ".");
        return value.getAsString().trim();
    }
    private static String optionalString(JsonObject object, String key, String fallback) {
        JsonElement value = object == null ? null : object.get(key);
        return value == null || value.isJsonNull() ? fallback : string(object, key);
    }
    private static boolean bool(JsonObject object, String key) {
        JsonElement value = object == null ? null : object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) throw invalid("Champ booléen invalide : " + key + ".");
        return value.getAsBoolean();
    }
    private static AuthFailure invalid(String message) { return new AuthFailure(400, "INVALID_INPUT", message); }
}
