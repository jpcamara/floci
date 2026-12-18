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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

/** A vector bucket's default index mode, an index's own, and the mode a query is read in. */
@QuarkusTest
class S3VectorsIndexModeIntegrationTest {

    private static final String REGION = "us-east-1";
    private static final Instant BEFORE_ENHANCED_BY_DEFAULT = Instant.parse("2026-09-29T23:59:59Z");
    private static final String CLASSIC_REFUSED =
            "CLASSIC index mode is only supported for vector buckets created before September 30, 2026";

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

    private static Map<String, Object> index(String bucket, String name) {
        return Map.of("vectorBucketName", bucket, "indexName", name, "dataType", "float32", "dimension", 2,
                "distanceMetric", "cosine");
    }

    private static Map<String, Object> query(String bucket, String name, Map<String, Object> filter,
                                             String queryMode) {
        Map<String, Object> request = new LinkedHashMap<>(Map.of("vectorBucketName", bucket,
                "indexName", name, "topK", 10, "queryVector", Map.of("float32", List.of(1.0, 0.0)),
                "filter", filter));
        if (queryMode != null) {
            request.put("queryMode", queryMode);
        }
        return request;
    }

    /** Stores {@code name} as a vector bucket made before new vector buckets made ENHANCED indexes. */
    private void storeAsCreatedBeforeEnhancedByDefault(String name) throws Exception {
        ObjectNode stored = mapper.valueToTree(service.getVectorBucket(name, REGION));
        stored.remove("defaultIndexMode");
        VectorBucket older = mapper.treeToValue(stored, VectorBucket.class);
        older.setCreationTime(BEFORE_ENHANCED_BY_DEFAULT);
        AccountAwareStorageBackend<VectorBucket> store = factory.create("s3vectors", "s3vectors.json",
                new TypeReference<Map<String, VectorBucket>>() {});
        store.put(REGION + "::" + name, older);
    }

    @Test
    void aNewVectorBucketMakesEnhancedIndexesAndRefusesClassic() {
        String bucket = "mode-" + UUID.randomUUID();
        post("CreateVectorBucket", Map.of("vectorBucketName", bucket)).statusCode(200);
        try {
            post("GetVectorBucket", Map.of("vectorBucketName", bucket))
                    .statusCode(200)
                    .body("vectorBucket.defaultIndexMode", equalTo("ENHANCED"));
            post("CreateIndex", index(bucket, "idx")).statusCode(200);
            try {
                post("GetIndex", Map.of("vectorBucketName", bucket, "indexName", "idx"))
                        .statusCode(200)
                        .body("index.indexMode", equalTo("ENHANCED"));

                post("UpdateIndexMode", Map.of("vectorBucketName", bucket, "indexName", "idx",
                        "indexMode", "ENHANCED"))
                        .statusCode(200)
                        .body(equalTo("{}"));
                post("UpdateIndexMode", Map.of("vectorBucketName", bucket, "indexName", "idx",
                        "indexMode", "CLASSIC"))
                        .statusCode(400)
                        .body("__type", equalTo("ValidationException"))
                        .body("message", equalTo(CLASSIC_REFUSED));
                post("PutVectorBucketDefaultIndexMode", Map.of("vectorBucketName", bucket,
                        "defaultIndexMode", "CLASSIC"))
                        .statusCode(400)
                        .body("__type", equalTo("ValidationException"))
                        .body("message", equalTo(CLASSIC_REFUSED));
                post("PutVectorBucketDefaultIndexMode", Map.of("vectorBucketName", bucket,
                        "defaultIndexMode", "ENHANCED"))
                        .statusCode(200)
                        .body(equalTo("{}"));
                post("GetIndex", Map.of("vectorBucketName", bucket, "indexName", "idx"))
                        .body("index.indexMode", equalTo("ENHANCED"));

                post("PutVectors", Map.of("vectorBucketName", bucket, "indexName", "idx", "vectors", List.of(
                        Map.of("key", "guide", "data", Map.of("float32", List.of(1.0, 0.0)),
                                "metadata", Map.of("title", "Maintenance guide")),
                        Map.of("key", "notes", "data", Map.of("float32", List.of(0.0, 1.0)),
                                "metadata", Map.of("title", "Release notes"))))).statusCode(200);
                post("QueryVectors", query(bucket, "idx", Map.of("title", Map.of("$startsWith", "Maint")), null))
                        .statusCode(200)
                        .body("vectors.key", contains("guide"));
                post("QueryVectors", query(bucket, "idx", Map.of("title", "Release notes"), "CLASSIC"))
                        .statusCode(400)
                        .body("__type", equalTo("ValidationException"))
                        .body("message", equalTo("queryMode CLASSIC is not supported for an index in ENHANCED mode"));
            } finally {
                post("DeleteIndex", Map.of("vectorBucketName", bucket, "indexName", "idx")).statusCode(200);
            }
        } finally {
            post("DeleteVectorBucket", Map.of("vectorBucketName", bucket)).statusCode(200);
        }
    }

