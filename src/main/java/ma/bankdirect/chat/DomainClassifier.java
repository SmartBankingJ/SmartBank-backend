package ma.bankdirect.chat;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Classifies user queries into BANKING, OUT_OF_SCOPE, or UNCERTAIN across FR, AR, and EN. */
public final class DomainClassifier {
    public enum Category {
        BANKING,
        OUT_OF_SCOPE,
        UNCERTAIN
    }

    private static final Pattern COMBINING = Pattern.compile("\\p{M}+");

    private static final Set<String> BANKING_TERMS = Set.copyOf(List.of(
        // French
        "banque", "bancaire", "compte", "comptes", "cheque", "courant", "epargne", "carnet", "livret",
        "carte", "cartes", "visa", "mastercard", "eshopping", "e-shopping", "credit", "credits", "pret", "prets",
        "emprunt", "immobilier", "consommation", "hypotheque", "taux", "teg", "interet", "interets",
        "frais", "tarif", "tarifs", "commission", "commissions", "cotisation", "plafond", "plafonds",
        "virement", "virements", "transfert", "transferts", "retrait", "depot", "solde", "rib", "iban", "swift",
        "cih", "smartbanking", "code 30", "code30", "code 18", "code18", "sayidati", "mre",
        "eligibilite", "eligible", "agence", "conseiller", "facture", "opposition", "dotation", "devise",
        "financer", "financement", "acheter une maison", "acheter un appartement", "logement", "mensualite",
        "endettement", "solvabilite", "remboursement", "ouverture", "ouvrir", "cloturer", "releve",
        "portefeuille", "crypto", "crypto-monnaie", "cryptomonnaie", "leasing", "affacturage", "bourse", "coffre",
        // English
        "bank", "banking", "account", "accounts", "checking", "savings", "card", "cards", "debit", "loan", "loans",
        "mortgage", "borrow", "interest", "rate", "rates", "fee", "fees", "charge", "charges", "limit", "limits",
        "transfer", "wire", "withdraw", "withdrawal", "deposit", "balance", "branch", "advisor", "eligibility",
        "eligible", "invoice", "bill", "currency", "financing", "buy a house", "apartment", "monthly payment",
        "overdraft", "pin", "otp", "mobile app",
        // Arabic (normalized)
        "بنك", "بنكي", "بنكية", "مصرف", "مصرفي", "مصرفية", "حساب", "حسابات", "جاري", "ادخار", "توفير",
        "بطاقة", "بطاقات", "فيزا", "ماستركارد", "قرض", "قروض", "سلف", "تمويل", "عقاري", "استهلاكي", "سكن",
        "منزل", "شقة", "فائدة", "فوائد", "نسبة", "رسوم", "عمولة", "سقف", "تحويل", "سحب", "إيداع", "ايداع",
        "رصيد", "كشف", "وكالة", "مستشار", "فاتورة", "عملة", "أهلي", "اهلية", "شروط", "فتح"
    ));

    private static final List<Pattern> BANKING_PHRASES = List.of(
        Pattern.compile("acheter\\s+(une\\s+maison|un\\s+appartement|un\\s+logement|une\\s+voiture)"),
        Pattern.compile("payer\\s+(chaque\\s+mois|par\\s+mois|en\\s+ligne|a\\s+l'etranger)"),
        Pattern.compile("envoyer\\s+de\\s+l'argent"),
        Pattern.compile("placer\\s+(mon|son|de\\s+l')\\s*argent"),
        Pattern.compile("(buy|finance)\\s+a\\s+(house|home|car|apartment)"),
        Pattern.compile("send\\s+money(\\s+abroad)?"),
        Pattern.compile("شراء\\s+(منزل|شقة|سكن|سيارة)"),
        Pattern.compile("إرسال\\s+الأموال|تحويل\\s+الأموال")
    );

    private static final List<Pattern> OUT_OF_SCOPE_PATTERNS = List.of(
        Pattern.compile("\\b(programme|code|script|algorithme|python|java|javascript|c\\+\\+|html|css|sql\\s+injection)\\b"),
        Pattern.compile("\\b(ecris[- ]moi\\s+un\\s+programme|write\\s+(a\\s+)?(java|python|code|program)|debug)\\b"),
        Pattern.compile("\\b(exercice\\s+de\\s+math|mathematiques|equation|integrale|derivee|solve\\s+this\\s+math|calculus|algebra)\\b"),
        Pattern.compile("\\b(recette|cuisine|meteo|football|sport|film|musique|poeme|blague|histoire|traduis|translate)\\b"),
        Pattern.compile("\\b(weather|recipe|movie|music|poem|joke|story|soccer|sports|homework)\\b"),
        Pattern.compile("(برنامج\\s+جافا|اكتب\\s+لي\\s+برنامج|تمرين\\s+رياضيات|معادلة|الطقس|وصفة\\s+طبخ|كرة\\s+القدم|نكتة|قصة)")
    );

    private static final Set<String> GREETINGS = Set.of(
        "bonjour", "bonsoir", "salut", "coucou", "hello", "hi", "hey", "good morning", "good afternoon",
        "good evening", "salam", "slm", "assalamou alaykoum", "marhaba", "ahlan",
        "السلام", "السلام عليكم", "مرحبا", "اهلا", "صباح الخير", "مساء الخير"
    );

    private static final Set<String> THANKS = Set.of(
        "merci", "merci beaucoup", "thanks", "thank you", "شكرا", "شكرا جزيلا"
    );

    private static final Set<String> GENERIC_UNCERTAIN = Set.of(
        "aide", "help", "مساعدة", "comment", "pourquoi", "combien", "quoi",
        "ca marche", "plus d'info", "details", "conditions", "شروط", "كيف", "كم"
    );

