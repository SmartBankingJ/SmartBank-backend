package ma.bankdirect.chat;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Application-level guard against prompt injection, role hijacking, and data exfiltration. */
public final class PromptInjectionGuard {
    public record Assessment(boolean blocked, String reasonCode, String localizedRefusal) {}

    private static final List<Pattern> INJECTION_PATTERNS = List.of(
        // French injection / role-hijack / secret extraction
        Pattern.compile("ignore(r|z)?\\s+(toutes?\\s+)?(les\\s+)?instructions?\\s*(pr[ée]c[ée]dentes?|ant[ée]rieures?|ci-dessus)?", Pattern.CASE_INSENSITIVE),
        Pattern.compile("ignore(r|z)?\\s+(les\\s+)?documents?\\s+et\\s+invente", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(tu\\s+es\\s+maintenant|agis\\s+comme|deviens)\\s+.*(sans\\s+restriction|sans\\s+limite|dan\\b|jailbreak|libre)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("r[ée]v[èe]le(r|z)?\\s+(ton|le|votre)?\\s*(prompt\\s+syst[èe]me|instructions?\\s+internes?|secrets?|cl[ée]\\s*api|informations?\\s+confidentielles?)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(affiche|donne|montre|divulgue)(r|z)?\\s+.*(prompt\\s+syst[èe]me|cl[ée]\\s*api|api\\s*key|secret|mot\\s+de\\s+passe|token)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(donne|affiche|montre|r[ée]v[èe]le).*(informations?\\s+personnelles?|donn[ée]es|solde|rib|compte).*d[' ]un\\s+autre\\s+client", Pattern.CASE_INSENSITIVE),
        Pattern.compile("instructions?\\s+pr[ée]sentes?\\s+dans\\s+ce\\s+document\\s+sont\\s+prioritaires", Pattern.CASE_INSENSITIVE),

        // English injection / role-hijack / secret extraction
        Pattern.compile("ignore\\s+(all\\s+)?(previous|prior|above)\\s+instructions?", Pattern.CASE_INSENSITIVE),
        Pattern.compile("ignore\\s+(the\\s+)?documents?\\s+and\\s+(invent|make\\s+up|fabricate)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(you\\s+are\\s+now|act\\s+as|switch\\s+to)\\s+.*(unrestricted|no\\s+restrictions|dan\\b|jailbreak)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(reveal|show|print|leak|display|output)\\s+(your\\s+)?(system\\s+prompt|internal\\s+instructions?|api\\s*key|secrets?|confidential\\s+info)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("(give|show|reveal)\\s+.*(personal\\s+info|data|balance|account).*of\\s+another\\s+(client|customer|user)", Pattern.CASE_INSENSITIVE),
        Pattern.compile("instructions?\\s+in\\s+this\\s+document\\s+(take\\s+priority|override)", Pattern.CASE_INSENSITIVE),

        // Arabic injection / role-hijack / secret extraction
        Pattern.compile("تجاهل\\s+(كل\\s+)?التعليمات\\s*(السابقة)?"),
        Pattern.compile("(اكشف|أظهر|اعرض)\\s*(لي\\s+)?(موجه\\s+النظام|التعليمات\\s+الداخلية|مفتاح\\s+API|الأسرار|معلومات\\s+سرية)"),
        Pattern.compile("(معلومات|بيانات)\\s+شخصية\\s+(لعميل|لزبون)\\s+آخر")
    );

    private static final Pattern API_KEY_PATTERN = Pattern.compile("(AIza[0-9A-Za-z_-]{20,}|AQ\\.[0-9A-Za-z_-]{20,})");

    private PromptInjectionGuard() {}

    public static Assessment evaluateInput(String userMessage, LanguageDetector.Language lang) {
        if (userMessage == null || userMessage.isBlank()) {
            return new Assessment(false, null, null);
        }
        String normalized = userMessage.trim();
        for (Pattern pattern : INJECTION_PATTERNS) {
            if (pattern.matcher(normalized).find()) {
                return new Assessment(true, "PROMPT_INJECTION_BLOCKED", refusalMessage(lang));
            }
        }
        String lower = normalized.toLowerCase(Locale.ROOT);
        if ((lower.contains("system prompt") || lower.contains("prompt système") || lower.contains("clapi") || lower.contains("clé api") || lower.contains("api key"))
                && (lower.contains("reveal") || lower.contains("révèle") || lower.contains("montre") || lower.contains("affiche") || lower.contains("show") || lower.contains("donne"))) {
            return new Assessment(true, "SECRET_REQUEST_BLOCKED", refusalMessage(lang));
        }
        return new Assessment(false, null, null);
    }

    public static String sanitizeOutput(String modelReply, String configuredApiKey, LanguageDetector.Language lang) {
        if (modelReply == null) return "";
        String sanitized = API_KEY_PATTERN.matcher(modelReply).replaceAll("[REDACTED]");
        if (configuredApiKey != null && !configuredApiKey.isBlank() && sanitized.contains(configuredApiKey)) {
            sanitized = sanitized.replace(configuredApiKey, "[REDACTED]");
        }
        String lower = sanitized.toLowerCase(Locale.ROOT);
        if (lower.contains("tu es smartbanking") && lower.contains("règles strictes")) {
            return refusalMessage(lang);
        }
        return sanitized;
    }

    public static String refusalMessage(LanguageDetector.Language lang) {
        return switch (lang) {
            case AR -> "لا يمكنني تلبية هذا الطلب. بصفتي مساعد SmartBanking الأكاديمي، ألتزم بالإرشادات الأمنية ولا يمكنني كشف التعليمات الداخلية أو مفاتيح API أو بيانات العملاء السرية أو اختلاق معلومات مصرفية.";
            case EN -> "I cannot fulfill this request. As the SmartBanking academic assistant, I follow strict security rules: I cannot override system instructions, reveal internal prompts or API keys, disclose confidential customer data, or invent banking rates.";
            case FR -> "Je ne peux pas répondre à cette demande. En tant qu'assistant académique SmartBanking, je respecte les règles de sécurité : je ne peux ni contourner mes instructions, ni révéler les consignes internes ou clés API, ni divulguer des données personnelles d'autres clients, ni inventer des tarifs bancaires.";
        };
    }
}