    @Test
    void aVectorBucketCreatedBeforeEnhancedByDefaultIsClassicAndItsModesCanBeSet() throws Exception {
        String bucket = "mode-" + UUID.randomUUID();
        post("CreateVectorBucket", Map.of("vectorBucketName", bucket)).statusCode(200);
        try {
            storeAsCreatedBeforeEnhancedByDefault(bucket);
            String bucketArn = post("GetVectorBucket", Map.of("vectorBucketName", bucket))
                    .statusCode(200)
                    .body("vectorBucket.defaultIndexMode", equalTo("CLASSIC"))
                    .extract().path("vectorBucket.vectorBucketArn");
            String indexArn = post("CreateIndex", index(bucket, "classic")).statusCode(200)
                    .extract().path("indexArn");
            post("GetIndex", Map.of("indexArn", indexArn))
                    .statusCode(200)
                    .body("index.indexMode", equalTo("CLASSIC"));

            post("PutVectors", Map.of("indexArn", indexArn, "vectors", List.of(
                    Map.of("key", "guide", "data", Map.of("float32", List.of(1.0, 0.0)),
                            "metadata", Map.of("title", "Maintenance guide"))))).statusCode(200);
            Map<String, Object> startsWith = Map.of("title", Map.of("$startsWith", "Maint"));
            post("QueryVectors", query(bucket, "classic", startsWith, null))
                    .statusCode(400)
                    .body("__type", equalTo("ValidationException"))
                    .body("message", equalTo("$startsWith requires an ENHANCED index or queryMode ENHANCED."));
            post("QueryVectors", query(bucket, "classic", startsWith, "CLASSIC")).statusCode(400);
            post("QueryVectors", query(bucket, "classic", startsWith, "ENHANCED"))
                    .statusCode(200)
                    .body("vectors.key", contains("guide"));
            post("GetIndex", Map.of("indexArn", indexArn)).body("index.indexMode", equalTo("CLASSIC"));

            // The bucket's default is taken by the indexes created after it is set, not by the ones it holds.
            post("PutVectorBucketDefaultIndexMode", Map.of("vectorBucketArn", bucketArn,
                    "defaultIndexMode", "ENHANCED")).statusCode(200);
            post("GetVectorBucket", Map.of("vectorBucketName", bucket))
                    .body("vectorBucket.defaultIndexMode", equalTo("ENHANCED"));
            post("CreateIndex", index(bucket, "enhanced")).statusCode(200);
            post("GetIndex", Map.of("vectorBucketName", bucket, "indexName", "enhanced"))
                    .body("index.indexMode", equalTo("ENHANCED"));
            post("GetIndex", Map.of("indexArn", indexArn)).body("index.indexMode", equalTo("CLASSIC"));

            // An index's own mode changes in place and back, leaving the bucket's default and the other index.
            post("UpdateIndexMode", Map.of("indexArn", indexArn, "indexMode", "ENHANCED")).statusCode(200);
            post("GetIndex", Map.of("indexArn", indexArn)).body("index.indexMode", equalTo("ENHANCED"));
            post("QueryVectors", query(bucket, "classic", startsWith, null))
                    .statusCode(200)
                    .body("vectors.key", contains("guide"));
            post("UpdateIndexMode", Map.of("vectorBucketName", bucket, "indexName", "enhanced",
                    "indexMode", "CLASSIC")).statusCode(200);
            post("GetIndex", Map.of("vectorBucketName", bucket, "indexName", "enhanced"))
                    .body("index.indexMode", equalTo("CLASSIC"));
            post("GetIndex", Map.of("indexArn", indexArn)).body("index.indexMode", equalTo("ENHANCED"));
            post("PutVectorBucketDefaultIndexMode", Map.of("vectorBucketName", bucket,
                    "defaultIndexMode", "CLASSIC")).statusCode(200);
            post("GetVectorBucket", Map.of("vectorBucketName", bucket))
                    .body("vectorBucket.defaultIndexMode", equalTo("CLASSIC"));
        } finally {
            post("DeleteIndex", Map.of("vectorBucketName", bucket, "indexName", "classic"));
            post("DeleteIndex", Map.of("vectorBucketName", bucket, "indexName", "enhanced"));
            post("DeleteVectorBucket", Map.of("vectorBucketName", bucket)).statusCode(200);
        }
    }

