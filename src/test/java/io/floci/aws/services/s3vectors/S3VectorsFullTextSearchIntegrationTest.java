package io.floci.aws.services.s3vectors;

import io.floci.aws.core.storage.AccountAwareStorageBackend;
import io.floci.aws.core.storage.StorageFactory;
import io.floci.aws.services.s3vectors.model.VectorBucket;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Text search configurations, and QueryVectors as a full-text and as a hybrid search.
 *
 * <p>The queries run over four vectors. From the query vector {@code [1, 0]} they are, nearest first,
 * {@code pump-guide}, {@code bearing-notes}, {@code pump-faq} and {@code valve-manual}. For "leaking pumps" in
 * {@code body}, analyzed as English, they rank {@code pump-guide}, {@code pump-faq} and {@code valve-manual}, and
 * {@code bearing-notes} holds neither term.
 */
@QuarkusTest
class S3VectorsFullTextSearchIntegrationTest {

    private static final String REGION = "us-east-1";
    private static final Map<String, Object> LEAKING_PUMPS = Map.of("metadataKey", "body", "text", "leaking pumps");

    @Inject
    S3VectorsService service;

    @Inject
    StorageFactory factory;

    @Inject
    ObjectMapper mapper;

    private static ValidatableResponse post(String operation, Map<String, Object> body) {
        return given().contentType("application/json").body(body).when().post("/" + operation).then();
    }

    private static void refused(ValidatableResponse response, String path, String violation) {
        response.statusCode(400)
                .body("__type", equalTo("ValidationException"))
                .body("message", equalTo("1 validation error detected. " + violation))
                .body("fieldList", hasSize(1))
                .body("fieldList[0].path", equalTo(path))
                .body("fieldList[0].message", equalTo(violation));
    }

    private static void refused(ValidatableResponse response, String message) {
        response.statusCode(400)
                .body("__type", equalTo("ValidationException"))
                .body("message", equalTo(message));
    }

    private static Map<String, Object> index(String bucket, String name, Map<String, Object> metadataConfiguration) {
        Map<String, Object> request = new LinkedHashMap<>(Map.of("vectorBucketName", bucket, "indexName", name,
                "dataType", "float32", "dimension", 2, "distanceMetric", "cosine"));
        if (metadataConfiguration != null) {
            request.put("metadataConfiguration", metadataConfiguration);
        }
        return request;
    }

    private static Map<String, Object> vector(String key, double x, double y, String title, String body,
                                              String tenant) {
        return Map.of("key", key, "data", Map.of("float32", List.of(x, y)),
                "metadata", Map.of("title", title, "body", body, "tenant", tenant));
    }

    private static Map<String, Object> query(String bucket, Map<String, Object> members) {
        Map<String, Object> request = new LinkedHashMap<>(Map.of("vectorBucketName", bucket, "indexName", "docs"));
        request.putAll(members);
        return request;
    }

    private static double number(ValidatableResponse response, String path) {
        Number value = response.extract().path(path);
        return value.doubleValue();
    }

    /** A vector bucket with the searchable index {@code docs} and its four vectors. */
    private static void createDocuments(String bucket) {
        post("CreateVectorBucket", Map.of("vectorBucketName", bucket)).statusCode(200);
        post("CreateIndex", index(bucket, "docs", Map.of(
                "nonFilterableMetadataKeys", List.of("body"),
                "textSearchConfigurations", List.of(
                        Map.of("metadataKey", "title"),
                        Map.of("metadataKey", "body", "language", "en"))))).statusCode(200);
        post("PutVectors", Map.of("vectorBucketName", bucket, "indexName", "docs", "vectors", List.of(
                vector("pump-guide", 1.0, 0.0, "Pump maintenance guide",
                        "Replace the pump seals when the pump is leaking.", "a"),
                vector("bearing-notes", 0.8, 0.6, "Bearing notes", "Bearing noise and overheating", "a"),
                vector("valve-manual", 0.0, 1.0, "Valve manual", "Valve leaks are rare", "b"),
                vector("pump-faq", 0.6, 0.8, "Pump FAQ", "Pump FAQ", "b")))).statusCode(200);
    }

    private static void deleteDocuments(String bucket) {
        post("DeleteIndex", Map.of("vectorBucketName", bucket, "indexName", "docs"));
        post("DeleteVectorBucket", Map.of("vectorBucketName", bucket)).statusCode(200);
    }

