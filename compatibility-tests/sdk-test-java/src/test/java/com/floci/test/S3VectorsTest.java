package com.floci.test;

import org.junit.jupiter.api.*;
import software.amazon.awssdk.core.document.Document;
import software.amazon.awssdk.services.s3vectors.S3VectorsClient;
import software.amazon.awssdk.services.s3vectors.model.*;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

@DisplayName("S3 Vectors Compatibility Tests")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class S3VectorsTest {

    private static S3VectorsClient client;
    private static String bucketName;
    private static String indexName;
    private static String textIndexName;

    @BeforeAll
    static void setup() {
        client = TestFixtures.s3vectorsClient();
        bucketName = TestFixtures.uniqueName("bucket");
        indexName = TestFixtures.uniqueName("index");
        textIndexName = TestFixtures.uniqueName("text-index");
    }

    @AfterAll
    static void cleanup() {
        if (client != null) {
            try {
                client.deleteIndex(DeleteIndexRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .build());
            } catch (Exception ignored) {}
            try {
                client.deleteIndex(DeleteIndexRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(textIndexName)
                        .build());
            } catch (Exception ignored) {}
            try {
                client.deleteVectorBucket(DeleteVectorBucketRequest.builder()
                        .vectorBucketName(bucketName)
                        .build());
            } catch (Exception ignored) {}
            client.close();
        }
    }

    @Test
    @Order(1)
    void createVectorBucket() {
        CreateVectorBucketResponse response = client.createVectorBucket(
                CreateVectorBucketRequest.builder()
                        .vectorBucketName(bucketName)
                        .build()
        );
        assertThat(response.vectorBucketArn()).isNotBlank().contains("arn:" + TestFixtures.partition() + ":s3vectors:");
    }

    @Test
    @Order(2)
    void getVectorBucket() {
        GetVectorBucketResponse response = client.getVectorBucket(
                GetVectorBucketRequest.builder()
                        .vectorBucketName(bucketName)
                        .build()
        );
        assertThat(response.vectorBucket().vectorBucketName()).isEqualTo(bucketName);
        assertThat(response.vectorBucket().vectorBucketArn()).isNotBlank();
    }

    @Test
    @Order(3)
    void listVectorBuckets() {
        ListVectorBucketsResponse response = client.listVectorBuckets(
                ListVectorBucketsRequest.builder().build()
        );
        assertThat(response.vectorBuckets())
                .anyMatch(b -> bucketName.equals(b.vectorBucketName()));
    }

    @Test
    @Order(4)
    void createIndex() {
        CreateIndexResponse response = client.createIndex(
                CreateIndexRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .dimension(3)
                        .distanceMetric("cosine")
                        .dataType("float32")
                        .build()
        );
        assertThat(response.indexArn()).isNotBlank().contains("arn:" + TestFixtures.partition() + ":s3vectors:");
    }

    @Test
    @Order(5)
    void getIndex() {
        GetIndexResponse response = client.getIndex(
                GetIndexRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .build()
        );
        assertThat(response.index().indexName()).isEqualTo(indexName);
        assertThat(response.index().dimension()).isEqualTo(3);
        assertThat(response.index().distanceMetric().toString()).isEqualTo("cosine");
    }

    @Test
    @Order(6)
    void listIndexes() {
        ListIndexesResponse response = client.listIndexes(
                ListIndexesRequest.builder()
                        .vectorBucketName(bucketName)
                        .build()
        );
        assertThat(response.indexes())
                .anyMatch(i -> indexName.equals(i.indexName()));
    }

    @Test
    @Order(7)
    void putVectors() {
        PutVectorsResponse response = client.putVectors(
                PutVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .vectors(
                                PutInputVector.builder()
                                        .key("v1")
                                        .data(VectorData.builder().float32(1.0f, 0.0f, 0.0f).build())
                                        .metadata(Document.fromMap(Map.of(
                                                "label", Document.fromString("first"),
                                                "tenant", Document.fromString("tenant-a"))))
                                        .build(),
                                PutInputVector.builder()
                                        .key("v2")
                                        .data(VectorData.builder().float32(0.0f, 1.0f, 0.0f).build())
                                        .metadata(Document.fromMap(Map.of(
                                                "label", Document.fromString("second"),
                                                "tenant", Document.fromString("tenant-b"))))
                                        .build()
                        )
                        .build()
        );
        assertThat(response).isNotNull();
    }

    @Test
    @Order(8)
    void getVectors() {
        GetVectorsResponse response = client.getVectors(
                GetVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .keys("v1", "v2")
                        .returnData(true)
                        .returnMetadata(true)
                        .build()
        );
        assertThat(response.vectors()).hasSize(2);
        GetOutputVector v1 = response.vectors().stream()
                .filter(v -> "v1".equals(v.key()))
                .findFirst()
                .orElse(null);
        assertThat(v1).isNotNull();
        assertThat(v1.data().float32()).containsExactly(1.0f, 0.0f, 0.0f);
        assertThat(v1.metadata().asMap().get("label").asString()).isEqualTo("first");
    }

    @Test
    @Order(9)
    void queryVectors() {
        QueryVectorsResponse response = client.queryVectors(
                QueryVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .queryVector(VectorData.builder().float32(1.0f, 0.1f, 0.0f).build())
                        .topK(1)
                        .returnMetadata(true)
                        .returnDistance(true)
                        .build()
        );
        assertThat(response.vectors()).hasSize(1);
        QueryOutputVector res = response.vectors().get(0);
        assertThat(res.key()).isEqualTo("v1");
        assertThat(res.distance()).isNotNull();
        assertThat(res.metadata().asMap().get("label").asString()).isEqualTo("first");
    }

    @Test
    @Order(10)
    void queryVectorsWithMetadataFilter() {
        QueryVectorsResponse response = client.queryVectors(
                QueryVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .queryVector(VectorData.builder().float32(1.0f, 0.0f, 0.0f).build())
                        .topK(1)
                        .filter(Document.fromMap(Map.of("tenant", Document.fromString("tenant-b"))))
                        .returnMetadata(true)
                        .build()
        );

        assertThat(response.vectors()).singleElement().satisfies(result -> {
            assertThat(result.key()).isEqualTo("v2");
            assertThat(result.metadata().asMap().get("tenant").asString()).isEqualTo("tenant-b");
        });
    }

    @Test
    @Order(11)
    void deleteVectors() {
        client.deleteVectors(
                DeleteVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .keys("v1")
                        .build()
        );

        GetVectorsResponse response = client.getVectors(
                GetVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .keys("v1")
                        .returnData(true)
                        .build()
        );
        assertThat(response.vectors()).isEmpty();
    }

    @Test
    @Order(12)
    void testConflictException() {
        assertThatThrownBy(() -> client.createVectorBucket(
                CreateVectorBucketRequest.builder()
                        .vectorBucketName(bucketName)
                        .build()
        )).isInstanceOf(ConflictException.class);
    }

    @Test
    @Order(13)
    void testNotFoundException() {
        assertThatThrownBy(() -> client.getVectorBucket(
                GetVectorBucketRequest.builder()
                        .vectorBucketName("non-existent-bucket")
                        .build()
        )).isInstanceOf(NotFoundException.class);
    }

    @Test
    @Order(14)
    void testValidationException() {
        assertThatThrownBy(() -> client.createIndex(
                CreateIndexRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName("invalid-metric-index")
                        .dimension(3)
                        .distanceMetric("invalid_metric")
                        .dataType("float32")
                        .build()
        )).isInstanceOf(ValidationException.class);
    }

    @Test
    @Order(15)
    void newVectorBucketsAndIndexesAreEnhanced() {
        VectorBucket bucket = client.getVectorBucket(
                GetVectorBucketRequest.builder()
                        .vectorBucketName(bucketName)
                        .build()
        ).vectorBucket();
        assertThat(bucket.defaultIndexMode()).isEqualTo(IndexMode.ENHANCED);

        Index index = client.getIndex(
                GetIndexRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .build()
        ).index();
        assertThat(index.indexMode()).isEqualTo(IndexMode.ENHANCED);
    }

    @Test
    @Order(16)
    void updateIndexModeAndDefaultIndexMode() {
        client.updateIndexMode(
                UpdateIndexModeRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .indexMode(IndexMode.ENHANCED)
                        .build()
        );
        client.putVectorBucketDefaultIndexMode(
                PutVectorBucketDefaultIndexModeRequest.builder()
                        .vectorBucketName(bucketName)
                        .defaultIndexMode(IndexMode.ENHANCED)
                        .build()
        );

        // CLASSIC is only for an index of a vector bucket created before September 30, 2026.
        assertThatThrownBy(() -> client.updateIndexMode(
                UpdateIndexModeRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .indexMode(IndexMode.CLASSIC)
                        .build()
        )).isInstanceOf(ValidationException.class);
        assertThat(client.getIndex(
                GetIndexRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .build()
        ).index().indexMode()).isEqualTo(IndexMode.ENHANCED);
    }

    @Test
    @Order(17)
    void queryVectorsWithStartsWithFilter() {
        QueryVectorsResponse response = client.queryVectors(
                QueryVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .queryVector(VectorData.builder().float32(1.0f, 0.0f, 0.0f).build())
                        .topK(5)
                        .queryMode(IndexMode.ENHANCED)
                        .filter(Document.fromMap(Map.of("label",
                                Document.fromMap(Map.of("$startsWith", Document.fromString("sec"))))))
                        .build()
        );

        assertThat(response.vectors()).singleElement()
                .satisfies(result -> assertThat(result.key()).isEqualTo("v2"));

        assertThatThrownBy(() -> client.queryVectors(
                QueryVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(indexName)
                        .queryVector(VectorData.builder().float32(1.0f, 0.0f, 0.0f).build())
                        .topK(5)
                        .queryMode(IndexMode.CLASSIC)
                        .build()
        )).isInstanceOf(ValidationException.class);
    }

    @Test
    @Order(18)
    void createIndexWithTextSearchConfigurations() {
        client.createIndex(
                CreateIndexRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(textIndexName)
                        .dimension(3)
                        .distanceMetric("cosine")
                        .dataType("float32")
                        .metadataConfiguration(MetadataConfiguration.builder()
                                .textSearchConfigurations(TextSearchConfiguration.builder()
                                        .metadataKey("body")
                                        .language(LanguageCode.EN)
                                        .build())
                                .build())
                        .build()
        );

        Index index = client.getIndex(
                GetIndexRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(textIndexName)
                        .build()
        ).index();
        assertThat(index.metadataConfiguration().textSearchConfigurations()).singleElement()
                .satisfies(configuration -> {
                    assertThat(configuration.metadataKey()).isEqualTo("body");
                    assertThat(configuration.language()).isEqualTo(LanguageCode.EN);
                    assertThat(configuration.status()).isEqualTo(AnalyzerStatus.ACTIVE);
                });

        client.putVectors(
                PutVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(textIndexName)
                        .vectors(
                                PutInputVector.builder()
                                        .key("pump")
                                        .data(VectorData.builder().float32(1.0f, 0.0f, 0.0f).build())
                                        .metadata(Document.fromMap(Map.of(
                                                "body", Document.fromString("Replace the leaking pump seals"))))
                                        .build(),
                                PutInputVector.builder()
                                        .key("bearing")
                                        .data(VectorData.builder().float32(0.0f, 1.0f, 0.0f).build())
                                        .metadata(Document.fromMap(Map.of(
                                                "body", Document.fromString("Bearing noise"))))
                                        .build()
                        )
                        .build()
        );
    }

    @Test
    @Order(19)
    void queryVectorsWithFullTextSearch() {
        QueryVectorsResponse response = client.queryVectors(
                QueryVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(textIndexName)
                        .queryTexts(QueryText.builder().metadataKey("body").text("pumps").build())
                        .topK(5)
                        .returnScores(true)
                        .build()
        );

        assertThat(response.vectors()).singleElement().satisfies(result -> {
            assertThat(result.key()).isEqualTo("pump");
            assertThat(result.scores().fused()).isNull();
            assertThat(result.scores().bm25Scores()).singleElement().satisfies(score -> {
                assertThat(score.metadataKey()).isEqualTo("body");
                assertThat(score.score()).isPositive();
            });
        });
    }

    @Test
    @Order(20)
    void queryVectorsWithHybridSearch() {
        QueryVectorsResponse response = client.queryVectors(
                QueryVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(textIndexName)
                        .queryVector(VectorData.builder().float32(0.0f, 1.0f, 0.0f).build())
                        .queryTexts(QueryText.builder().metadataKey("body").text("pumps").build())
                        .topK(2)
                        .returnScores(true)
                        .returnDistance(true)
                        .build()
        );

        // "pump" is in both rankings, "bearing" only in the vector search's, which it leads.
        assertThat(response.vectors()).extracting(QueryOutputVector::key).containsExactly("pump", "bearing");
        QueryOutputVector inBoth = response.vectors().get(0);
        QueryOutputVector byVectorOnly = response.vectors().get(1);
        assertThat(inBoth.scores().fused()).isGreaterThan(byVectorOnly.scores().fused());
        assertThat(inBoth.scores().vectorDistance()).isNotNull();
        assertThat(inBoth.scores().bm25Scores()).isNotEmpty();
        assertThat(byVectorOnly.scores().bm25Scores()).isEmpty();
        assertThat(byVectorOnly.distance()).isNotNull();
    }

    @Test
    @Order(21)
    void queryVectorsWithUnsearchableKeyIsRejected() {
        assertThatThrownBy(() -> client.queryVectors(
                QueryVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(textIndexName)
                        .queryTexts(QueryText.builder().metadataKey("title").text("pumps").build())
                        .topK(5)
                        .build()
        )).isInstanceOf(ValidationException.class);
    }

    @Test
    @Order(22)
    void updateMetadataConfigurationDeletesATextSearchConfiguration() {
        UpdateMetadataConfigurationResponse response = client.updateMetadataConfiguration(
                UpdateMetadataConfigurationRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(textIndexName)
                        .delete(MetadataConfigurationDelete.builder()
                                .textSearchConfigurations(TextSearchConfigurationKey.builder()
                                        .metadataKey("body")
                                        .build())
                                .build())
                        .build()
        );
        assertThat(response.indexArn()).contains(textIndexName);

        assertThatThrownBy(() -> client.queryVectors(
                QueryVectorsRequest.builder()
                        .vectorBucketName(bucketName)
                        .indexName(textIndexName)
                        .queryTexts(QueryText.builder().metadataKey("body").text("pumps").build())
                        .topK(5)
                        .build()
        )).isInstanceOf(ValidationException.class);
    }
}
