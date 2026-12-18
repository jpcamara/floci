package io.floci.aws.services.s3vectors;

import java.util.List;

/**
 * Reduces an English word to its stem with the Porter stemming algorithm (M.F. Porter, "An algorithm for suffix
 * stripping", Program 14(3), 1980), with the two revisions of its author's own implementations: {@code bli} for
 * {@code abli} and the added {@code logi} in step 2. The user guide says only that the English analyzer "reduces
 * words to their root so that running also matches run", so the choice of this algorithm is Floci's.
 */
final class S3VectorsEnglishStemmer {

    private static final List<Rule> STEP_2 = List.of(
            new Rule("ational", "ate"), new Rule("tional", "tion"), new Rule("enci", "ence"),
            new Rule("anci", "ance"), new Rule("izer", "ize"), new Rule("bli", "ble"), new Rule("alli", "al"),
            new Rule("entli", "ent"), new Rule("eli", "e"), new Rule("ousli", "ous"), new Rule("ization", "ize"),
            new Rule("ation", "ate"), new Rule("ator", "ate"), new Rule("alism", "al"),
            new Rule("iveness", "ive"), new Rule("fulness", "ful"), new Rule("ousness", "ous"),
            new Rule("aliti", "al"), new Rule("iviti", "ive"), new Rule("biliti", "ble"), new Rule("logi", "log"));
    private static final List<Rule> STEP_3 = List.of(
            new Rule("icate", "ic"), new Rule("ative", ""), new Rule("alize", "al"), new Rule("iciti", "ic"),
            new Rule("ical", "ic"), new Rule("ful", ""), new Rule("ness", ""));
    private static final List<String> STEP_4 = List.of("al", "ance", "ence", "er", "ic", "able", "ible", "ant",
            "ement", "ment", "ent", "ion", "ou", "ism", "ate", "iti", "ous", "ive", "ize");

    private S3VectorsEnglishStemmer() {
    }

    /** The stem of {@code word}, a word of lowercase letters {@code a} to {@code z}. */
    static String stem(String word) {
        if (word.length() <= 2) {
            return word;
        }
        StringBuilder stem = new StringBuilder(word);
        removePlural(stem);
        removePastAndProgressive(stem);
        if (endsWith(stem, "y") && hasVowel(stem, stem.length() - 1)) {
            stem.setCharAt(stem.length() - 1, 'i');
        }
        replaceFirstMatch(stem, STEP_2);
        replaceFirstMatch(stem, STEP_3);
        removeResidualSuffix(stem);
        removeFinalLetter(stem);
        return stem.toString();
    }

    /** Step 1a. */
    private static void removePlural(StringBuilder stem) {
        if (endsWith(stem, "sses") || endsWith(stem, "ies")) {
            stem.setLength(stem.length() - 2);
        } else if (endsWith(stem, "s") && !endsWith(stem, "ss")) {
            stem.setLength(stem.length() - 1);
        }
    }

    /** Step 1b. */
    private static void removePastAndProgressive(StringBuilder stem) {
        if (endsWith(stem, "eed")) {
            if (measure(stem, stem.length() - 3) > 0) {
                stem.setLength(stem.length() - 1);
            }
            return;
        }
        int suffix = endsWith(stem, "ed") ? 2 : endsWith(stem, "ing") ? 3 : 0;
        if (suffix == 0 || !hasVowel(stem, stem.length() - suffix)) {
            return;
        }
        stem.setLength(stem.length() - suffix);
        if (endsWith(stem, "at") || endsWith(stem, "bl") || endsWith(stem, "iz")) {
            stem.append('e');
        } else if (endsWithDoubleConsonant(stem)) {
            char last = stem.charAt(stem.length() - 1);
            if (last != 'l' && last != 's' && last != 'z') {
                stem.setLength(stem.length() - 1);
            }
        } else if (measure(stem, stem.length()) == 1 && endsConsonantVowelConsonant(stem, stem.length())) {
            stem.append('e');
        }
    }

    /** Steps 2 and 3: the first suffix {@code stem} ends with is replaced when what precedes it has a measure. */
    private static void replaceFirstMatch(StringBuilder stem, List<Rule> rules) {
        for (Rule rule : rules) {
            if (endsWith(stem, rule.suffix())) {
                int kept = stem.length() - rule.suffix().length();
                if (measure(stem, kept) > 0) {
                    stem.setLength(kept);
                    stem.append(rule.replacement());
                }
                return;
            }
        }
    }

    /** Step 4. */
    private static void removeResidualSuffix(StringBuilder stem) {
        for (String suffix : STEP_4) {
            if (endsWith(stem, suffix)) {
                int kept = stem.length() - suffix.length();
                boolean removable = !"ion".equals(suffix)
                        || kept > 0 && (stem.charAt(kept - 1) == 's' || stem.charAt(kept - 1) == 't');
                if (removable && measure(stem, kept) > 1) {
                    stem.setLength(kept);
                }
                return;
            }
        }
    }

    /** Step 5. */
    private static void removeFinalLetter(StringBuilder stem) {
        if (endsWith(stem, "e")) {
            int kept = stem.length() - 1;
            int measure = measure(stem, kept);
            if (measure > 1 || measure == 1 && !endsConsonantVowelConsonant(stem, kept)) {
                stem.setLength(kept);
            }
        }
        if (endsWith(stem, "l") && endsWithDoubleConsonant(stem) && measure(stem, stem.length()) > 1) {
            stem.setLength(stem.length() - 1);
        }
    }

    private static boolean endsWith(StringBuilder stem, String suffix) {
        int start = stem.length() - suffix.length();
        return start >= 0 && stem.indexOf(suffix, start) == start;
    }

    private static boolean isConsonant(StringBuilder stem, int index) {
        return switch (stem.charAt(index)) {
            case 'a', 'e', 'i', 'o', 'u' -> false;
            case 'y' -> index == 0 || !isConsonant(stem, index - 1);
            default -> true;
        };
    }

    /** The number of vowel-consonant sequences in the first {@code length} letters of {@code stem}: Porter's m. */
    private static int measure(StringBuilder stem, int length) {
        int sequences = 0;
        int index = 0;
        while (index < length && isConsonant(stem, index)) {
            index++;
        }
        while (index < length) {
            while (index < length && !isConsonant(stem, index)) {
                index++;
            }
            if (index < length) {
                sequences++;
            }
            while (index < length && isConsonant(stem, index)) {
                index++;
            }
        }
        return sequences;
    }

    private static boolean hasVowel(StringBuilder stem, int length) {
        for (int index = 0; index < length; index++) {
            if (!isConsonant(stem, index)) {
                return true;
            }
        }
        return false;
    }

    private static boolean endsWithDoubleConsonant(StringBuilder stem) {
        int last = stem.length() - 1;
        return last >= 1 && stem.charAt(last) == stem.charAt(last - 1) && isConsonant(stem, last);
    }

    /** Whether the first {@code length} letters end consonant, vowel, consonant, the last not w, x or y. */
    private static boolean endsConsonantVowelConsonant(StringBuilder stem, int length) {
        if (length < 3 || !isConsonant(stem, length - 1) || isConsonant(stem, length - 2)
                || !isConsonant(stem, length - 3)) {
            return false;
        }
        char last = stem.charAt(length - 1);
        return last != 'w' && last != 'x' && last != 'y';
    }

    private record Rule(String suffix, String replacement) {
    }
}
