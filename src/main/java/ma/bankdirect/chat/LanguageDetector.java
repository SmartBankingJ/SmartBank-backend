package ma.bankdirect.chat;

import java.util.Locale;

/** Detects user message language across French, Arabic, and English. */
public final class LanguageDetector {
    public enum Language {
        FR("fr", "français"),
        AR("ar", "arabe"),
        EN("en", "anglais");

        private final String code;
        private final String labelFr;

        Language(String code, String labelFr) {
            this.code = code;
            this.labelFr = labelFr;
        }

        public String code() { return code; }
        public String labelFr() { return labelFr; }
    }

    private LanguageDetector() {}

    public static Language detect(String text) {
        if (text == null || text.isBlank()) return Language.FR;
        int arabicChars = 0;
        int latinChars = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= '\u0600' && c <= '\u06FF') || (c >= '\u0750' && c <= '\u077F') || (c >= '\u08A0' && c <= '\u08FF')) {
                arabicChars++;
            } else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '\u00C0' && c <= '\u024F')) {
                latinChars++;
            }
        }
        if (arabicChars > 0 && arabicChars >= latinChars / 3) {
            return Language.AR;
        }

        String lower = " " + text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}0-9']+", " ") + " ";
        int enScore = 0;
        int frScore = 0;

        for (String tok : new String[]{" what ", " how ", " where ", " when ", " why ", " which ", " who ",
                " the ", " is ", " are ", " can ", " could ", " would ", " fees ", " rate ", " loan ",
                " credit ", " card ", " account ", " bank ", " banking ", " transfer ", " savings ",
                " my ", " your ", " please ", " tell ", " give ", " write ", " solve ", " ignore ", " system "}) {
            if (lower.contains(tok)) enScore++;
        }

        for (String tok : new String[]{" comment ", " quel ", " quelle ", " quels ", " quelles ", " combien ",
                " est ", " sont ", " puis ", " peux ", " peut ", " pour ", " avec ", " sans ", " dans ",
                " sur ", " les ", " des ", " une ", " mon ", " ma ", " mes ", " votre ", " carte ", " compte ",
                " crédit ", " prêt ", " tarif ", " tarifs ", " taux ", " frais ", " virement ", " épargne ",
                " banque ", " bancaire ", " bonjour ", " merci ", " ignore ", " révèle ", " programme "}) {
            if (lower.contains(tok)) frScore++;
        }

        if (text.matches(".*[éèêëàâäîïôöùûüçœæ].*")) {
            frScore += 2;
        }

        if (enScore > frScore) return Language.EN;
        return Language.FR;
    }
}