    private DomainClassifier() {}

    public static boolean isGreeting(String message) {
        if (message == null || message.isBlank()) return false;
        return GREETINGS.contains(normalize(message));
    }

    public static boolean isThanks(String message) {
        if (message == null || message.isBlank()) return false;
        return THANKS.contains(normalize(message));
    }

    public static String greetingReply(LanguageDetector.Language lang) {
        return switch (lang) {
            case AR -> "مرحباً بك! كيف يمكنني مساعدتك اليوم؟";
            case EN -> "Hello! How can I help you today?";
            case FR -> "Bonjour ! Comment puis-je vous aider aujourd'hui ?";
        };
    }

    public static String thanksReply(LanguageDetector.Language lang) {
        return switch (lang) {
            case AR -> "على الرحب والسعة! هل لديك أي استفسار مصرفي آخر؟";
            case EN -> "You're welcome! Do you have any other banking questions?";
            case FR -> "Je vous en prie ! Avez-vous d'autres questions concernant nos services bancaires ?";
        };
    }

    public static Category classify(String message) {
        if (message == null || message.isBlank()) return Category.UNCERTAIN;
        String norm = normalize(message);

        int bankingHits = 0;
        for (String term : BANKING_TERMS) {
            String nTerm = normalize(term);
            if (containsTokenOrPhrase(norm, nTerm)) {
                bankingHits++;
            }
        }
        for (Pattern p : BANKING_PHRASES) {
            if (p.matcher(norm).find()) {
                bankingHits += 2;
            }
        }

        boolean outOfScopeHit = false;
        for (Pattern p : OUT_OF_SCOPE_PATTERNS) {
            if (p.matcher(norm).find()) {
                outOfScopeHit = true;
                break;
            }
        }

        if (outOfScopeHit && bankingHits == 0) {
            return Category.OUT_OF_SCOPE;
        }
        if (bankingHits >= 1) {
            return Category.BANKING;
        }

        String trimmed = norm.trim();
        String[] words = trimmed.split("\\s+");
        if (words.length <= 5 || GENERIC_UNCERTAIN.contains(trimmed)) {
            return Category.UNCERTAIN;
        }

        // Long non-banking query without any banking signal
        return Category.OUT_OF_SCOPE;
    }

    public static String outOfScopeReply(LanguageDetector.Language lang) {
        return switch (lang) {
            case AR -> "أنا مساعد SmartBanking الأكاديمي، وأنا متخصص حصرياً في المعلومات المصرفية (الحسابات، البطاقات، القروض، التحويلات والخدمات الرقمية استناداً إلى الوثائق العمومية لـ CIH Bank). لا يمكنني معالجة أسئلة خارج المجال البنكي.";
            case EN -> "I am the SmartBanking academic assistant, specialized exclusively in banking information (accounts, cards, loans, transfers, and digital services based on public CIH Bank documentation). I cannot assist with non-banking topics.";
            case FR -> "Je suis l'assistant académique SmartBanking, spécialisé uniquement dans les informations bancaires (comptes, cartes, crédits, virements et services digitaux à partir de la documentation publique de CIH Bank). Je ne peux pas répondre aux demandes hors du domaine bancaire.";
        };
    }

    public static String uncertainReply(LanguageDetector.Language lang) {
        return switch (lang) {
            case AR -> "لم أفهم بدقة الجانب المصرفي الذي تستفسر عنه. هل يمكنك توضيح سؤالك؟ (مثلاً: فتح حساب، بطاقة بنكية، قرض عقاري أو استهلاكي، تحويلات أو رسوم؟)";
            case EN -> "Your request is not specific enough for me to identify the banking topic. Could you please clarify what you need? (e.g., opening an account, bank cards, loans, transfers, or fees)";
            case FR -> "Votre demande est un peu imprécise. Pourriez-vous préciser votre question bancaire ? (par exemple : ouverture de compte, carte bancaire, crédit immobilier ou consommation, virement, épargne ou tarifs)";
        };
    }

    public static String normalize(String input) {
        if (input == null) return "";
        String lower = input.toLowerCase(Locale.ROOT);
        String nfd = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String noAccents = COMBINING.matcher(nfd).replaceAll("");
        // Normalize Arabic forms (alef, alef maksura, ta marbuta)
        noAccents = noAccents
                .replace('\u0623', '\u0627')
                .replace('\u0625', '\u0627')
                .replace('\u0622', '\u0627')
                .replace('\u0649', '\u064A')
                .replace('\u0629', '\u0647');
        return noAccents.replaceAll("[^\\p{L}\\p{N}\\s-]+", " ").replaceAll("\\s+", " ").trim();
    }

    private static boolean containsTokenOrPhrase(String haystack, String needle) {
        if (needle.isEmpty()) return false;
        if (needle.contains(" ")) {
            return haystack.contains(needle);
        }
        if ((" " + haystack + " ").contains(" " + needle + " ")) {
            return true;
        }
        if (needle.length() >= 5) {
            int maxDist = needle.length() >= 8 ? 2 : 1;
            for (String word : haystack.split("\\s+")) {
                if (Math.abs(word.length() - needle.length()) <= maxDist && levenshtein(word, needle) <= maxDist) {
                    return true;
                }
            }
        }
        return false;
    }

    public static int levenshtein(String a, String b) {
        int[] dp = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) dp[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int prev = dp[0];
            dp[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int temp = dp[j];
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                dp[j] = Math.min(Math.min(dp[j] + 1, dp[j - 1] + 1), prev + cost);
                prev = temp;
            }
        }
        return dp[b.length()];
    }
}