    /** Stores {@code name} as a vector bucket made before new vector buckets made ENHANCED indexes. */
    private void storeAsCreatedBeforeEnhancedByDefault(String name) throws Exception {
        ObjectNode stored = mapper.valueToTree(service.getVectorBucket(name, REGION));
        stored.remove("defaultIndexMode");
        VectorBucket older = mapper.treeToValue(stored, VectorBucket.class);
        older.setCreationTime(Instant.parse("2026-09-29T23:59:59Z"));
        AccountAwareStorageBackend<VectorBucket> store = factory.create("s3vectors", "s3vectors.json",
                new TypeReference<Map<String, VectorBucket>>() {});
        store.put(REGION + "::" + name, older);
    }

    @Test
    void textSearchConfigurationsAreKeptAddedAndDeleted() {
        String bucket = "text-" + UUID.randomUUID();
        createDocuments(bucket);
        try {
            String indexArn = post("GetIndex", Map.of("vectorBucketName", bucket, "indexName", "docs"))
                    .statusCode(200)
                    .body("index.metadataConfiguration.nonFilterableMetadataKeys", contains("body"))
                    .body("index.metadataConfiguration.textSearchConfigurations.metadataKey",
                            contains("title", "body"))
                    .body("index.metadataConfiguration.textSearchConfigurations.status",
                            contains("ACTIVE", "ACTIVE"))
                    .body("index.metadataConfiguration.textSearchConfigurations[0]", not(hasKey("language")))
                    .body("index.metadataConfiguration.textSearchConfigurations[1].language", equalTo("en"))
                    .extract().path("index.indexArn");

            post("UpdateMetadataConfiguration", Map.of("indexArn", indexArn, "add", Map.of(
                    "textSearchConfigurations", List.of(Map.of("metadataKey", "tenant", "language", "fr",
                            "status", "BUILDING")))))
                    .statusCode(200)
                    .body("indexArn", equalTo(indexArn));
            post("GetIndex", Map.of("indexArn", indexArn))
                    .body("index.metadataConfiguration.textSearchConfigurations.metadataKey",
                            contains("title", "body", "tenant"))
                    .body("index.metadataConfiguration.textSearchConfigurations[2].language", equalTo("fr"))
                    .body("index.metadataConfiguration.textSearchConfigurations[2].status", equalTo("ACTIVE"));
            // The added key is searchable at once, with the text the vectors already held.
            post("QueryVectors", query(bucket, Map.of("topK", 5,
                    "queryTexts", List.of(Map.of("metadataKey", "tenant", "text", "B")))))
                    .statusCode(200)
                    .body("vectors.key", contains("pump-faq", "valve-manual"));

            post("UpdateMetadataConfiguration", Map.of("indexArn", indexArn, "add", Map.of(
                    "textSearchConfigurations", List.of(Map.of("metadataKey", "body")))))
                    .statusCode(409)
                    .body("__type", equalTo("ConflictException"))
                    .body("message", equalTo("A text search configuration already exists for metadata key body"));

            post("UpdateMetadataConfiguration", Map.of("vectorBucketName", bucket, "indexName", "docs",
                    "delete", Map.of("textSearchConfigurations", List.of(Map.of("metadataKey", "tenant"),
                            Map.of("metadataKey", "title")))))
                    .statusCode(200)
                    .body("indexArn", equalTo(indexArn));
            post("GetIndex", Map.of("indexArn", indexArn))
                    .body("index.metadataConfiguration.textSearchConfigurations.metadataKey", contains("body"));
            refused(post("QueryVectors", query(bucket, Map.of("topK", 5,
                            "queryTexts", List.of(Map.of("metadataKey", "title", "text", "pump"))))),
                    "Metadata key title is not configured for full-text search");
            refused(post("UpdateMetadataConfiguration", Map.of("indexArn", indexArn,
                            "delete", Map.of("textSearchConfigurations", List.of(Map.of("metadataKey", "title"))))),
                    "No text search configuration exists for metadata key title");

            // The metadata the deleted keys held stays, and a configuration left with no key is not returned.
            post("UpdateMetadataConfiguration", Map.of("indexArn", indexArn,
                    "delete", Map.of("textSearchConfigurations", List.of(Map.of("metadataKey", "body")))))
                    .statusCode(200);
            post("GetIndex", Map.of("indexArn", indexArn))
                    .body("index.metadataConfiguration.nonFilterableMetadataKeys", contains("body"))
                    .body("index.metadataConfiguration", not(hasKey("textSearchConfigurations")));
            post("GetVectors", Map.of("indexArn", indexArn, "keys", List.of("pump-faq"), "returnMetadata", true))
                    .body("vectors[0].metadata.title", equalTo("Pump FAQ"));
        } finally {
            deleteDocuments(bucket);
        }
    }

