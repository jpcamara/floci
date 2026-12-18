package io.floci.aws.services.s3vectors;

import io.floci.aws.core.common.AwsException;
import io.floci.aws.core.common.JacksonConfig;
import io.floci.aws.core.common.RegionResolver;
import io.floci.aws.core.storage.AccountAwareStorageBackend;
import io.floci.aws.core.storage.StorageFactory;
import io.floci.aws.services.s3vectors.model.TextSearchConfiguration;
import io.floci.aws.services.s3vectors.model.VectorBucket;
import io.floci.aws.services.s3vectors.model.VectorData;
import io.floci.aws.services.s3vectors.model.VectorIndex;
import io.floci.aws.testing.InMemoryStorageFactory;
import io.floci.core.storage.InMemoryStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class S3VectorsServiceTest {

    private static final String REGION = "us-east-1";
    private static final Instant CREATION_TIME = Instant.parse("2026-02-01T00:00:00Z");
    private S3VectorsService service;

    @BeforeEach
    void setUp() {
        StorageFactory factory = inMemoryFactory();
        service = new S3VectorsService(factory, new RegionResolver(REGION, "000000000000"),
                Clock.fixed(CREATION_TIME, ZoneOffset.UTC));
    }

    private static StorageFactory inMemoryFactory() {
        return new StorageFactory(null, null) {
            @Override
            public <V> AccountAwareStorageBackend<V> create(String serviceName, String fileName,
                                                            TypeReference<Map<String, V>> typeReference) {
                return AccountAwareStorageBackend.inMemory("000000000000");
            }
        };
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, 1001})
    void listVectorsRejectsOutOfRangeMaxResults(int maxResults) {
        service.createVectorBucket("bucket", null, REGION);
        service.createIndex("bucket", "index", 2, "float32", "euclidean", List.of(), REGION);

        AwsException error = assertThrows(AwsException.class,
                () -> service.listVectors("bucket", "index", null, maxResults, null, REGION));
        assertEquals("ValidationException", error.getErrorCode());
        assertEquals(400, error.getHttpStatus());
    }

    @Test
    void listVectorsDefaultsToFiveHundredAndAcceptsOneThousand() {
        service.createVectorBucket("bucket", null, REGION);
        service.createIndex("bucket", "index", 2, "float32", "euclidean", List.of(), REGION);
        List<VectorData> vectors = new ArrayList<>();
        for (int i = 0; i < 501; i++) {
            vectors.add(new VectorData("key-%03d".formatted(i), List.of(1.0f, 0.0f), Map.of()));
        }
        service.putVectors("bucket", "index", vectors, REGION);

        S3VectorsService.ListVectorsResult first = service.listVectors("bucket", "index", null, null, null, REGION);
        assertEquals(500, first.vectors().size());
        assertNotNull(first.nextToken());
        S3VectorsService.ListVectorsResult second =
                service.listVectors("bucket", "index", null, null, first.nextToken(), REGION);
        assertEquals(1, second.vectors().size());
        assertNull(second.nextToken());

        S3VectorsService.ListVectorsResult upperBound =
                service.listVectors("bucket", "index", null, 1000, null, REGION);
        assertEquals(501, upperBound.vectors().size());
        assertNull(upperBound.nextToken());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void invalidTagsAreRejectedBeforeCreatingOrReplacingResources(boolean index) {
        VectorBucket bucket = service.createVectorBucket("bucket", null, Map.of("original", "value"), REGION);
        VectorIndex vectorIndex = service.createIndex("bucket", "index", 2, "float32", "euclidean", List.of(),
                null, Map.of("original", "value"), REGION);
        String arn = index ? vectorIndex.getIndexArn() : bucket.getVectorBucketArn();
        for (Map<String, String> tags : List.of(
                Map.of("", "value"), Map.of("invalid!", "value"), Map.of("aws:reserved", "value"),
                Map.of("x".repeat(129), "value"), Map.of("key", "x".repeat(257)),
                Map.of("key", "invalid!"), numberedTags(51))) {
            AwsException createError = assertThrows(AwsException.class, () -> {
                if (index) {
                    service.createIndex("bucket", "new-index", 2, "float32", "euclidean", List.of(), null, tags, REGION);
                } else {
                    service.createVectorBucket("new-bucket", null, tags, REGION);
                }
            });
            assertEquals("ValidationException", createError.getErrorCode());
            assertEquals(1, service.listVectorBuckets(REGION).size());
            assertEquals(1, service.listIndexes("bucket", REGION).size());
            AwsException replaceError = assertThrows(AwsException.class, () -> {
                if (index) {
                    service.replaceIndexTags("bucket", "index", tags, REGION);
                } else {
                    service.replaceBucketTags("bucket", tags, REGION);
                }
            });
            assertEquals("ValidationException", replaceError.getErrorCode());
            assertEquals(Map.of("original", "value"), service.listTagsForResource(arn, REGION));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void legacyOverLimitTagsCanBeRemovedBeforeFurtherUpdates(boolean index) {
        VectorBucket bucket = service.createVectorBucket("bucket", null, REGION);
        VectorIndex vectorIndex = service.createIndex("bucket", "index", 2, "float32", "euclidean", List.of(), REGION);
        // Seed an old stored record that predates tag validation.
        if (index) {
            vectorIndex.setTags(numberedTags(52));
        } else {
            bucket.setTags(numberedTags(52));
        }
        String arn = index ? vectorIndex.getIndexArn() : bucket.getVectorBucketArn();
        assertEquals(52, service.listTagsForResource(arn, REGION).size());
        assertEquals("ValidationException", assertThrows(AwsException.class,
                () -> service.tagResource(arn, Map.of("key0", "changed"), REGION)).getErrorCode());
        assertEquals("value", service.listTagsForResource(arn, REGION).get("key0"));
        service.untagResource(arn, List.of("key51"), REGION);
        assertEquals(51, service.listTagsForResource(arn, REGION).size());
        service.untagResource(arn, List.of("key50"), REGION);
        service.tagResource(arn, Map.of("key0", "changed"), REGION);
        assertEquals(50, service.listTagsForResource(arn, REGION).size());
        assertEquals("changed", service.listTagsForResource(arn, REGION).get("key0"));
    }

    private static Map<String, String> numberedTags(int count) {
        Map<String, String> tags = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            tags.put("key" + i, "value");
        }
        return tags;
    }

    /**
     * IAM's lookup reads the tags of the vector bucket or the index the ARN names, an index's own and not its bucket's,
     * as a replace leaves them, and nothing for another account's, another Region's or an unknown one.
     */
    @Test
    void storedTagsAreTheTagsOfTheBucketOrTheIndexTheArnNames() {
        VectorBucket bucket = service.createVectorBucket("bucket", null, Map.of("team", "data"), REGION);
        VectorIndex index = service.createIndex("bucket", "index", 3, "float32", "cosine", List.of(), null,
                Map.of("team", "web"), REGION);
        service.replaceIndexTags("bucket", "index", Map.of("team", "ops"), REGION);
        String bucketArn = bucket.getVectorBucketArn();
        String indexArn = index.getIndexArn();

        assertEquals("s3vectors", service.namespace());
        assertEquals(Map.of("team", "data"), service.storedTags(bucketArn));
        assertEquals(Map.of("team", "ops"), service.storedTags(indexArn));
        assertTrue(service.storedTags(bucketArn.replace("000000000000", "111122223333")).isEmpty());
        assertTrue(service.storedTags(indexArn.replace(REGION, "us-west-2")).isEmpty());
        assertTrue(service.storedTags(bucketArn + "/index/missing").isEmpty());
        assertTrue(service.storedTags(bucketArn.replace("bucket/bucket", "bucket/missing")).isEmpty());
        assertTrue(service.storedTags("arn:aws:s3:::bucket").isEmpty());
    }

    /** A bucket stored before storage was account-aware is read in place: the lookup migrates nothing. */
    @Test
    void storedTagsReadAPreAccountAwareBucketInPlace() {
        InMemoryStorage<String, VectorBucket> raw = new InMemoryStorage<>();
        S3VectorsService legacyState = new S3VectorsService(
                new InMemoryStorageFactory("000000000000").withStore("s3vectors.json", raw),
                new RegionResolver(REGION, "000000000000"), Clock.fixed(CREATION_TIME, ZoneOffset.UTC));
        VectorBucket legacy = new VectorBucket("legacy", "arn:aws:s3vectors:us-east-1:000000000000:bucket/legacy",
                Map.of("sseType", "AES256"));
        legacy.setTags(Map.of("team", "data"));
        raw.put(REGION + "::legacy", legacy);

        assertEquals(Map.of("team", "data"), legacyState.storedTags(legacy.getVectorBucketArn()));
        assertEquals(Set.of(REGION + "::legacy"), raw.keys());
    }

    /**
     * A bucket and an index an older Floci stored under names S3 Vectors' rules refuse, which the create calls now
     * refuse too, stay reachable by those names and by their ARNs in the calls that read a name as given.
     */
    @Test
    void aBucketAndAnIndexStoredUnderNamesTheRulesRefuseStayReachable() {
        String bucketArn = "arn:aws:s3vectors:us-east-1:000000000000:bucket/Legacy_Bucket";
        VectorBucket legacy = new VectorBucket("Legacy_Bucket", bucketArn, Map.of("sseType", "AES256"));
        legacy.setCreationTime(CREATION_TIME);
        legacy.getIndexes().put("My_Index",
                new VectorIndex("My_Index", bucketArn + "/index/My_Index", "Legacy_Bucket", 2, "float32", "cosine"));
        S3VectorsService upgraded = storing(legacy);

        assertEquals(new S3VectorsService.ResolvedBucket("Legacy_Bucket", REGION, null),
                upgraded.bucketTarget("Legacy_Bucket", null, REGION));
        assertEquals(new S3VectorsService.ResolvedBucket("Legacy_Bucket", REGION, "000000000000"),
                upgraded.bucketTarget(null, bucketArn, REGION));
        assertEquals(new S3VectorsService.ResolvedIndex("Legacy_Bucket", "My_Index", REGION),
                upgraded.resolveIndexTarget(null, null, bucketArn + "/index/My_Index", REGION));
        assertEquals("My_Index", upgraded.getIndex("Legacy_Bucket", "My_Index", REGION).getIndexName());
        assertEquals(List.of("My_Index"), upgraded.listIndexes("Legacy_Bucket", REGION).stream()
                .map(VectorIndex::getIndexName).toList());
    }

    /**
     * A bucket an older Floci took under a name the create rules now reserve keeps its policy calls, by name and by
     * ARN: they check only that the bucket's name is one of dot-joined labels, as before.
     */
    @Test
    void aBucketStoredUnderAReservedNameKeepsItsPolicyCalls() {
        String bucketArn = "arn:aws:s3vectors:us-east-1:000000000000:bucket/sthree-logs";
        VectorBucket legacy = new VectorBucket("sthree-logs", bucketArn, Map.of("sseType", "AES256"));
        legacy.setCreationTime(CREATION_TIME);
        S3VectorsService upgraded = storing(legacy);
        String policy = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Sid\":\"Read\",\"Effect\":\"Allow\"}]}";

        upgraded.putVectorBucketPolicy("sthree-logs", null, policy, REGION);
        assertEquals(policy, upgraded.getVectorBucketPolicy(null, bucketArn, REGION));
        upgraded.deleteVectorBucketPolicy(null, bucketArn, REGION);
        assertEquals("NotFoundException", assertThrows(AwsException.class,
                () -> upgraded.getVectorBucketPolicy("sthree-logs", null, REGION)).getErrorCode());
    }

    /** A service over a store holding {@code bucket}, as an older Floci stored it. */
    private static S3VectorsService storing(VectorBucket bucket) {
        AccountAwareStorageBackend<VectorBucket> stored = AccountAwareStorageBackend.inMemory("000000000000");
        stored.put(REGION + "::" + bucket.getVectorBucketName(), bucket);
        return new S3VectorsService(new InMemoryStorageFactory("000000000000").withStore("s3vectors.json", stored),
                new RegionResolver(REGION, "000000000000"), Clock.fixed(CREATION_TIME, ZoneOffset.UTC));
    }

    @Test
    void persistsCreationTimesConfigurationAndCreationTags() throws Exception {
        Map<String, String> encryption = Map.of("sseType", "aws:kms", "kmsKeyArn", "key");
        VectorBucket bucket = service.createVectorBucket("bucket", encryption, Map.of("old", "value"), REGION);
        VectorIndex index = service.createIndex("bucket", "index", 3, "float32", "cosine", List.of("text"),
                null, Map.of("old", "value"), REGION);
        assertEquals(CREATION_TIME, bucket.getCreationTime());
        assertEquals(CREATION_TIME, index.getCreationTime());

        ObjectMapper mapper = JacksonConfig.jsonMapperBuilder()
                .findAndAddModules()
                .build();
        VectorBucket restored = mapper.readValue(mapper.writeValueAsString(bucket), VectorBucket.class);
        VectorIndex restoredIndex = restored.getIndexes().get("index");
        assertEquals(bucket.getCreationTime(), restored.getCreationTime());
        assertEquals(index.getCreationTime(), restoredIndex.getCreationTime());
        assertEquals(encryption, restoredIndex.getEncryptionConfiguration());
        assertEquals(List.of("text"), restoredIndex.getNonFilterableMetadataKeys());
        assertEquals("CLASSIC", restored.getDefaultIndexMode());
        assertEquals("CLASSIC", restoredIndex.getIndexMode());
        assertEquals(Map.of("old", "value"), restored.getTags());
        assertEquals(Map.of("old", "value"), restoredIndex.getTags());
    }

    @Test
    void persistsCreationTimesConfigurationAndReconciledTags() throws Exception {
        Map<String, String> encryption = Map.of("sseType", "aws:kms", "kmsKeyArn", "key");
        VectorBucket bucket = service.createVectorBucket("bucket", encryption, Map.of("old", "value"), REGION);
        VectorIndex index = service.createIndex("bucket", "index", 3, "float32", "cosine", List.of("text"),
                null, Map.of("old", "value"), REGION);
        service.replaceBucketTags("bucket", Map.of("new", "value"), REGION);
        service.replaceIndexTags("bucket", "index", Map.of(), REGION);

        ObjectMapper mapper = JacksonConfig.jsonMapperBuilder()
                .findAndAddModules()
                .build();
        VectorBucket restored = mapper.readValue(mapper.writeValueAsString(bucket), VectorBucket.class);
        VectorIndex restoredIndex = restored.getIndexes().get("index");
        assertEquals(bucket.getCreationTime(), restored.getCreationTime());
        assertEquals(index.getCreationTime(), restoredIndex.getCreationTime());
        assertEquals(encryption, restoredIndex.getEncryptionConfiguration());
        assertEquals(List.of("text"), restoredIndex.getNonFilterableMetadataKeys());
        assertEquals(Map.of("new", "value"), restored.getTags());
        assertEquals(Map.of(), restoredIndex.getTags());
    }

    @Test
    void indexEncryptionCanOverrideTheBucketDefault() {
        VectorBucket bucket = service.createVectorBucket("bucket", null, REGION);
        assertEquals(Map.of("sseType", "AES256"), bucket.getEncryptionConfiguration());
        Map<String, String> encryption = Map.of("sseType", "aws:kms", "kmsKeyArn", "key");
        VectorIndex index = service.createIndex("bucket", "index", 3, "float32", "cosine", List.of(),
                encryption, Map.of(), REGION);
        assertEquals(encryption, index.getEncryptionConfiguration());
    }

    @Test
    void aVectorBucketStartsWithTheIndexModeOfItsCreationDay() {
        VectorBucket older = serviceAt(S3VectorsService.ENHANCED_BY_DEFAULT_SINCE.minusMillis(1))
                .createVectorBucket("bucket", null, REGION);
        assertEquals("CLASSIC", older.getDefaultIndexMode());
        assertEquals("CLASSIC", service.createVectorBucket("bucket", null, REGION).getDefaultIndexMode());
        assertEquals("CLASSIC", service.createIndex("bucket", "index", 2, "float32", "cosine", List.of(), REGION)
                .getIndexMode());

        S3VectorsService newer = serviceAt(S3VectorsService.ENHANCED_BY_DEFAULT_SINCE);
        assertEquals("ENHANCED", newer.createVectorBucket("bucket", null, REGION).getDefaultIndexMode());
        assertEquals("ENHANCED", newer.createIndex("bucket", "index", 2, "float32", "cosine", List.of(), REGION)
                .getIndexMode());
    }

    @Test
    void classicIsRefusedForAVectorBucketCreatedSinceEnhancedByDefault() {
        S3VectorsService newer = serviceAt(S3VectorsService.ENHANCED_BY_DEFAULT_SINCE);
        newer.createVectorBucket("bucket", null, REGION);
        newer.createIndex("bucket", "index", 2, "float32", "cosine", List.of(), REGION);

        for (AwsException error : List.of(
                assertThrows(AwsException.class, () -> newer.updateIndexMode("bucket", "index", "CLASSIC", REGION)),
                assertThrows(AwsException.class,
                        () -> newer.putVectorBucketDefaultIndexMode("bucket", "CLASSIC", REGION)))) {
            assertEquals("ValidationException", error.getErrorCode());
            assertEquals(400, error.getHttpStatus());
        }
        newer.updateIndexMode("bucket", "index", "ENHANCED", REGION);
        newer.putVectorBucketDefaultIndexMode("bucket", "ENHANCED", REGION);
        assertEquals("ENHANCED", newer.getVectorBucket("bucket", REGION).getDefaultIndexMode());
        assertEquals("ENHANCED", newer.getIndex("bucket", "index", REGION).getIndexMode());
    }

    @Test
    void theIndexModesOfAnOlderVectorBucketChangeOneByOne() {
        service.createVectorBucket("bucket", null, REGION);
        service.createIndex("bucket", "first", 2, "float32", "cosine", List.of(), REGION);

        service.putVectorBucketDefaultIndexMode("bucket", "ENHANCED", REGION);
        assertEquals("ENHANCED", service.getVectorBucket("bucket", REGION).getDefaultIndexMode());
        assertEquals("CLASSIC", service.getIndex("bucket", "first", REGION).getIndexMode());
        assertEquals("ENHANCED", service.createIndex("bucket", "second", 2, "float32", "cosine", List.of(), REGION)
                .getIndexMode());

        service.updateIndexMode("bucket", "first", "ENHANCED", REGION);
        service.updateIndexMode("bucket", "second", "CLASSIC", REGION);
        assertEquals("ENHANCED", service.getIndex("bucket", "first", REGION).getIndexMode());
        assertEquals("CLASSIC", service.getIndex("bucket", "second", REGION).getIndexMode());
        assertEquals("ENHANCED", service.getVectorBucket("bucket", REGION).getDefaultIndexMode());

        service.putVectorBucketDefaultIndexMode("bucket", "CLASSIC", REGION);
        assertEquals("CLASSIC", service.getVectorBucket("bucket", REGION).getDefaultIndexMode());
        assertEquals("ENHANCED", service.getIndex("bucket", "first", REGION).getIndexMode());
        assertEquals("NotFoundException", assertThrows(AwsException.class,
                () -> service.updateIndexMode("bucket", "missing", "ENHANCED", REGION)).getErrorCode());
        assertEquals("NotFoundException", assertThrows(AwsException.class,
                () -> service.putVectorBucketDefaultIndexMode("missing", "ENHANCED", REGION)).getErrorCode());
    }

    /** A bucket and its indexes an older Floci stored without an index mode take the one of the bucket's day. */
    @ParameterizedTest
    @CsvSource({"2026-09-29T23:59:59Z,CLASSIC", "2026-09-30T00:00:00Z,ENHANCED"})
    void aStoredVectorBucketWithoutIndexModesTakesTheOneOfItsCreationDay(Instant created, String indexMode) {
        String bucketArn = "arn:aws:s3vectors:us-east-1:000000000000:bucket/legacy";
        VectorBucket legacy = new VectorBucket("legacy", bucketArn, Map.of("sseType", "AES256"));
        legacy.setCreationTime(created);
        legacy.getIndexes().put("index",
                new VectorIndex("index", bucketArn + "/index/index", "legacy", 2, "float32", "cosine"));
        S3VectorsService upgraded = storing(legacy);

        assertEquals(indexMode, upgraded.getVectorBucket("legacy", REGION).getDefaultIndexMode());
        assertEquals(indexMode, upgraded.getIndex("legacy", "index", REGION).getIndexMode());
        assertEquals(indexMode, upgraded.listIndexes("legacy", REGION).getFirst().getIndexMode());
    }

    @Test
    void aQueryIsReadInItsQueryModeOrInTheIndexsOwn() {
        service.createVectorBucket("bucket", null, REGION);
        service.createIndex("bucket", "index", 2, "float32", "cosine", List.of(), REGION);
        service.putVectors("bucket", "index", List.of(
                new VectorData("guide", List.of(1.0f, 0.0f), Map.of("title", "Maintenance guide")),
                new VectorData("notes", List.of(0.0f, 1.0f), Map.of("title", "Release notes"))), REGION);
        List<Float> query = List.of(1.0f, 0.0f);
        Map<String, Object> startsWith = Map.of("title", Map.of("$startsWith", "Maint"));

        for (String queryMode : Arrays.asList(null, "CLASSIC")) {
            assertEquals("ValidationException", assertThrows(AwsException.class,
                    () -> service.queryVectors("bucket", "index", query, startsWith, queryMode, 10, REGION))
                    .getErrorCode());
        }
        assertEquals(List.of("guide"), keys(service.queryVectors("bucket", "index", query, startsWith, "ENHANCED",
                10, REGION)));
        assertEquals("CLASSIC", service.getIndex("bucket", "index", REGION).getIndexMode());

        service.updateIndexMode("bucket", "index", "ENHANCED", REGION);
        assertEquals(List.of("guide"), keys(service.queryVectors("bucket", "index", query, startsWith, 10, REGION)));
        AwsException classicQuery = assertThrows(AwsException.class, () -> service.queryVectors("bucket", "index",
                query, Map.of("title", "Release notes"), "CLASSIC", 10, REGION));
        assertEquals("ValidationException", classicQuery.getErrorCode());
        assertEquals(400, classicQuery.getHttpStatus());
    }

    @Test
    void textSearchConfigurationsAreForAnEnhancedIndexOnly() {
        List<TextSearchConfiguration> body = List.of(new TextSearchConfiguration("body", "en", null));
        service.createVectorBucket("bucket", null, REGION);
        assertValidation(() -> service.createIndex("bucket", "index", 2, "float32", "cosine", List.of(), body,
                null, Map.of(), REGION));
        assertTrue(service.listIndexes("bucket", REGION).isEmpty());

        service.createIndex("bucket", "index", 2, "float32", "cosine", List.of(), REGION);
        assertValidation(() -> service.updateMetadataConfiguration("bucket", "index", body, null, REGION));
        assertValidation(() -> service.queryVectors("bucket", "index", null,
                List.of(new S3VectorsService.QueryText("body", "pump")), null, "ENHANCED", 5, REGION));

        service.updateIndexMode("bucket", "index", "ENHANCED", REGION);
        service.updateMetadataConfiguration("bucket", "index", body, null, REGION);
        assertValidation(() -> service.updateIndexMode("bucket", "index", "CLASSIC", REGION));
        assertEquals("ENHANCED", service.getIndex("bucket", "index", REGION).getIndexMode());
        service.updateMetadataConfiguration("bucket", "index", null, List.of("body"), REGION);
        service.updateIndexMode("bucket", "index", "CLASSIC", REGION);
        assertEquals("CLASSIC", service.getIndex("bucket", "index", REGION).getIndexMode());
    }

    @Test
    void textSearchConfigurationsAreAddedOnceAndDeletedByKey() {
        S3VectorsService newer = serviceAt(S3VectorsService.ENHANCED_BY_DEFAULT_SINCE);
        newer.createVectorBucket("bucket", null, REGION);
        VectorIndex created = newer.createIndex("bucket", "index", 2, "float32", "cosine", List.of("body"),
                List.of(new TextSearchConfiguration("title", null, "BUILDING"),
                        new TextSearchConfiguration("body", "en", null)), null, Map.of(), REGION);
        assertEquals(List.of("title:null:ACTIVE", "body:en:ACTIVE"), configurations(created));

        VectorIndex added = newer.updateMetadataConfiguration("bucket", "index",
                List.of(new TextSearchConfiguration("tenant", "fr", "BUILDING")), null, REGION);
        assertEquals(created.getIndexArn(), added.getIndexArn());
        assertEquals(List.of("title:null:ACTIVE", "body:en:ACTIVE", "tenant:fr:ACTIVE"), configurations(added));
        assertEquals(added.getTextSearchConfigurations().size(), newer.updateMetadataConfiguration("bucket",
                "index", List.of(), null, REGION).getTextSearchConfigurations().size());

        AwsException taken = assertThrows(AwsException.class, () -> newer.updateMetadataConfiguration("bucket",
                "index", List.of(new TextSearchConfiguration("body", null, null)), null, REGION));
        assertEquals("ConflictException", taken.getErrorCode());
        assertEquals(409, taken.getHttpStatus());
        List<TextSearchConfiguration> twice = List.of(new TextSearchConfiguration("notes", null, null),
                new TextSearchConfiguration("notes", "en", null));
        assertValidation(() -> newer.updateMetadataConfiguration("bucket", "index", twice, null, REGION));
        List<TextSearchConfiguration> eighth = new ArrayList<>();
        for (int key = 0; key < 8; key++) {
            eighth.add(new TextSearchConfiguration("key" + key, null, null));
        }
        assertValidation(() -> newer.updateMetadataConfiguration("bucket", "index", eighth, null, REGION));
        newer.updateMetadataConfiguration("bucket", "index", eighth.subList(0, 7), null, REGION);
        assertEquals(10, newer.getIndex("bucket", "index", REGION).getTextSearchConfigurations().size());

        assertValidation(() -> newer.updateMetadataConfiguration("bucket", "index", null, null, REGION));
        assertValidation(() -> newer.updateMetadataConfiguration("bucket", "index", List.of(), List.of("title"),
                REGION));
        assertValidation(() -> newer.updateMetadataConfiguration("bucket", "index", null,
                List.of("title", "title"), REGION));
        assertValidation(() -> newer.updateMetadataConfiguration("bucket", "index", null,
                List.of("title", "missing"), REGION));
        assertEquals(10, newer.getIndex("bucket", "index", REGION).getTextSearchConfigurations().size());
        newer.updateMetadataConfiguration("bucket", "index", null,
                List.of("key0", "key1", "key2", "key3", "key4", "key5", "key6", "tenant"), REGION);
        assertEquals(List.of("title:null:ACTIVE", "body:en:ACTIVE"),
                configurations(newer.getIndex("bucket", "index", REGION)));
        assertEquals("NotFoundException", assertThrows(AwsException.class, () -> newer.updateMetadataConfiguration(
                "bucket", "missing", List.of(), null, REGION)).getErrorCode());
    }

    /**
     * Five vectors, nearest first a, b, c, d, e, of which the full-text search ranks e, c and a: each search ranks
     * its own topK before the two are fused.
     */
    @Test
    void aHybridQueryFusesTheTopKOfEachSearch() {
        S3VectorsService newer = serviceAt(S3VectorsService.ENHANCED_BY_DEFAULT_SINCE);
        newer.createVectorBucket("bucket", null, REGION);
        newer.createIndex("bucket", "index", 2, "float32", "euclidean", List.of(),
                List.of(new TextSearchConfiguration("body", null, null)), null, Map.of(), REGION);
        newer.putVectors("bucket", "index", List.of(
                new VectorData("a", List.of(1.0f, 0.0f), Map.of("body", "pump seal seal seal")),
                new VectorData("b", List.of(2.0f, 0.0f), Map.of("body", "bearing")),
                new VectorData("c", List.of(3.0f, 0.0f), Map.of("body", "pump seal")),
                new VectorData("d", List.of(4.0f, 0.0f), Map.of("body", 7)),
                new VectorData("e", List.of(5.0f, 0.0f), Map.of("body", List.of("pump", "pump")))), REGION);
        List<Float> origin = List.of(0.0f, 0.0f);
        List<S3VectorsService.QueryText> pump = List.of(new S3VectorsService.QueryText("body", "pump"));

        assertEquals(List.of("e", "c", "a"), keys(newer.queryVectors("bucket", "index", null, pump, null, null, 5,
                REGION)));
        assertEquals(List.of("e", "c"), keys(newer.queryVectors("bucket", "index", null, pump, null, null, 2,
                REGION)));
        assertEquals(List.of("c", "a"), keys(newer.queryVectors("bucket", "index", null, pump,
                Map.of("body", Map.of("$startsWith", "pump seal")), null, 5, REGION)));

        List<S3VectorsService.QueryResult> two = newer.queryVectors("bucket", "index", origin, pump, null, null,
                2, REGION);
        assertEquals(List.of("a", "e"), keys(two));
        assertEquals(1.0 / 61, two.get(0).getFusedScore(), 1e-12);
        assertEquals(1.0, two.get(0).getDistance(), 1e-12);
        assertEquals(List.of(), two.get(0).getBm25Scores());
        assertEquals(1.0 / 61, two.get(1).getFusedScore(), 1e-12);
        assertNull(two.get(1).getDistance());
        assertEquals("body", two.get(1).getBm25Scores().getFirst().metadataKey());

        List<S3VectorsService.QueryResult> five = newer.queryVectors("bucket", "index", origin, pump, null, null,
                5, REGION);
        assertEquals(List.of("a", "c", "e", "b", "d"), keys(five));
        assertEquals(1.0 / 61 + 1.0 / 63, five.get(0).getFusedScore(), 1e-12);
        assertEquals(1.0 / 63 + 1.0 / 62, five.get(1).getFusedScore(), 1e-12);
        assertEquals(1.0 / 65 + 1.0 / 61, five.get(2).getFusedScore(), 1e-12);
        assertEquals(5.0, five.get(2).getDistance(), 1e-12);
        assertEquals(List.of(), five.get(3).getBm25Scores());
    }

    private static List<String> configurations(VectorIndex index) {
        return index.getTextSearchConfigurations().stream()
                .map(configuration -> configuration.getMetadataKey() + ":" + configuration.getLanguage() + ":"
                        + configuration.getStatus())
                .toList();
    }

    private static void assertValidation(Executable call) {
        AwsException error = assertThrows(AwsException.class, call);
        assertEquals("ValidationException", error.getErrorCode());
        assertEquals(400, error.getHttpStatus());
    }

    private static List<String> keys(List<S3VectorsService.QueryResult> results) {
        return results.stream().map(result -> result.getVector().getKey()).toList();
    }

    /** A service over an empty store whose clock stands at {@code time}. */
    private static S3VectorsService serviceAt(Instant time) {
        return new S3VectorsService(inMemoryFactory(), new RegionResolver(REGION, "000000000000"),
                Clock.fixed(time, ZoneOffset.UTC));
    }

    @Test
    void nonFilterableMetadataKeysAreRejectedEvenInsideLogicalFilters() {
        service.createVectorBucket("bucket", null, REGION);
        service.createIndex("bucket", "index", 3, "float32", "cosine", List.of("text"), REGION);
        for (Object filter : List.of(Map.of("text", "hello"), Map.of("$and", List.of(Map.of("text", "hello"))))) {
            AwsException error = assertThrows(AwsException.class,
                    () -> service.queryVectors("bucket", "index", List.of(1.0f, 0.0f, 0.0f), filter, 1, REGION));
            assertEquals("ValidationException", error.getErrorCode());
        }
        assertEquals(List.of(), service.queryVectors("bucket", "index", List.of(1.0f, 0.0f, 0.0f),
                Map.of("category", "hello"), 1, REGION));
    }

    @Test
    void rejectsInvalidIndexDimensions() {
        service.createVectorBucket("bucket", null, REGION);
        for (int dimension : List.of(0, 4097)) {
            assertThrows(AwsException.class,
                    () -> service.createIndex("bucket", "index", dimension, "float32", "cosine", List.of(), REGION));
        }
        assertTrue(service.listIndexes("bucket", REGION).isEmpty());
    }

    @Test
    void invalidMetadataKeysFailBeforeCreatingAnIndex() {
        service.createVectorBucket("bucket", null, REGION);
        for (List<String> keys : List.of(List.of(""), List.of(" "), List.of("a".repeat(64)),
                Collections.nCopies(11, "key"), List.of("text", "text"), Collections.<String>singletonList(null))) {
            AwsException error = assertThrows(AwsException.class,
                    () -> service.createIndex("bucket", "index", 3, "float32", "cosine", keys, REGION));
            assertEquals("ValidationException", error.getErrorCode());
        }
        assertTrue(service.listIndexes("bucket", REGION).isEmpty());
    }

    @Test
    void metadataKeyLimitsAreInclusive() {
        service.createVectorBucket("bucket", null, REGION);
        List<String> keys = List.of("a".repeat(63), "b", "c", "d", "e", "f", "g", "h", "i", "j");
        VectorIndex index = service.createIndex("bucket", "index", 3, "float32", "euclidean", keys, REGION);
        assertEquals(keys, index.getNonFilterableMetadataKeys());
    }

    @Test
    void vectorBucketPolicyLifecycleAndPersistenceByNameAndArn() throws Exception {
        VectorBucket bucket = service.createVectorBucket("bucket", null, REGION);
        String policyV1 = "{\"Version\":\"2012-10-17\",\"Statement\":[]}";
        String policyV2 = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Effect\":\"Allow\"}]}";

        AwsException missingInitial = assertThrows(AwsException.class,
                () -> service.getVectorBucketPolicy("bucket", null, REGION));
        assertEquals("NotFoundException", missingInitial.getErrorCode());

        service.putVectorBucketPolicy("bucket", null, policyV1, REGION);
        assertEquals(policyV1, service.getVectorBucketPolicy("bucket", null, REGION));
        assertEquals(policyV1, service.getVectorBucketPolicy(null, bucket.getVectorBucketArn(), REGION));

        ObjectMapper mapper = JacksonConfig.jsonMapperBuilder()
                .findAndAddModules()
                .build();
        VectorBucket restored = mapper.readValue(mapper.writeValueAsString(bucket), VectorBucket.class);
        assertEquals(policyV1, restored.getPolicy());

        service.putVectorBucketPolicy(null, bucket.getVectorBucketArn(), policyV2, REGION);
        assertEquals(policyV2, service.getVectorBucketPolicy("bucket", null, REGION));

        service.deleteVectorBucketPolicy(null, bucket.getVectorBucketArn(), REGION);
        AwsException afterDelete = assertThrows(AwsException.class,
                () -> service.getVectorBucketPolicy("bucket", null, REGION));
        assertEquals("NotFoundException", afterDelete.getErrorCode());

        // Deleting again when no policy is attached remains idempotent on an existing bucket.
        service.deleteVectorBucketPolicy("bucket", null, REGION);
    }

    /**
     * The policy calls take a bucket ARN of the request's Region and refuse one of another Region or partition, as S3
     * Vectors does (measured on AWS), leaving that bucket's policy alone.
     */
    @Test
    void vectorBucketPolicyByArnIsTakenOnlyInTheRequestsRegion() {
        VectorBucket westBucket = service.createVectorBucket("west-bucket", null, "us-west-2");
        String policy = "{\"Version\":\"2012-10-17\",\"Statement\":[]}";
        String westArn = westBucket.getVectorBucketArn();

        for (Runnable call : List.<Runnable>of(() -> service.putVectorBucketPolicy(null, westArn, policy, REGION),
                () -> service.getVectorBucketPolicy(null, westArn, REGION),
                () -> service.deleteVectorBucketPolicy(null, westArn, REGION))) {
            AwsException refused = assertThrows(AwsException.class, call::run);
            assertEquals("ValidationException", refused.getErrorCode());
            assertEquals("Unexpected value for ARN region component", refused.getMessage());
        }
        assertEquals("NotFoundException", assertThrows(AwsException.class,
                () -> service.getVectorBucketPolicy("west-bucket", null, "us-west-2")).getErrorCode());

        service.putVectorBucketPolicy(null, westArn, policy, "us-west-2");
        assertEquals(policy, service.getVectorBucketPolicy(null, westArn, "us-west-2"));

        // A custom Region of a non-commercial deployment is in the deployment's partition: its ARN is taken in that
        // Region, and a commercial Region's ARN is of another partition.
        S3VectorsService chinaService = new S3VectorsService(inMemoryFactory(),
                new RegionResolver("cn-north-1", "000000000000"),
                Clock.fixed(CREATION_TIME, ZoneOffset.UTC));
        VectorBucket customRegionBucket = chinaService.createVectorBucket("custom-bucket", null, "custom-region-1");
        assertTrue(customRegionBucket.getVectorBucketArn().startsWith("arn:aws-cn:s3vectors:custom-region-1:"));
        chinaService.putVectorBucketPolicy(null, customRegionBucket.getVectorBucketArn(), policy, "custom-region-1");
        assertEquals(policy, chinaService.getVectorBucketPolicy("custom-bucket", null, "custom-region-1"));
        assertEquals("Unexpected value for ARN partition component", assertThrows(AwsException.class,
                () -> chinaService.getVectorBucketPolicy(null, westArn, "cn-north-1")).getMessage());
    }

    @Test
    void vectorBucketPolicyRejectsInvalidInputsAndMissingBuckets() {
        VectorBucket bucket = service.createVectorBucket("bucket", null, REGION);
        VectorIndex index = service.createIndex("bucket", "index", 3, "float32", "cosine", List.of(), REGION);
        String validPolicy = "{\"Version\":\"2012-10-17\",\"Statement\":[]}";
        service.putVectorBucketPolicy("bucket", null, validPolicy, REGION);

        // A missing bucket returns NotFoundException (404), and another account's ARN AccessDeniedException (403), as
        // S3 Vectors answers it (measured on AWS); either leaves the local bucket untouched.
        for (Runnable action : List.<Runnable>of(
                () -> service.putVectorBucketPolicy("missing", null, validPolicy, REGION),
                () -> service.getVectorBucketPolicy("missing", null, REGION),
                () -> service.deleteVectorBucketPolicy("missing", null, REGION))) {
            assertRejected("NotFoundException", 404, validPolicy, action);
        }
        String foreignAccountArn = "arn:aws:s3vectors:us-east-1:111122223333:bucket/bucket";
        for (Runnable action : List.<Runnable>of(
                () -> service.putVectorBucketPolicy(null, foreignAccountArn, "{\"Statement\":[]}", REGION),
                () -> service.getVectorBucketPolicy(null, foreignAccountArn, REGION),
                () -> service.deleteVectorBucketPolicy(null, foreignAccountArn, REGION))) {
            assertRejected("AccessDeniedException", 403, validPolicy, action);
        }

        // Neither, both, or invalid bucket names return ValidationException (400).
        String overlongName = "a".repeat(64);
        for (Runnable action : List.<Runnable>of(
                () -> service.putVectorBucketPolicy(null, null, validPolicy, REGION),
                () -> service.putVectorBucketPolicy(" ", "", validPolicy, REGION),
                () -> service.putVectorBucketPolicy("ab", null, validPolicy, REGION),
                () -> service.putVectorBucketPolicy("Upper", null, validPolicy, REGION),
                () -> service.putVectorBucketPolicy(overlongName, null, validPolicy, REGION),
                () -> service.putVectorBucketPolicy("bucket", bucket.getVectorBucketArn(), validPolicy, REGION),
                () -> service.getVectorBucketPolicy(null, null, REGION),
                () -> service.getVectorBucketPolicy("ab", null, REGION),
                () -> service.getVectorBucketPolicy(overlongName, null, REGION),
                () -> service.getVectorBucketPolicy("bucket", bucket.getVectorBucketArn(), REGION),
                () -> service.deleteVectorBucketPolicy(null, null, REGION),
                () -> service.deleteVectorBucketPolicy("ab", null, REGION),
                () -> service.deleteVectorBucketPolicy(overlongName, null, REGION),
                () -> service.deleteVectorBucketPolicy("bucket", bucket.getVectorBucketArn(), REGION))) {
            assertRejected("ValidationException", 400, validPolicy, action);
        }

        // Malformed, regionless, wrong-resource, or partition-mismatched ARNs return ValidationException (400).
        for (String invalidArn : List.of(
                "not-an-arn",
                "arn:aws:s3:::bucket",
                "arn:aws:s3vectors:us-east-1:000000000000:bucket/",
                "arn:aws:s3vectors:us-east-1:000000000000:bucket/ab",
                "arn:aws:s3vectors::000000000000:bucket/bucket",
                "arn:aws:s3vectors:us-east-1::bucket/bucket",
                "arn:aws-cn:s3vectors:us-east-1:000000000000:bucket/bucket",
                index.getIndexArn())) {
            assertRejected("ValidationException", 400, validPolicy,
                    () -> service.putVectorBucketPolicy(null, invalidArn, validPolicy, REGION));
        }

        // Non-JSON or non-object policy documents return ValidationException (400) without mutating stored policy.
        for (String invalidPolicy : Arrays.asList(null, "", "   ", "not-json", "[]", "\"string\"", "{} trailing")) {
            assertRejected("ValidationException", 400, validPolicy,
                    () -> service.putVectorBucketPolicy("bucket", null, invalidPolicy, REGION));
        }
    }

    private void assertRejected(String errorCode, int status, String expectedPolicy, Runnable action) {
        AwsException error = assertThrows(AwsException.class, action::run);
        assertEquals(errorCode, error.getErrorCode());
        assertEquals(status, error.getHttpStatus());
        assertEquals(expectedPolicy, service.getVectorBucketPolicy("bucket", null, REGION));
    }
}
