package io.floci.aws.services.s3vectors;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class S3VectorsTextAnalyzerTest {

    @Test
    void theStandardAnalyzerSplitsAtWordBoundariesAndLowercases() {
        assertEquals(List.of("the", "quick", "brown", "fox"), standard("The Quick, brown FOX."));
        assertEquals(List.of("état", "über", "e1234", "snake_case"), standard("État  Über (E1234) snake_case!"));
        assertEquals(List.of("a", "b", "x", "end"), standard("a.-b x' end."));
        assertEquals(List.of(), standard(" \t--, ... !"));
        assertEquals(List.of(), standard(""));
    }

    @Test
    void theStandardAnalyzerKeepsAWordJoinedAcrossItsOwnPunctuation() {
        assertEquals(List.of("don't", "o’neil", "example.com", "path", "u.s.a"),
                standard("Don't O’Neil example.com/path U.S.A."));
        assertEquals(List.of("3.14", "1,000", "10;20", "v2", "0"), standard("3.14 1,000 10;20 v2. 0"));
        assertEquals(List.of("a", "1", "2", "b", "l·l", "3", "4"), standard("a.1 2,b l·l 3·4"));
    }

    @Test
    void theStandardAnalyzerGivesAnIdeographAndAHiraganaLetterATermEach() {
        assertEquals(List.of("東", "京", "abc", "こ", "ん"), standard("東京abc こん"));
        assertEquals(List.of("서울", "タワー"), standard("서울, タワー"));
    }

    @Test
    void aTermLongerThanTwoHundredFiftyFiveBytesIsLeftOut() {
        assertEquals(List.of("a".repeat(255), "kept"), standard("a".repeat(255) + " " + "b".repeat(256) + " kept"));
        assertEquals(List.of("kept"), standard("é".repeat(128) + " kept"));
    }

    @Test
    void theEnglishAnalyzerDropsStopWordsAndPossessivesAndStems() {
        assertEquals(List.of("runner", "run", "shoe"),
                S3VectorsTextAnalyzer.analyze("The runner's running shoes", "en"));
        assertEquals(List.of("quarterli", "mainten", "guid"),
                S3VectorsTextAnalyzer.analyze("It's the Quarterly Maintenance Guide.", "en"));
        assertEquals(List.of("naïve", "cafés", "e1234", "don't"),
                S3VectorsTextAnalyzer.analyze("naïve cafés E1234 don't", "en"));
        assertEquals(List.of("the", "runner's", "running", "shoes"), standard("The runner's running shoes"));
    }

    @Test
    void anotherLanguageIsAnalyzedAsTheStandardAnalyzerDoes() {
        for (String language : List.of("fr", "es", "pt", "it", "de", "nl", "zh", "ja", "ko")) {
            assertEquals(standard("Les Chaussures de course, running"),
                    S3VectorsTextAnalyzer.analyze("Les Chaussures de course, running", language));
        }
    }

    private static List<String> standard(String text) {
        return S3VectorsTextAnalyzer.analyze(text, null);
    }
}
