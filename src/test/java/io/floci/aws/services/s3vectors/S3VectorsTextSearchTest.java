package io.floci.aws.services.s3vectors;

import io.floci.aws.services.s3vectors.model.TextSearchConfiguration;
import io.floci.aws.services.s3vectors.model.VectorData;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class S3VectorsTextSearchTest {

    private static final TextSearchConfiguration BODY = new TextSearchConfiguration("body", null, "ACTIVE");
    private static final double TOLERANCE = 1e-12;

    private static VectorData vector(String key, Object body) {
        return new VectorData(key, List.of(1.0f), body == null ? Map.of() : Map.of("body", body));
    }

    private static Map<String, Double> scores(String query, VectorData... vectors) {
        return S3VectorsTextSearch.bm25Scores(Arrays.asList(vectors), BODY, query);
    }

    @Test
    void aVectorIsScoredWhenItHoldsAnyTermOfTheQuery() {
        Map<String, Double> scores = scores("pump failure",
                vector("both", "pump failure"),
                vector("one", "pump seal"),
                vector("none", "bearing noise"),
                vector("other-key", null));

        assertEquals(Set.of("both", "one"), scores.keySet());
        assertTrue(scores.get("both") > scores.get("one"));
        assertEquals(Map.of(), scores("", vector("both", "pump failure")));
        assertEquals(Map.of(), scores("valve", vector("both", "pump failure")));
    }

    /** Three vectors of two terms each: "pump" in two of them, "seal" in one. */
    @Test
    void scoresAreBm25WithK1OnePointTwoAndBThreeQuarters() {
        VectorData[] vectors = {vector("a", "pump seal"), vector("b", "pump noise"), vector("c", "bearing noise")};
        double pumpIdf = Math.log(1 + (3 - 2 + 0.5) / (2 + 0.5));
        double sealIdf = Math.log(1 + (3 - 1 + 0.5) / (1 + 0.5));
        double once = 1 * (1.2 + 1) / (1 + 1.2 * (1 - 0.75 + 0.75 * 2 / 2.0));

        Map<String, Double> pump = scores("pump", vectors);
        assertEquals(Set.of("a", "b"), pump.keySet());
        assertEquals(pumpIdf * once, pump.get("a"), TOLERANCE);
        assertEquals(pumpIdf * once, pump.get("b"), TOLERANCE);

        Map<String, Double> both = scores("Seal, PUMP pump", vectors);
        assertEquals((pumpIdf + sealIdf) * once, both.get("a"), TOLERANCE);
        assertEquals(pumpIdf * once, both.get("b"), TOLERANCE);
    }

    @Test
    void aTermCountsForMoreWhenRepeatedAndForLessInALongerText() {
        Map<String, Double> scores = scores("pump",
                vector("twice", "pump pump seal"),
                vector("once", "pump seal seal"),
                vector("long", "pump seal seal seal seal seal seal"));

        assertTrue(scores.get("twice") > scores.get("once"));
        assertTrue(scores.get("once") > scores.get("long"));
        double averageLength = (3 + 3 + 7) / 3.0;
        double idf = Math.log(1 + (3 - 3 + 0.5) / (3 + 0.5));
        assertEquals(idf * 2 * 2.2 / (2 + 1.2 * (0.25 + 0.75 * 3 / averageLength)), scores.get("twice"), TOLERANCE);
        assertEquals(idf * 1 * 2.2 / (1 + 1.2 * (0.25 + 0.75 * 7 / averageLength)), scores.get("long"), TOLERANCE);
    }

    @Test
    void textIsAStringOrTheStringsOfAListAndNothingElse() {
        Map<String, Double> scores = scores("pump",
                vector("string", "pump seal"),
                vector("list", List.of("pump", "seal")),
                vector("mixed", List.of(7, "pump seal", true)),
                vector("number", 7),
                vector("flag", true),
                vector("numbers", List.of(1, 2)),
                vector("nested", Map.of("text", "pump")));

        assertEquals(Set.of("string", "list", "mixed"), scores.keySet());
        assertEquals(scores.get("string"), scores.get("list"), TOLERANCE);
        assertEquals(scores.get("string"), scores.get("mixed"), TOLERANCE);
    }

    @Test
    void aQueryIsAnalyzedAsTheKeysConfigurationSays() {
        TextSearchConfiguration english = new TextSearchConfiguration("body", "en", "ACTIVE");
        List<VectorData> vectors = List.of(vector("running", "The pumps were running"), vector("idle", "idle"));

        assertEquals(Set.of("running"), S3VectorsTextSearch.bm25Scores(vectors, english, "run the pump").keySet());
        assertEquals(Set.of(), S3VectorsTextSearch.bm25Scores(vectors, english, "the of and").keySet());
        assertEquals(Set.of(), S3VectorsTextSearch.bm25Scores(vectors, BODY, "run pump").keySet());
        assertEquals(Set.of("running"), S3VectorsTextSearch.bm25Scores(vectors, BODY, "the").keySet());
    }

    @Test
    void aPlaceInARankingWeighsItsReciprocalPastSixty() {
        assertEquals(1.0 / 61, S3VectorsTextSearch.reciprocalRank(1), TOLERANCE);
        assertEquals(1.0 / 70, S3VectorsTextSearch.reciprocalRank(10), TOLERANCE);
    }
}