    @Test
    void aTextSearchConfigurationRequestIsCheckedBeforeItsIndexIsLookedFor() {
        String bucket = "text-" + UUID.randomUUID();
        // No bucket of that name exists, so each 400 shows the member is checked first, as the model's check is.
        String createKey = "/metadataConfiguration/textSearchConfigurations/1/metadataKey";
        refused(post("CreateIndex", index(bucket, "docs", Map.of("textSearchConfigurations", List.of(
                        Map.of("metadataKey", "title"), Map.of("language", "en"))))), createKey,
                "Value at '" + createKey + "' failed to satisfy constraint: Member must not be null");
        String createLanguage = "/metadataConfiguration/textSearchConfigurations/0/language";
        refused(post("CreateIndex", index(bucket, "docs", Map.of("textSearchConfigurations", List.of(
                        Map.of("metadataKey", "title", "language", "sv"))))), createLanguage,
                "Value at '" + createLanguage + "' failed to satisfy constraint: Member must satisfy enum value "
                        + "set: [en, fr, es, pt, it, de, nl, zh, ja, ko]");
        List<Map<String, Object>> eleven = new ArrayList<>();
        for (int key = 0; key < 11; key++) {
            eleven.add(Map.of("metadataKey", "key" + key));
        }
        refused(post("CreateIndex", index(bucket, "docs", Map.of("textSearchConfigurations", eleven))),
                "/metadataConfiguration/textSearchConfigurations",
                "Value with length 11 at '/metadataConfiguration/textSearchConfigurations' failed to satisfy "
                        + "constraint: Member must have length between 0 and 10, inclusive");

        Map<String, Object> named = Map.of("vectorBucketName", bucket, "indexName", "docs");
        String addKey = "/add/textSearchConfigurations/0/metadataKey";
        refused(post("UpdateMetadataConfiguration", with(named, "add", Map.of("textSearchConfigurations",
                        List.of(Map.of("metadataKey", "k".repeat(64)))))), addKey,
                "Value with length 64 at '" + addKey + "' failed to satisfy constraint: Member must have length "
                        + "between 1 and 63, inclusive");
        String addStatus = "/add/textSearchConfigurations/0/status";
        refused(post("UpdateMetadataConfiguration", with(named, "add", Map.of("textSearchConfigurations",
                        List.of(Map.of("metadataKey", "title", "status", "READY"))))), addStatus,
                "Value at '" + addStatus + "' failed to satisfy constraint: Member must satisfy enum value set: "
                        + "[ACTIVE, BUILDING]");
        refused(post("UpdateMetadataConfiguration", with(named, "delete", Map.of("textSearchConfigurations",
                        List.of()))), "/delete/textSearchConfigurations",
                "Value with length 0 at '/delete/textSearchConfigurations' failed to satisfy constraint: Member "
                        + "must have length between 1 and 10, inclusive");
        String deleteKey = "/delete/textSearchConfigurations/0/metadataKey";
        refused(post("UpdateMetadataConfiguration", with(named, "delete", Map.of("textSearchConfigurations",
                        List.of(Map.of())))), deleteKey,
                "Value at '" + deleteKey + "' failed to satisfy constraint: Member must not be null");

        refused(post("UpdateMetadataConfiguration", named), "Must specify either add or delete but not both");
        refused(post("UpdateMetadataConfiguration", with(with(named, "add", Map.of()), "delete",
                        Map.of("textSearchConfigurations", List.of(Map.of("metadataKey", "title"))))),
                "Must specify either add or delete but not both");
        post("UpdateMetadataConfiguration", with(named, "add", Map.of()))
                .statusCode(404)
                .body("__type", equalTo("NotFoundException"))
                .body("message", equalTo("The specified vector bucket could not be found"));
        post("CreateIndex", index(bucket, "docs", Map.of("textSearchConfigurations", List.of(
                Map.of("metadataKey", "title"), Map.of("metadataKey", "title", "language", "en")))))
                .statusCode(400)
                .body("message",
                        equalTo("Must specify no more than one text search configuration for each metadata key"));
    }

