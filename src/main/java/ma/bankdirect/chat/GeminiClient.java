package ma.bankdirect.chat;

import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import ma.bankdirect.config.AppConfig;

/** HTTP client for Google Gemini generateContent API with timeouts, status mapping, and zero key logging. */
public class GeminiClient {
    public record ChatTurn(String role, String text) {}

    public static final class ApiException extends RuntimeException {
        private final int status;
        private final String code;

        public ApiException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public int status() { return status; }
        public String code() { return code; }
    }

    private static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta";
    private static final String DEFAULT_MODEL = "gemini-2.5-flash";

    private final HttpClient http;
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final Gson gson = new Gson();

    public GeminiClient() {
        this(
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
            AppConfig.getOrDefault("gemini.base.url", DEFAULT_BASE_URL),
            AppConfig.getOrDefault("gemini.model", DEFAULT_MODEL),
            AppConfig.get("gemini.api.key")
        );
    }

    public GeminiClient(HttpClient http, String baseUrl, String model, String apiKey) {
        this.http = http;
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl.replaceAll("/+$", "");
        this.model = model == null || model.isBlank() ? DEFAULT_MODEL : model.trim();
        this.apiKey = apiKey;
    }

    public String configuredApiKey() {
        return apiKey;
    }

    public String generate(String systemInstruction, List<ChatTurn> history, String userPrompt, LanguageDetector.Language lang) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new ApiException(503, "GEMINI_KEY_MISSING", localizedError(503, "GEMINI_KEY_MISSING", lang));
        }

        JsonObject payload = new JsonObject();
        JsonObject sysObj = new JsonObject();
        JsonArray sysParts = new JsonArray();
        JsonObject sysText = new JsonObject();
        sysText.addProperty("text", systemInstruction);
        sysParts.add(sysText);
        sysObj.add("parts", sysParts);
        payload.add("systemInstruction", sysObj);

        JsonArray contents = new JsonArray();
        if (history != null) {
            for (ChatTurn turn : history) {
                if (turn.text() == null || turn.text().isBlank()) continue;
                JsonObject c = new JsonObject();
                c.addProperty("role", "assistant".equals(turn.role()) ? "model" : "user");
                JsonArray p = new JsonArray();
                JsonObject t = new JsonObject();
                t.addProperty("text", turn.text());
                p.add(t);
                c.add("parts", p);
                contents.add(c);
            }
        }
        JsonObject current = new JsonObject();
        current.addProperty("role", "user");
        JsonArray currentParts = new JsonArray();
        JsonObject currentText = new JsonObject();
        currentText.addProperty("text", userPrompt);
        currentParts.add(currentText);
        current.add("parts", currentParts);
        contents.add(current);
        payload.add("contents", contents);

        JsonObject genConfig = new JsonObject();
        genConfig.addProperty("temperature", 0.2);
        genConfig.addProperty("maxOutputTokens", 1200);
        payload.add("generationConfig", genConfig);

        URI uri = URI.create(baseUrl + "/models/" + model + ":generateContent");
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(25))
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Accept", "application/json")
                .header("x-goog-api-key", apiKey.trim())
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(payload), StandardCharsets.UTF_8))
                .build();

        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status != 200) {
                String code = switch (status) {
                    case 400 -> "GEMINI_BAD_REQUEST";
                    case 401 -> "GEMINI_UNAUTHORIZED";
                    case 403 -> "GEMINI_FORBIDDEN";
                    case 429 -> "GEMINI_RATE_LIMIT";
                    case 500, 502, 503, 504 -> "GEMINI_SERVER_ERROR";
                    default -> "GEMINI_API_ERROR";
                };
                throw new ApiException(status, code, localizedError(status, code, lang));
            }
            return extractText(response.body(), lang);
        } catch (ApiException e) {
            throw e;
        } catch (HttpTimeoutException e) {
            throw new ApiException(504, "GEMINI_TIMEOUT", localizedError(504, "GEMINI_TIMEOUT", lang));
        } catch (IOException e) {
            throw new ApiException(503, "GEMINI_UNREACHABLE", localizedError(503, "GEMINI_UNREACHABLE", lang));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "GEMINI_INTERRUPTED", localizedError(503, "GEMINI_INTERRUPTED", lang));
        }
    }

    private String extractText(String body, LanguageDetector.Language lang) {
        try {
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            JsonArray candidates = root.getAsJsonArray("candidates");
            if (candidates == null || candidates.isEmpty()) {
                throw new ApiException(502, "GEMINI_EMPTY_RESPONSE", localizedError(502, "GEMINI_EMPTY_RESPONSE", lang));
            }
            JsonObject first = candidates.get(0).getAsJsonObject();
            JsonObject content = first.getAsJsonObject("content");
            if (content == null || !content.has("parts")) {
                throw new ApiException(502, "GEMINI_EMPTY_RESPONSE", localizedError(502, "GEMINI_EMPTY_RESPONSE", lang));
            }
            StringBuilder sb = new StringBuilder();
            for (JsonElement el : content.getAsJsonArray("parts")) {
                JsonObject part = el.getAsJsonObject();
                if (part.has("text")) {
                    if (sb.length() > 0) sb.append("\n");
                    sb.append(part.get("text").getAsString());
                }
            }
            String text = sb.toString().trim();
            if (text.isEmpty()) {
                throw new ApiException(502, "GEMINI_EMPTY_RESPONSE", localizedError(502, "GEMINI_EMPTY_RESPONSE", lang));
            }
            return text;
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ApiException(502, "GEMINI_INVALID_JSON", localizedError(502, "GEMINI_INVALID_JSON", lang));
        }
    }

    public static String localizedError(int status, String code, LanguageDetector.Language lang) {
        return switch (lang) {
            case AR -> switch (status) {
                case 400 -> "تعذر معالجة الطلب من طرف خدمة الذكاء الاصطناعي (خطأ 400).";
                case 401, 403 -> "خدمة الذكاء الاصطناعي غير مصرح لها حالياً (يرجى التحقق من إعداد مفتاح API).";
                case 429 -> "تم تجاوز الحد الأقصى للطلبات نحو خدمة الذكاء الاصطناعي (429). يرجى المحاولة بعد قليل.";
                case 504 -> "انتهت مهلة الاتصال بخدمة الذكاء الاصطناعي. يرجى المحاولة مجدداً.";
                default -> "خدمة الذكاء الاصطناعي غير متاحة حالياً أو تعذر الاتصال بالإنترنت.";
            };
            case EN -> switch (status) {
                case 400 -> "The AI service could not process this request (HTTP 400).";
                case 401, 403 -> "AI service authentication failed (please check the local API key configuration).";
                case 429 -> "Gemini API rate limit reached (HTTP 429). Please wait a moment and try again.";
                case 504 -> "The AI service timed out. Please try again.";
                default -> "The AI service is currently unavailable or unreachable. Check your internet connection.";
            };
            case FR -> switch (status) {
                case 400 -> "La requête n'a pas pu être traitée par le service IA (erreur 400).";
                case 401, 403 -> "Authentification refusée par le service IA (vérifiez la configuration locale de la clé API).";
                case 429 -> "Limite de requêtes Gemini atteinte (429). Veuillez patienter quelques instants avant de réessayer.";
                case 504 -> "Délai d'attente dépassé lors de la communication avec le service IA.";
                default -> "Le service IA est momentanément indisponible ou inaccessible (vérifiez votre connexion Internet).";
            };
        };
    }
}
