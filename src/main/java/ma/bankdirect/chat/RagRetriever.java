package ma.bankdirect.chat;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Loads and retrieves public CIH Bank documentary chunks for RAG grounding. */
public final class RagRetriever {
    public record DocumentChunk(String id, String title, String url, String category, List<String> keywords, String content) {}
    public record Reference(String id, String title, String url) {}
    public record RetrievalResult(List<DocumentChunk> chunks, List<Reference> references, boolean hasConflictingInfo) {}

    private static final Map<String, List<String>> SYNONYM_GROUPS = Map.ofEntries(
        Map.entry("compte", List.of("account", "checking", "cheque", "courant", "حساب", "جاري", "فتح")),
        Map.entry("account", List.of("compte", "checking", "cheque", "courant", "حساب")),
        Map.entry("حساب", List.of("compte", "account", "جاري", "فتح")),
        Map.entry("carte", List.of("card", "visa", "mastercard", "eshopping", "بطاقة", "فيزا", "سحب", "أداء")),
        Map.entry("card", List.of("carte", "visa", "mastercard", "بطاقة")),
        Map.entry("بطاقه", List.of("carte", "card", "visa", "mastercard")),
        Map.entry("credit", List.of("pret", "loan", "mortgage", "immobilier", "consommation", "قرض", "سلف", "تمويل")),
        Map.entry("loan", List.of("credit", "pret", "mortgage", "قرض", "تمويل")),
        Map.entry("قرض", List.of("credit", "pret", "loan", "immobilier", "consommation", "تمويل")),
        Map.entry("epargne", List.of("savings", "carnet", "livret", "interet", "ادخار", "توفير")),
        Map.entry("savings", List.of("epargne", "carnet", "ادخار", "توفير")),
        Map.entry("ادخار", List.of("epargne", "savings", "carnet")),
        Map.entry("virement", List.of("transfer", "wire", "swift", "iban", "تحويل")),
        Map.entry("transfer", List.of("virement", "wire", "swift", "تحويل")),
        Map.entry("تحويل", List.of("virement", "transfer", "wire", "swift")),
        Map.entry("frais", List.of("tarif", "tarifs", "commission", "fee", "fees", "cotisation", "رسوم", "عمولة")),
        Map.entry("fees", List.of("frais", "tarif", "tarifs", "commission", "رسوم")),
        Map.entry("taux", List.of("rate", "rates", "interet", "teg", "نسبة", "فائدة")),
        Map.entry("rate", List.of("taux", "interet", "teg", "فائدة")),
        Map.entry("plafond", List.of("limit", "limits", "dotation", "سقف")),
        Map.entry("limit", List.of("plafond", "dotation", "سقف"))
    );

    private final List<DocumentChunk> corpus;

    public RagRetriever() {
        this(loadDefaultCorpus());
    }

    public RagRetriever(List<DocumentChunk> corpus) {
        this.corpus = corpus == null ? List.of() : List.copyOf(corpus);
    }

    public static List<DocumentChunk> loadDefaultCorpus() {
        try (InputStream in = RagRetriever.class.getResourceAsStream("/rag/cih_bank_knowledge.json")) {
            if (in == null) return List.of();
            Type listType = new TypeToken<List<DocumentChunk>>() {}.getType();
            List<DocumentChunk> loaded = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), listType);
            return loaded == null ? List.of() : loaded;
        } catch (Exception e) {
            return List.of();
        }
    }

    public RetrievalResult retrieve(String query, int maxChunks) {
        if (query == null || query.isBlank() || corpus.isEmpty()) {
            return new RetrievalResult(List.of(), List.of(), false);
        }
        Set<String> queryTokens = expandTokens(DomainClassifier.normalize(query));
        record Scored(DocumentChunk chunk, double score) {}
        List<Scored> scored = new ArrayList<>();

        for (DocumentChunk doc : corpus) {
            double score = scoreDocument(doc, queryTokens);
            if (score >= 2.5) {
                scored.add(new Scored(doc, score));
            }
        }
        scored.sort((a, b) -> Double.compare(b.score(), a.score()));

        List<DocumentChunk> topChunks = new ArrayList<>();
        List<Reference> refs = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (int i = 0; i < Math.min(maxChunks, scored.size()); i++) {
            DocumentChunk c = scored.get(i).chunk();
            topChunks.add(c);
            if (seenIds.add(c.id())) {
                refs.add(new Reference(c.id(), c.title(), c.url()));
            }
        }
        return new RetrievalResult(List.copyOf(topChunks), List.copyOf(refs), false);
    }

    private double scoreDocument(DocumentChunk doc, Set<String> queryTokens) {
        String normTitle = DomainClassifier.normalize(doc.title());
        String normContent = DomainClassifier.normalize(doc.content());
        Set<String> keywordSet = new HashSet<>();
        if (doc.keywords() != null) {
            for (String kw : doc.keywords()) {
                keywordSet.add(DomainClassifier.normalize(kw));
            }
        }
        double score = 0.0;
        String[] contentWords = normContent.split("\\s+");
        String[] titleWords = normTitle.split("\\s+");
        for (String tok : queryTokens) {
            if (tok.length() < 2) continue;
            if (keywordSet.contains(tok) || fuzzyContains(keywordSet, tok)) score += 3.0;
            if ((" " + normTitle + " ").contains(" " + tok + " ") || fuzzyArrayContains(titleWords, tok)) score += 2.5;
            if ((" " + normContent + " ").contains(" " + tok + " ") || fuzzyArrayContains(contentWords, tok)) score += 1.0;
        }
        return score;
    }

    private static boolean fuzzyContains(Set<String> candidates, String token) {
        if (token.length() < 5) return false;
        int maxDist = token.length() >= 8 ? 2 : 1;
        for (String c : candidates) {
            if (Math.abs(c.length() - token.length()) <= maxDist && DomainClassifier.levenshtein(c, token) <= maxDist) {
                return true;
            }
        }
        return false;
    }

    private static boolean fuzzyArrayContains(String[] words, String token) {
        if (token.length() < 5) return false;
        int maxDist = token.length() >= 8 ? 2 : 1;
        for (String w : words) {
            if (Math.abs(w.length() - token.length()) <= maxDist && DomainClassifier.levenshtein(w, token) <= maxDist) {
                return true;
            }
        }
        return false;
    }

    private static final Set<String> STOPWORDS = Set.of(
        "un", "une", "des", "du", "de", "la", "le", "les", "et", "ou", "en", "au", "aux", "pour",
        "par", "sur", "dans", "avec", "sans", "est", "sont", "quel", "quelle", "quels", "quelles",
        "comment", "combien", "je", "tu", "il", "elle", "nous", "vous", "ils", "mon", "ma", "mes",
        "votre", "proposez-vous", "proposez", "avez-vous", "peut-on", "puis-je",
        "the", "and", "or", "for", "to", "in", "of", "is", "are", "what", "how", "can", "do", "you",
        "my", "your", "with", "from", "this", "that",
        "من", "في", "على", "الى", "إلى", "هل", "ما", "كيف", "كم", "عن", "مع", "او", "أو"
    );

    private Set<String> expandTokens(String normalizedQuery) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String raw : normalizedQuery.split("\\s+")) {
            if (raw.length() < 2 || STOPWORDS.contains(raw)) continue;
            tokens.add(raw);
            List<String> syns = SYNONYM_GROUPS.get(raw);
            if (syns != null) {
                for (String s : syns) {
                    tokens.add(DomainClassifier.normalize(s));
                }
            }
        }
        return tokens;
    }
}