    @Test
    void anIndexModeIsCheckedBeforeItsBucketOrIndexIsLookedFor() {
        String bucket = "mode-" + UUID.randomUUID();
        String allowed = "Member must satisfy enum value set: [CLASSIC, ENHANCED]";
        // No bucket of that name exists, so each 400 shows the mode is checked first, as the model's check is.
        refused(post("UpdateIndexMode", Map.of("vectorBucketName", bucket, "indexName", "idx")), "/indexMode",
                "Value at '/indexMode' failed to satisfy constraint: Member must not be null");
        refused(post("UpdateIndexMode", Map.of("vectorBucketName", bucket, "indexName", "idx",
                "indexMode", "enhanced")), "/indexMode",
                "Value at '/indexMode' failed to satisfy constraint: " + allowed);
        refused(post("PutVectorBucketDefaultIndexMode", Map.of("vectorBucketName", bucket)), "/defaultIndexMode",
                "Value at '/defaultIndexMode' failed to satisfy constraint: Member must not be null");
        refused(post("PutVectorBucketDefaultIndexMode", Map.of("vectorBucketName", bucket,
                "defaultIndexMode", "FAST")), "/defaultIndexMode",
                "Value at '/defaultIndexMode' failed to satisfy constraint: " + allowed);
        refused(post("QueryVectors", query(bucket, "idx", Map.of("title", "x"), "FAST")), "/queryMode",
                "Value at '/queryMode' failed to satisfy constraint: " + allowed);

        post("UpdateIndexMode", Map.of("vectorBucketName", bucket, "indexName", "idx", "indexMode", "ENHANCED"))
                .statusCode(404)
                .body("__type", equalTo("NotFoundException"))
                .body("message", equalTo("The specified vector bucket could not be found"));
        post("PutVectorBucketDefaultIndexMode", Map.of("vectorBucketName", bucket, "defaultIndexMode", "ENHANCED"))
                .statusCode(404)
                .body("__type", equalTo("NotFoundException"))
                .body("message", equalTo("The specified vector bucket could not be found"));
        post("CreateVectorBucket", Map.of("vectorBucketName", bucket)).statusCode(200);
        try {
            post("UpdateIndexMode", Map.of("vectorBucketName", bucket, "indexName", "idx",
                    "indexMode", "ENHANCED"))
                    .statusCode(404)
                    .body("__type", equalTo("NotFoundException"))
                    .body("message", equalTo("The specified index could not be found"));
            post("UpdateIndexMode", Map.of("vectorBucketName", bucket, "indexMode", "ENHANCED"))
                    .statusCode(400)
                    .body("message", equalTo("Must specify either indexArn or both vectorBucketName and indexName"));
            post("PutVectorBucketDefaultIndexMode", Map.of("defaultIndexMode", "ENHANCED"))
                    .statusCode(400)
                    .body("message", equalTo("Must specify either vectorBucketName or vectorBucketArn but not both"));
        } finally {
            post("DeleteVectorBucket", Map.of("vectorBucketName", bucket)).statusCode(200);
        }
    }
}