    @Test
    void fullTextSearchIsForAnEnhancedIndexOnly() throws Exception {
        String bucket = "text-" + UUID.randomUUID();
        post("CreateVectorBucket", Map.of("vectorBucketName", bucket)).statusCode(200);
        try {
            storeAsCreatedBeforeEnhancedByDefault(bucket);
            Map<String, Object> searchable = Map.of("textSearchConfigurations",
                    List.of(Map.of("metadataKey", "body")));
            refused(post("CreateIndex", index(bucket, "docs", searchable)),
                    "Text search configurations require an index in ENHANCED mode");
            post("CreateIndex", index(bucket, "docs", null)).statusCode(200);
            refused(post("UpdateMetadataConfiguration", query(bucket, Map.of("add", searchable))),
                    "Text search configurations require an index in ENHANCED mode");
            // queryMode is about the filter only: a CLASSIC index is not searched for text under ENHANCED either.
            refused(post("QueryVectors", query(bucket, Map.of("topK", 5, "queryMode", "ENHANCED",
                            "queryTexts", List.of(LEAKING_PUMPS)))),
                    "Full-text and hybrid search require an index in ENHANCED mode");

            post("UpdateIndexMode", query(bucket, Map.of("indexMode", "ENHANCED"))).statusCode(200);
            post("UpdateMetadataConfiguration", query(bucket, Map.of("add", searchable))).statusCode(200);
            post("QueryVectors", query(bucket, Map.of("topK", 5, "queryTexts", List.of(LEAKING_PUMPS))))
                    .statusCode(200)
                    .body("vectors", empty());
            // An index that searches text cannot go back to CLASSIC until its configurations are deleted.
            refused(post("UpdateIndexMode", query(bucket, Map.of("indexMode", "CLASSIC"))),
                    "Text search configurations require an index in ENHANCED mode");
            post("UpdateMetadataConfiguration", query(bucket, Map.of("delete", Map.of(
                    "textSearchConfigurations", List.of(Map.of("metadataKey", "body")))))).statusCode(200);
            post("UpdateIndexMode", query(bucket, Map.of("indexMode", "CLASSIC"))).statusCode(200);
        } finally {
            deleteDocuments(bucket);
        }
    }

    @Test
    void aFullTextQueryRanksByBm25AndReturnsScoresOnRequest() {
        String bucket = "text-" + UUID.randomUUID();
        createDocuments(bucket);
        try {
            ValidatableResponse scored = post("QueryVectors", query(bucket, Map.of("topK", 10,
                    "queryTexts", List.of(LEAKING_PUMPS), "returnScores", true, "returnDistance", true,
                    "returnMetadata", true)))
                    .statusCode(200)
                    .body("distanceMetric", equalTo("cosine"))
                    .body("vectors.key", contains("pump-guide", "pump-faq", "valve-manual"))
                    .body("vectors.scores.bm25Scores.metadataKey", everyItem(contains("body")))
                    .body("vectors", everyItem(not(hasKey("distance"))))
                    .body("vectors.scores", everyItem(not(hasKey("fused"))))
                    .body("vectors.scores", everyItem(not(hasKey("vectorDistance"))))
                    .body("vectors[1].metadata.title", equalTo("Pump FAQ"));
            assertEquals(1.330046, number(scored, "vectors[0].scores.bm25Scores[0].score"), 1e-5);
            assertEquals(0.840509, number(scored, "vectors[1].scores.bm25Scores[0].score"), 1e-5);
            assertEquals(0.736170, number(scored, "vectors[2].scores.bm25Scores[0].score"), 1e-5);

            post("QueryVectors", query(bucket, Map.of("topK", 2, "queryTexts", List.of(LEAKING_PUMPS))))
                    .statusCode(200)
                    .body("vectors.key", contains("pump-guide", "pump-faq"))
                    .body("vectors", everyItem(not(hasKey("scores"))))
                    .body("vectors", everyItem(not(hasKey("metadata"))));
            post("QueryVectors", query(bucket, Map.of("topK", 10, "queryTexts", List.of(LEAKING_PUMPS),
                    "filter", Map.of("tenant", "b"))))
                    .statusCode(200)
                    .body("vectors.key", contains("pump-faq", "valve-manual"));
            post("QueryVectors", query(bucket, Map.of("topK", 10,
                    "queryTexts", List.of(Map.of("metadataKey", "body", "text", "the of and")))))
                    .statusCode(200)
                    .body("vectors", empty());

            // The scores of the searched keys are summed: the title sets the two pump vectors apart again.
            ValidatableResponse twoKeys = post("QueryVectors", query(bucket, Map.of("topK", 10,
                    "returnScores", true, "queryTexts", List.of(
                            Map.of("metadataKey", "body", "text", "leaks"),
                            Map.of("metadataKey", "title", "text", "FAQ pump")))))
                    .statusCode(200)
                    .body("vectors.key", contains("pump-faq", "pump-guide", "valve-manual"))
                    .body("vectors[0].scores.bm25Scores.metadataKey", contains("title"))
                    .body("vectors[1].scores.bm25Scores.metadataKey", contains("body", "title"))
                    .body("vectors[2].scores.bm25Scores.metadataKey", contains("body"));
            assertTrue(number(twoKeys, "vectors[1].scores.bm25Scores[1].score")
                    < number(twoKeys, "vectors[0].scores.bm25Scores[0].score"));
        } finally {
            deleteDocuments(bucket);
        }
    }

