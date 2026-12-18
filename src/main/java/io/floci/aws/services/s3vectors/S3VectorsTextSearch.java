package io.floci.aws.services.s3vectors;

import io.floci.aws.services.s3vectors.model.TextSearchConfiguration;
import io.floci.aws.services.s3vectors.model.VectorData;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Scores the vectors of an index for a full-text query of one searchable metadata key, and weighs a place in a
 * ranking for the fusion of a hybrid query.
 *
 * <p>S3 Vectors ranks a full-text search with BM25 and fuses a hybrid search's two rankings with Reciprocal Rank
 * Fusion (the API reference's QueryVectors). The references give neither's parameters, so these are Floci's: BM25
 * with k1 = 1.2 and b = 0.75 over the vectors that hold text under the key, a vector matching when it holds any term
 * of the query, and a rank constant of 60. A score is therefore comparable with another of the same query, not
 * with the one AWS gives.
 */
final class S3VectorsTextSearch {

    private static final double K1 = 1.2;
    private static final double B = 0.75;
    private static final int RANK_CONSTANT = 60;

    private S3VectorsTextSearch() {
    }

    /**
     * The BM25 score, by vector key, of each of {@code vectors} that holds a term of {@code queryText} under the
     * searchable key of {@code configuration}. The text of a string and of each string of a list is searched; a
     * value of another type is not, as the user guide's "Ingesting full-text data" says.
     */
    static Map<String, Double> bm25Scores(Collection<VectorData> vectors, TextSearchConfiguration configuration,
                                          String queryText) {
        String language = configuration.getLanguage();
        Set<String> queryTerms = new LinkedHashSet<>(S3VectorsTextAnalyzer.analyze(queryText, language));
        Map<String, Map<String, Integer>> matches = new HashMap<>();
        Map<String, Integer> lengths = new HashMap<>();
        Map<String, Integer> documentFrequencies = new HashMap<>();
        int documents = 0;
        long totalLength = 0;
        for (VectorData vector : vectors) {
            List<String> terms = terms(vector, configuration.getMetadataKey(), language);
            if (terms.isEmpty()) {
                continue;
            }
            documents++;
            totalLength += terms.size();
            Map<String, Integer> frequencies = new HashMap<>();
            for (String term : terms) {
                if (queryTerms.contains(term)) {
                    frequencies.merge(term, 1, Integer::sum);
                }
            }
            if (!frequencies.isEmpty()) {
                matches.put(vector.getKey(), frequencies);
                lengths.put(vector.getKey(), terms.size());
                frequencies.keySet().forEach(term -> documentFrequencies.merge(term, 1, Integer::sum));
            }
        }

        Map<String, Double> scores = new HashMap<>();
        double averageLength = documents == 0 ? 0.0 : (double) totalLength / documents;
        for (Map.Entry<String, Map<String, Integer>> match : matches.entrySet()) {
            double lengthNorm = K1 * (1 - B + B * lengths.get(match.getKey()) / averageLength);
            double score = 0.0;
            for (Map.Entry<String, Integer> frequency : match.getValue().entrySet()) {
                int holders = documentFrequencies.get(frequency.getKey());
                double idf = Math.log(1 + (documents - holders + 0.5) / (holders + 0.5));
                score += idf * frequency.getValue() * (K1 + 1) / (frequency.getValue() + lengthNorm);
            }
            scores.put(match.getKey(), score);
        }
        return scores;
    }

    /** What the place {@code rank} in a ranking, the first being 1, adds to a vector's fused score. */
    static double reciprocalRank(int rank) {
        return 1.0 / (RANK_CONSTANT + rank);
    }

    private static List<String> terms(VectorData vector, String metadataKey, String language) {
        Object value = vector.getMetadata() == null ? null : vector.getMetadata().get(metadataKey);
        if (value instanceof String text) {
            return S3VectorsTextAnalyzer.analyze(text, language);
        }
        List<String> terms = new ArrayList<>();
        if (value instanceof List<?> elements) {
            for (Object element : elements) {
                if (element instanceof String text) {
                    terms.addAll(S3VectorsTextAnalyzer.analyze(text, language));
                }
            }
        }
        return terms;
    }
}
