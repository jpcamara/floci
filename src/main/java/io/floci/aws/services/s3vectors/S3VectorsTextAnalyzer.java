package io.floci.aws.services.s3vectors;

import java.lang.Character.UnicodeScript;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Turns the text of a full-text searchable metadata key, or of a query of one, into the terms a search matches on.
 *
 * <p>The standard analyzer, which a text search configuration without a {@code language} uses, is the one the user
 * guide's "Configuring full-text search" describes: it "splits text into terms at Unicode word boundaries, drops
 * most punctuation, and lowercases". The boundaries here follow the word rules of Unicode Standard Annex #29 for
 * letters, digits, the marks and the underscore that extend them, an apostrophe or a full stop between two letters or
 * two digits, a middle dot between two letters and a comma or a semicolon between two digits; an ideograph and a
 * hiragana letter are each a term of their own. A term longer than 255 bytes is left out, as the guide's "Ingesting
 * full-text data" says of the index and of queries.
 *
 * <p>The guide says of a language analyzer that it "applies stemming" and "removes common stopwords", without naming
 * either. The English analyzer here drops a possessive {@code 's}, the 33 stop words of Lucene's English analyzer and
 * stems with {@link S3VectorsEnglishStemmer}. The other languages a configuration may name are analyzed as the
 * standard analyzer does.
 */
final class S3VectorsTextAnalyzer {

    private static final int MAX_TERM_BYTES = 255;
    private static final String ENGLISH = "en";
    private static final Set<String> ENGLISH_STOP_WORDS = Set.of("a", "an", "and", "are", "as", "at", "be", "but",
            "by", "for", "if", "in", "into", "is", "it", "no", "not", "of", "on", "or", "such", "that", "the",
            "their", "then", "there", "these", "they", "this", "to", "was", "will", "with");

    private S3VectorsTextAnalyzer() {
    }

    /** The terms of {@code text}, in order, as the analyzer of {@code language} gives them, null the standard one. */
    static List<String> analyze(String text, String language) {
        boolean english = ENGLISH.equals(language);
        List<String> terms = new ArrayList<>();
        int index = 0;
        while (index < text.length()) {
            int codePoint = text.codePointAt(index);
            int end = index + Character.charCount(codePoint);
            if (extendsWord(codePoint)) {
                if (!standsAlone(codePoint)) {
                    end = wordEnd(text, index);
                }
                String term = text.substring(index, end).toLowerCase(Locale.ROOT);
                if (english) {
                    term = englishTerm(term);
                }
                if (term != null && term.getBytes(StandardCharsets.UTF_8).length <= MAX_TERM_BYTES) {
                    terms.add(term);
                }
            }
            index = end;
        }
        return terms;
    }

    /** Where the word starting at {@code start} ends: before the first character that neither extends nor joins it. */
    private static int wordEnd(String text, int start) {
        int end = start;
        int last = text.codePointAt(start);
        while (end < text.length()) {
            int codePoint = text.codePointAt(end);
            int next = end + Character.charCount(codePoint);
            if (extendsWord(codePoint) && !standsAlone(codePoint)) {
                if (Character.isLetterOrDigit(codePoint)) {
                    last = codePoint;
                }
            } else if (next >= text.length() || !joins(last, codePoint, text.codePointAt(next))) {
                break;
            }
            end = next;
        }
        return end;
    }

    private static boolean extendsWord(int codePoint) {
        if (Character.isLetterOrDigit(codePoint) || codePoint == '_') {
            return true;
        }
        int type = Character.getType(codePoint);
        return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK;
    }

    /** An ideograph or a hiragana letter, a term by itself whatever stands beside it. */
    private static boolean standsAlone(int codePoint) {
        return Character.isIdeographic(codePoint) || UnicodeScript.of(codePoint) == UnicodeScript.HIRAGANA;
    }

    /** Whether {@code middle} between {@code previous} and {@code next} keeps them in one word. */
    private static boolean joins(int previous, int middle, int next) {
        boolean letters = Character.isLetter(previous) && Character.isLetter(next) && !standsAlone(next);
        boolean digits = Character.isDigit(previous) && Character.isDigit(next);
        return switch (middle) {
            case '\'', '’', '.' -> letters || digits;
            case '·' -> letters;
            case ',', ';' -> digits;
            default -> false;
        };
    }

    /** {@code term} as the English analyzer indexes it, or null for a stop word. */
    private static String englishTerm(String term) {
        String word = term.endsWith("'s") || term.endsWith("’s") ? term.substring(0, term.length() - 2) : term;
        if (word.isEmpty() || ENGLISH_STOP_WORDS.contains(word)) {
            return null;
        }
        return word.chars().allMatch(letter -> letter >= 'a' && letter <= 'z')
                ? S3VectorsEnglishStemmer.stem(word) : word;
    }
}