    @Test
    void aHybridQueryFusesTheRankingsOfBothSearches() {
        String bucket = "text-" + UUID.randomUUID();
        createDocuments(bucket);
        try {
            Map<String, Object> hybrid = Map.of("queryVector", Map.of("float32", List.of(1.0, 0.0)),
                    "queryTexts", List.of(LEAKING_PUMPS), "returnScores", true, "returnDistance", true);
            // Each search ranks three: pump-guide leads both, pump-faq is in both, the other two in one each.
            ValidatableResponse three = post("QueryVectors", query(bucket, with(hybrid, "topK", 3)))
                    .statusCode(200)
                    .body("distanceMetric", equalTo("cosine"))
                    .body("vectors.key", contains("pump-guide", "pump-faq", "bearing-notes"))
                    .body("vectors[0].distance", equalTo(0.0f))
                    .body("vectors[0].scores.vectorDistance", equalTo(0.0f))
                    .body("vectors[0].scores.bm25Scores.metadataKey", contains("body"))
                    .body("vectors[1].scores.bm25Scores.metadataKey", contains("body"))
                    .body("vectors[2].scores", not(hasKey("bm25Scores")));
            assertEquals(2.0 / 61, number(three, "vectors[0].scores.fused"), 1e-6);
            assertEquals(1.0 / 63 + 1.0 / 62, number(three, "vectors[1].scores.fused"), 1e-6);
            assertEquals(1.0 / 62, number(three, "vectors[2].scores.fused"), 1e-6);
            assertEquals(0.4, number(three, "vectors[1].distance"), 1e-6);
            assertEquals(0.4, number(three, "vectors[1].scores.vectorDistance"), 1e-6);
            assertEquals(0.2, number(three, "vectors[2].scores.vectorDistance"), 1e-6);

            // With four ranked, valve-manual is in both rankings and passes bearing-notes, which is in one.
            ValidatableResponse four = post("QueryVectors", query(bucket, with(hybrid, "topK", 4)))
                    .statusCode(200)
                    .body("vectors.key", contains("pump-guide", "pump-faq", "valve-manual", "bearing-notes"));
            assertEquals(1.0 / 64 + 1.0 / 63, number(four, "vectors[2].scores.fused"), 1e-6);
            assertEquals(1.0, number(four, "vectors[2].distance"), 1e-6);

            // Ranking one each, both searches find pump-guide.
            post("QueryVectors", query(bucket, with(hybrid, "topK", 1)))
                    .statusCode(200)
                    .body("vectors.key", contains("pump-guide"));

            // A vector one search ranks has that search's scores only: "rare" finds valve-manual alone, which
            // the vector search, ranking two, does not reach. The two lead a ranking each and come by key.
            Map<String, Object> rare = with(with(hybrid, "topK", 2), "queryTexts",
                    List.of(Map.of("metadataKey", "body", "text", "rare")));
            post("QueryVectors", query(bucket, rare))
                    .statusCode(200)
                    .body("vectors.key", contains("pump-guide", "valve-manual"))
                    .body("vectors[0].scores.vectorDistance", equalTo(0.0f))
                    .body("vectors[0].scores", not(hasKey("bm25Scores")))
                    .body("vectors[1]", not(hasKey("distance")))
                    .body("vectors[1].scores", not(hasKey("vectorDistance")))
                    .body("vectors[1].scores.bm25Scores.metadataKey", contains("body"));

            // The filter narrows both searches before either ranks.
            ValidatableResponse narrowed = post("QueryVectors", query(bucket, with(with(rare, "queryTexts",
                    List.of(Map.of("metadataKey", "body", "text", "rare leaks"))), "filter", Map.of("tenant", "b"))))
                    .statusCode(200)
                    .body("vectors.key", contains("valve-manual", "pump-faq"))
                    .body("vectors[1].scores", not(hasKey("bm25Scores")));
            assertEquals(1.0 / 62 + 1.0 / 61, number(narrowed, "vectors[0].scores.fused"), 1e-6);
            assertEquals(0.4, number(narrowed, "vectors[1].distance"), 1e-6);

            post("QueryVectors", query(bucket, Map.of("topK", 2, "returnScores", true,
                    "queryVector", Map.of("float32", List.of(1.0, 0.0)))))
                    .statusCode(200)
                    .body("vectors.key", contains("pump-guide", "bearing-notes"))
                    .body("vectors", everyItem(not(hasKey("scores"))));
        } finally {
            deleteDocuments(bucket);
        }
    }

