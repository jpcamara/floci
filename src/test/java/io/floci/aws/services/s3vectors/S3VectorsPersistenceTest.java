package io.floci.aws.services.s3vectors;

import io.floci.aws.core.common.RegionResolver;
import io.floci.aws.core.storage.AccountAwareStorageBackend;
import io.floci.aws.core.storage.StorageFactory;
import io.floci.aws.services.s3vectors.model.TextSearchConfiguration;
import io.floci.aws.services.s3vectors.model.VectorBucket;
import io.floci.aws.services.s3vectors.model.VectorData;
import io.floci.aws.services.s3vectors.model.VectorIndex;
import io.floci.aws.testing.StorageTestBackends;
import io.floci.core.storage.StorageBackend;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class S3VectorsPersistenceTest {
    private static final String REGION = "us-east-1";
    private static final String ACCOUNT = "000000000000";
    private static final String KEY = ACCOUNT + "/" + REGION + "::legacy";
    private static final Map<String, String> DEFAULT_ENCRYPTION = Map.of("sseType", "AES256");
    private static final Instant KNOWN_TIME = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant MIGRATION_TIME = Instant.parse("2026-02-01T00:00:00Z");

    @ParameterizedTest
    @ValueSource(strings = {"persistent", "hybrid", "wal"})
    void resourceTagChangesSurviveStorageReload(String mode, @TempDir Path directory) {
        Path snapshot = directory.resolve("s3vectors.json");
        String bucketArn;
        String indexArn;
        StorageBackend<String, VectorBucket> first = open(mode, snapshot);
        try {
            S3VectorsService service = service(first, Clock.fixed(KNOWN_TIME, ZoneOffset.UTC));
            bucketArn = service.createVectorBucket("bucket", null, Map.of("remove", "old"), REGION).getVectorBucketArn();
            indexArn = service.createIndex("bucket", "index", 2, "float32", "euclidean", List.of(),
                    null, Map.of("remove", "old"), REGION).getIndexArn();
            for (String arn : List.of(bucketArn, indexArn)) {
                service.tagResource(arn, Map.of("persisted", "value"), REGION);
                service.untagResource(arn, List.of("remove"), REGION);
            }
        } finally {
            StorageTestBackends.close(first);
        }
        StorageBackend<String, VectorBucket> second = open(mode, snapshot);
        try {
            S3VectorsService restarted = service(second, Clock.fixed(MIGRATION_TIME, ZoneOffset.UTC));
            assertEquals(Map.of("persisted", "value"), restarted.listTagsForResource(bucketArn, REGION));
            assertEquals(Map.of("persisted", "value"), restarted.listTagsForResource(indexArn, REGION));
        } finally {
            StorageTestBackends.close(second);
        }
    }

    /** The day a vector bucket was created, not the day of a later request, decides whether CLASSIC is taken. */
    @ParameterizedTest
    @ValueSource(strings = {"persistent", "hybrid", "wal"})
    void indexModeChangesSurviveStorageReload(String mode, @TempDir Path directory) {
        Path snapshot = directory.resolve("s3vectors.json");
        StorageBackend<String, VectorBucket> first = open(mode, snapshot);
        try {
            S3VectorsService service = service(first, Clock.fixed(KNOWN_TIME, ZoneOffset.UTC));
            service.createVectorBucket("bucket", null, REGION);
            service.createIndex("bucket", "classic", 2, "float32", "euclidean", List.of(), REGION);
            service.createIndex("bucket", "updated", 2, "float32", "euclidean", List.of(), REGION);
            service.updateIndexMode("bucket", "updated", "ENHANCED", REGION);
            service.putVectorBucketDefaultIndexMode("bucket", "ENHANCED", REGION);
        } finally {
            StorageTestBackends.close(first);
        }
        StorageBackend<String, VectorBucket> second = open(mode, snapshot);
        try {
            S3VectorsService restarted = service(second,
                    Clock.fixed(S3VectorsService.ENHANCED_BY_DEFAULT_SINCE.plusSeconds(86_400), ZoneOffset.UTC));
            assertEquals("ENHANCED", restarted.getVectorBucket("bucket", REGION).getDefaultIndexMode());
            assertEquals("CLASSIC", restarted.getIndex("bucket", "classic", REGION).getIndexMode());
            assertEquals("ENHANCED", restarted.getIndex("bucket", "updated", REGION).getIndexMode());
            restarted.updateIndexMode("bucket", "updated", "CLASSIC", REGION);
            assertEquals("CLASSIC", restarted.getIndex("bucket", "updated", REGION).getIndexMode());
        } finally {
            StorageTestBackends.close(second);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"persistent", "hybrid", "wal"})
    void textSearchConfigurationsSurviveStorageReload(String mode, @TempDir Path directory) {
        Path snapshot = directory.resolve("s3vectors.json");
        Clock clock = Clock.fixed(S3VectorsService.ENHANCED_BY_DEFAULT_SINCE, ZoneOffset.UTC);
        StorageBackend<String, VectorBucket> first = open(mode, snapshot);
        try {
            S3VectorsService service = service(first, clock);
            service.createVectorBucket("bucket", null, REGION);
            service.createIndex("bucket", "index", 2, "float32", "euclidean", List.of("body"),
                    List.of(new TextSearchConfiguration("body", "en", null)), null, Map.of(), REGION);
            service.updateMetadataConfiguration("bucket", "index",
                    List.of(new TextSearchConfiguration("title", null, null)), null, REGION);
            service.putVectors("bucket", "index", List.of(
                    new VectorData("guide", List.of(1.0f, 0.0f), Map.of("title", "Guide", "body", "Running pumps")),
                    new VectorData("notes", List.of(0.0f, 1.0f), Map.of("title", "Notes", "body", "Idle"))), REGION);
        } finally {
            StorageTestBackends.close(first);
        }
        StorageBackend<String, VectorBucket> second = open(mode, snapshot);
        try {
            S3VectorsService restarted = service(second, clock);
            List<TextSearchConfiguration> configurations =
                    restarted.getIndex("bucket", "index", REGION).getTextSearchConfigurations();
            assertEquals(List.of("body", "title"),
                    configurations.stream().map(TextSearchConfiguration::getMetadataKey).toList());
            assertEquals("en", configurations.getFirst().getLanguage());
            assertNull(configurations.getLast().getLanguage());
            assertEquals(List.of("ACTIVE", "ACTIVE"),
                    configurations.stream().map(TextSearchConfiguration::getStatus).toList());
            assertEquals(List.of("guide"), restarted.queryVectors("bucket", "index", null,
                            List.of(new S3VectorsService.QueryText("body", "the pump runs")), null, null, 5, REGION)
                    .stream().map(result -> result.getVector().getKey()).toList());
        } finally {
            StorageTestBackends.close(second);
        }
    }

    @ParameterizedTest
    @CsvSource({"persistent,false", "persistent,true", "hybrid,false", "hybrid,true", "wal,false", "wal,true"})
    void legacyMetadataIsSavedOnceAndSurvivesReload(String mode, boolean listFirst, @TempDir Path directory)
            throws Exception {
        Path snapshot = directory.resolve("s3vectors.json");
        Files.writeString(snapshot, """
                {
                  "000000000000/us-east-1::legacy": {
                    "vectorBucketName": "legacy",
                    "encryptionConfiguration": null,
                    "indexes": {
                      "old": {"indexName": "old", "dimension": 1, "dataType": "float32", "distanceMetric": "cosine"},
                      "configured": {
                        "indexName": "configured",
                        "creationTime": "2026-01-01T00:00:00Z",
                        "encryptionConfiguration": {"sseType": "aws:kms", "kmsKeyArn": "key"}
                      }
                    }
                  }
                }
                """);
        StorageBackend<String, VectorBucket> first = open(mode, snapshot);
        try {
            VectorBucket legacy = first.get(KEY).orElseThrow();
            assertNull(legacy.getCreationTime());
            assertNull(legacy.getIndexes().get("old").getCreationTime());
            S3VectorsService service = service(first, Clock.fixed(MIGRATION_TIME, ZoneOffset.UTC));
            VectorBucket bucket = listFirst ? service.listVectorBuckets(REGION).getFirst()
                    : service.getVectorBucket("legacy", REGION);
            VectorIndex index = service.getIndex("legacy", "old", REGION);
            assertEquals(MIGRATION_TIME, bucket.getCreationTime());
            assertEquals(MIGRATION_TIME, index.getCreationTime());
            assertEquals(DEFAULT_ENCRYPTION, bucket.getEncryptionConfiguration());
            assertEquals(DEFAULT_ENCRYPTION, index.getEncryptionConfiguration());
            assertEquals("CLASSIC", bucket.getDefaultIndexMode());
            assertEquals("CLASSIC", index.getIndexMode());
            assertEquals("CLASSIC", bucket.getIndexes().get("configured").getIndexMode());
            assertEquals(KNOWN_TIME, bucket.getIndexes().get("configured").getCreationTime());
            assertEquals(Map.of("sseType", "aws:kms", "kmsKeyArn", "key"),
                    bucket.getIndexes().get("configured").getEncryptionConfiguration());
            assertEquals(MIGRATION_TIME, service.listVectorBuckets(REGION).getFirst().getCreationTime());
            assertEquals(MIGRATION_TIME, service.listIndexes("legacy", REGION).stream()
                    .filter(item -> "old".equals(item.getIndexName())).findFirst().orElseThrow().getCreationTime());
            verify(first, times(1)).put(eq(KEY), any());

            VectorIndex created = service.createIndex("legacy", "new", 1, "float32", "cosine", List.of(), REGION);
            assertEquals(DEFAULT_ENCRYPTION, created.getEncryptionConfiguration());
            assertEquals(MIGRATION_TIME, created.getCreationTime());
            assertEquals("CLASSIC", created.getIndexMode());
        } finally {
            StorageTestBackends.close(first);
        }

        StorageBackend<String, VectorBucket> second = open(mode, snapshot);
        try {
            VectorBucket stored = second.get(KEY).orElseThrow();
            assertEquals(MIGRATION_TIME, stored.getCreationTime());
            assertEquals(MIGRATION_TIME, stored.getIndexes().get("old").getCreationTime());
            assertEquals(DEFAULT_ENCRYPTION, stored.getEncryptionConfiguration());
            assertEquals("CLASSIC", stored.getDefaultIndexMode());
            assertEquals("CLASSIC", stored.getIndexes().get("old").getIndexMode());
            S3VectorsService restarted = service(second, Clock.fixed(MIGRATION_TIME.plusSeconds(86_400), ZoneOffset.UTC));
            assertEquals(MIGRATION_TIME, restarted.getVectorBucket("legacy", REGION).getCreationTime());
            assertEquals(MIGRATION_TIME, restarted.listVectorBuckets(REGION).getFirst().getCreationTime());
            assertEquals(MIGRATION_TIME, restarted.getIndex("legacy", "old", REGION).getCreationTime());
            assertEquals(MIGRATION_TIME, restarted.getIndex("legacy", "new", REGION).getCreationTime());
            assertEquals(KNOWN_TIME, restarted.getIndex("legacy", "configured", REGION).getCreationTime());
            assertEquals(DEFAULT_ENCRYPTION, restarted.getIndex("legacy", "new", REGION).getEncryptionConfiguration());
            assertEquals(3, restarted.listIndexes("legacy", REGION).size());
            verify(second, never()).put(anyString(), any());
        } finally {
            StorageTestBackends.close(second);
        }
    }

    private static S3VectorsService service(StorageBackend<String, VectorBucket> backend, Clock clock) {
        StorageFactory factory = mock(StorageFactory.class);
        when(factory.<VectorBucket>create(anyString(), anyString(), any()))
                .thenReturn(new AccountAwareStorageBackend<>(backend, null, ACCOUNT));
        return new S3VectorsService(factory, new RegionResolver(REGION, ACCOUNT), clock);
    }

    private static StorageBackend<String, VectorBucket> open(String mode, Path snapshot) {
        TypeReference<Map<String, VectorBucket>> type = new TypeReference<>() {};
        StorageBackend<String, VectorBucket> backend = spy(StorageTestBackends.create(
                mode, snapshot, snapshot.resolveSibling("s3vectors.wal"), type, 60_000));
        backend.load();
        return backend;
    }
}