    @Test
    void aQueryTextIsCheckedAndAQueryNeedsAVectorOrText() {
        String bucket = "text-" + UUID.randomUUID();
        Map<String, Object> named = Map.of("vectorBucketName", bucket, "indexName", "docs", "topK", 5);
        // No bucket of that name exists, so each 400 shows the member is checked first, as the model's check is.
        refused(post("QueryVectors", with(named, "queryTexts", List.of())), "/queryTexts",
                "Value with length 0 at '/queryTexts' failed to satisfy constraint: Member must have length "
                        + "between 1 and 10, inclusive");
        refused(post("QueryVectors", with(named, "queryTexts", List.of(LEAKING_PUMPS,
                        Map.of("metadataKey", "title")))), "/queryTexts/1/text",
                "Value at '/queryTexts/1/text' failed to satisfy constraint: Member must not be null");
        refused(post("QueryVectors", with(named, "queryTexts", List.of(
                        Map.of("metadataKey", "body", "text", "")))), "/queryTexts/0/text",
                "Value with length 0 at '/queryTexts/0/text' failed to satisfy constraint: Member must have "
                        + "length between 1 and 1024, inclusive");
        refused(post("QueryVectors", with(named, "queryTexts", List.of(
                        Map.of("metadataKey", "body", "text", "x".repeat(1025))))), "/queryTexts/0/text",
                "Value with length 1025 at '/queryTexts/0/text' failed to satisfy constraint: Member must have "
                        + "length between 1 and 1024, inclusive");
        refused(post("QueryVectors", with(named, "queryTexts", List.of(Map.of("text", "pump")))),
                "/queryTexts/0/metadataKey",
                "Value at '/queryTexts/0/metadataKey' failed to satisfy constraint: Member must not be null");
        refused(post("QueryVectors", with(named, "queryTexts", Collections.nCopies(11, LEAKING_PUMPS))),
                "/queryTexts", "Value with length 11 at '/queryTexts' failed to satisfy constraint: Member must "
                        + "have length between 1 and 10, inclusive");

        createDocuments(bucket);
        try {
            refused(post("QueryVectors", named), "Must specify queryVector, queryTexts or both");
            refused(post("QueryVectors", with(named, "queryVector", Map.of())),
                    "Must specify queryVector, queryTexts or both");
            refused(post("QueryVectors", with(named, "queryTexts", List.of(LEAKING_PUMPS, LEAKING_PUMPS))),
                    "queryTexts must not name metadata key body more than once");
            refused(post("QueryVectors", with(named, "queryTexts", List.of(
                            Map.of("metadataKey", "tenant", "text", "a")))),
                    "Metadata key tenant is not configured for full-text search");
            post("QueryVectors", with(named, "queryTexts", List.of(LEAKING_PUMPS)))
                    .statusCode(200)
                    .body("vectors[0].distance", nullValue());
        } finally {
            deleteDocuments(bucket);
        }
    }

    /** {@code request} with one more member. */
    private static Map<String, Object> with(Map<String, Object> request, String member, Object value) {
        Map<String, Object> extended = new LinkedHashMap<>(request);
        extended.put(member, value);
        return extended;
    }
}
