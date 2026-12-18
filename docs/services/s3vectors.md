# S3 Vectors

**Protocol:** REST JSON
**Endpoint:** `POST /{OperationName}` (e.g. `POST /CreateVectorBucket`); tagging uses `GET`, `POST`, and `DELETE /tags/{resourceArn}`

Floci emulates the S3 Vectors API: vector buckets, vector indexes, and vector
storage with similarity, full-text, and hybrid queries. All operations use the AWS REST JSON wire
shape, so the AWS SDK and CLI `s3vectors` clients work without modification.

## Supported Operations

| Category | Operations |
|---|---|
| **Vector buckets** | CreateVectorBucket, GetVectorBucket, ListVectorBuckets, DeleteVectorBucket, PutVectorBucketDefaultIndexMode, PutVectorBucketPolicy, GetVectorBucketPolicy, DeleteVectorBucketPolicy |
| **Indexes** | CreateIndex, GetIndex, ListIndexes, DeleteIndex, UpdateIndexMode, UpdateMetadataConfiguration |
| **Vectors** | PutVectors, GetVectors, ListVectors, DeleteVectors, QueryVectors |
| **Tags** | TagResource, UntagResource, ListTagsForResource |

## Example

```bash
aws s3vectors create-vector-bucket --vector-bucket-name my-vectors \
  --endpoint-url http://localhost:4566

aws s3vectors create-index --vector-bucket-name my-vectors \
  --index-name embeddings --dimension 4 --distance-metric cosine \
  --data-type float32 \
  --endpoint-url http://localhost:4566

aws s3vectors put-vectors --vector-bucket-name my-vectors --index-name embeddings \
  --vectors '[{"key":"a","data":{"float32":[0.1,0.2,0.3,0.4]}}]' \
  --endpoint-url http://localhost:4566

aws s3vectors query-vectors --vector-bucket-name my-vectors --index-name embeddings \
  --query-vector '{"float32":[0.1,0.2,0.3,0.4]}' --top-k 1 \
  --endpoint-url http://localhost:4566
```

## Metadata filters

`QueryVectors` supports metadata filters with `$eq`, `$ne`, `$gt`, `$gte`,
`$lt`, `$lte`, `$startsWith`, `$in`, `$nin`, and `$exists` field predicates. `$and` and `$or`
recursively combine filters, while multiple clauses in the same object are
implicitly combined with AND. A scalar field value is shorthand for `$eq`.

```bash
aws s3vectors query-vectors --vector-bucket-name my-vectors --index-name embeddings \
  --query-vector '{"float32":[0.1,0.2,0.3,0.4]}' --top-k 5 \
  --filter '{"$and":[{"tenant":"tenant-a"},{"year":{"$gte":2024}}]}' \
  --endpoint-url http://localhost:4566
```

Filters are evaluated before similarity ranking and `topK` truncation, so a
nearer vector that does not match the filter cannot consume a result slot.

`$startsWith` takes a string and matches a string value, or an element of a list of
strings, that begins with it. It needs an `ENHANCED` query: see [Index modes](#index-modes).

## Index modes

An index is `CLASSIC` or `ENHANCED`. `GetIndex` returns it as `indexMode`, and
`GetVectorBucket` returns the mode the bucket gives its new indexes as `defaultIndexMode`.
As on AWS, a vector bucket created on or after September 30, 2026 makes `ENHANCED`
indexes, and one created before that day makes `CLASSIC` indexes until its default is
changed. A bucket or index stored by a Floci release without index modes takes the mode
of the bucket's creation day when it is first read.

```bash
aws s3vectors update-index-mode --vector-bucket-name my-vectors --index-name embeddings \
  --index-mode ENHANCED \
  --endpoint-url http://localhost:4566

aws s3vectors put-vector-bucket-default-index-mode --vector-bucket-name my-vectors \
  --default-index-mode ENHANCED \
  --endpoint-url http://localhost:4566
```

`UpdateIndexMode` changes one index in place: its vectors stay, and the bucket's default
and its other indexes keep their modes. `PutVectorBucketDefaultIndexMode` changes only
the mode of the indexes created after it. Both take `ENHANCED` for any bucket and
`CLASSIC` only for a bucket created before September 30, 2026; `CLASSIC` for a newer
bucket is refused with a `ValidationException`. The API reference states that rule for
`UpdateIndexMode`, and the user guide says of such a bucket that the indexes in it cannot
use `CLASSIC`, which Floci reads as ruling out a `CLASSIC` default too. The wording of the
refusal is Floci's, the references giving none.

`QueryVectors` reads its filter in the index's mode unless the request gives `queryMode`.
`queryMode` `ENHANCED` on a `CLASSIC` index allows `$startsWith` for that query and
leaves the index as it is. `queryMode` `CLASSIC` on an `ENHANCED` index is refused with a
`ValidationException`. An `ENHANCED` query takes a filter of at most 100 constraints,
each value the filter compares counting as one; a `CLASSIC` query has no such limit.

Floci already applies a filter before ranking in both modes, so the modes return the same
vectors for a filter both accept. The metadata size limits that differ between the modes
are not enforced, and an index that has stored more than 2 KB of filterable metadata for a
vector can still be set back to `CLASSIC`.

## Full-text and hybrid search

An `ENHANCED` index can make up to 10 metadata keys full-text searchable. Name them in
`metadataConfiguration.textSearchConfigurations` when you create the index, or add and
delete them later with `UpdateMetadataConfiguration`. `QueryVectors` then takes
`queryTexts` for a full-text search, or `queryTexts` with `queryVector` for a hybrid
search.

```bash
aws s3vectors create-index --vector-bucket-name my-vectors --index-name documents \
  --data-type float32 --dimension 4 --distance-metric cosine \
  --metadata-configuration '{"textSearchConfigurations":[{"metadataKey":"title"},{"metadataKey":"body","language":"en"}]}' \
  --endpoint-url http://localhost:4566

aws s3vectors put-vectors --vector-bucket-name my-vectors --index-name documents \
  --vectors '[{"key":"guide","data":{"float32":[0.1,0.2,0.3,0.4]},"metadata":{"title":"Pump guide","body":"Replace the leaking pump seals"}}]' \
  --endpoint-url http://localhost:4566

aws s3vectors query-vectors --vector-bucket-name my-vectors --index-name documents \
  --query-texts '[{"metadataKey":"body","text":"leaking pumps"}]' --top-k 5 --return-scores \
  --endpoint-url http://localhost:4566

aws s3vectors query-vectors --vector-bucket-name my-vectors --index-name documents \
  --query-vector '{"float32":[0.1,0.2,0.3,0.4]}' \
  --query-texts '[{"metadataKey":"body","text":"leaking pumps"}]' --top-k 5 \
  --return-scores --return-distance \
  --endpoint-url http://localhost:4566

aws s3vectors update-metadata-configuration --vector-bucket-name my-vectors --index-name documents \
  --add '{"textSearchConfigurations":[{"metadataKey":"summary"}]}' \
  --endpoint-url http://localhost:4566
```

### Text search configurations

A configuration names a metadata key and, optionally, the `language` of its analyzer.
`GetIndex` returns each with its `status`. Floci searches the stored text when a query
runs, so a configuration is `ACTIVE` as soon as it is made, with the vectors the index
already holds: there is no `BUILDING` period and no `ConflictException` for an update
made during one. A `status` given in a request is checked against the model and ignored.

A key may also be a non-filterable metadata key. A text search configuration cannot be
changed once made, so adding a key that has one is refused with a `ConflictException`.
A request for `UpdateMetadataConfiguration` gives `add` or `delete`, not both, and a key
to delete must have a configuration. Text search configurations need an `ENHANCED` index:
they are refused on a `CLASSIC` one, and an index that has any cannot be set to `CLASSIC`
until they are deleted. The API reference states the rules; the error codes for a key
that already has a configuration or has none to delete, and the wording of these
refusals, are Floci's, the references giving none.

### Analyzers

Text is split into terms when a query runs, with the analyzer of the key's configuration,
for the stored text and the query text alike. A string value and each string of a list
are searched; a value of another type is stored and returned but not searched.

- Without a `language`, the standard analyzer splits text at Unicode word boundaries,
  drops punctuation and lowercases, so `Fox` matches `fox`. A word keeps an apostrophe or
  a full stop between two letters or two digits (`don't`, `example.com`, `3.14`), and each
  ideograph or hiragana letter is a term of its own.
- `en` also drops a possessive `'s` and common stop words such as `the` and `of`, and
  stems with the Porter algorithm, so `running` matches `run`.
- `fr`, `es`, `pt`, `it`, `de`, `nl`, `zh`, `ja` and `ko` are accepted, stored and
  returned, and analyzed as the standard analyzer does: Floci has no stemmer, stop word
  list or word segmenter for them.

A term longer than 255 bytes is left out of the search. AWS does not publish its
analyzers' stop words or stemmers, so a term may match here and not on AWS, or the reverse.

### Ranking and scores

| Query | Ranked by | `distance` | `scores` with `returnScores` |
|---|---|---|---|
| `queryVector` | Distance, nearest first | With `returnDistance` | None |
| `queryTexts` | BM25 score, highest first | None | `bm25Scores` |
| Both | Reciprocal Rank Fusion score, highest first | With `returnDistance`, for a vector the vector search ranked | `fused`, and `vectorDistance` and `bm25Scores` for a vector the matching search ranked |

A full-text search returns the vectors that hold at least one term of the query under a
searched key, ranked by BM25, and `bm25Scores` has one entry for each searched key the
vector matched. With several `queryTexts`, each for a different key, a vector's scores
are added up. A hybrid search ranks the top `topK` of the vector search and the top `topK`
of the full-text search, then returns the top `topK` of their fusion, so a vector that
only one search ranked carries only that search's scores. The metadata filter applies to
both searches before either ranks, and vectors that rank alike come in key order.

AWS does not publish its BM25 parameters or its fusion constant. Floci uses k1 = 1.2 and
b = 0.75, with term statistics over all the vectors of the index that hold text under the
key, and a rank constant of 60, so a vector at rank `r` of a search adds `1 / (60 + r)`.
Scores are for comparing the results of one query: expect the same kind of ranking as on
AWS, not the same numbers, and tune relevance against AWS.

A request needs `queryVector`, `queryTexts`, or both. `queryTexts` needs an `ENHANCED`
index, whatever `queryMode` says, each of its keys needs a text search configuration, and
a key can be named once. These are refused with a `ValidationException` whose wording is
Floci's. `nextToken` is not supported: a query returns its `topK` results in one page.

## Resource configuration

Vector buckets and indexes retain their creation times, encryption settings, and
creation-time tags. Get and list responses include creation times. `GetIndex`
returns encryption settings and includes metadata configuration only when
non-filterable keys or text search configurations are configured. Indexes inherit their bucket's encryption
settings unless overridden. These fields use the existing S3 Vectors storage backend.

On first read, older stored resources with missing encryption settings receive the
bucket default, or `AES256` when the bucket has no setting. Missing creation times
are set to the migration time and saved through the configured storage backend;
the original creation time is unavailable. Later reads and restarts retain that value.

Bucket and index names follow the same rules, as S3 Vectors applies them: 3 to 63
characters, labels of lowercase letters, numbers and hyphens that begin and end with a
letter or number, joined by single dots, not an IPv4 address, and without the prefix
`sthree-` or the suffixes `-s3alias` and `--x-s3`. `CreateVectorBucket` and
`CreateIndex` refuse any other name with a `ValidationException`, CloudFormation with a
`ValidationError`.

Index dimensions must be between 1 and 4096. Metadata configuration accepts up to
10 unique non-filterable keys, each a non-blank string of 1 to 63 characters.
Queries reject filters on these keys, including filters nested in logical expressions.

Writes to the same bucket are serialized across policies, tags, indexes, vectors, and
bucket deletion so concurrent changes do not overwrite each other or restore deleted data.

Bucket policies can be attached, retrieved, and deleted by either `vectorBucketName` or
`vectorBucketArn`. `PutVectorBucketPolicy` validates that the policy is a JSON object and
stores it with the bucket; `GetVectorBucketPolicy` returns `NotFoundException` when no
policy is attached. Bucket policies are stored and returned, but Floci does not evaluate
or enforce them on requests.

A bucket ARN or an index ARN must be of the request's partition, Region and account, as S3
Vectors requires: one of another partition or Region is refused with a `ValidationException`
("Unexpected value for ARN partition component" or "Unexpected value for ARN region
component"), and one of another account with an `AccessDeniedException`.

Encryption settings are stored and returned; Floci does not perform KMS encryption.
`CreateVectorBucket` and `CreateIndex` check `encryptionConfiguration` before anything else, against the
constraints in `src/main/resources/aws/s3vectors-request-shapes.json` (generated from botocore's S3 Vectors model
by `tools/aws/regen_s3vectors_shapes.py`): `sseType` is `AES256` or `aws:kms`, and `kmsKeyArn` is the ARN of a
KMS key, so a key ID, an alias name or an alias ARN is refused. A violation is a `ValidationException` worded as
S3 Vectors words a name of the wrong length, "1 validation error detected. Value at
'/encryptionConfiguration/kmsKeyArn' failed to satisfy constraint: Member must satisfy regular expression
pattern: ...", with a `fieldList` of the member's `path` and `message`. A `kmsKeyArn` then goes only with
`sseType` `aws:kms`, which the API reference allows it "if and only if", and a vector bucket's `aws:kms` needs
one, the CloudFormation reference requiring a bucket's key "if and only if SseType is set to aws:kms"; an index's
`aws:kms` without a key is kept, as no reference requires one there. Those two are refused with a
`ValidationException` whose wording is Floci's, the references giving none. The CloudFormation `AWS::S3Vectors`
resources apply the same rules.
`TagResource`, `UntagResource`, and `ListTagsForResource` work with vector bucket
and index ARNs. Tagging merges keys and replaces the values of existing keys;
untagging removes only the requested keys. Each resource can have up to 50 tags,
including tags supplied during creation. Invalid tags or updates that exceed that limit
leave its tags unchanged. A legacy resource above the limit can still be listed and
untagged until it is within the limit. Tag operations apply the ARN scope checks above
and reject malformed JSON, including trailing content, before changing tags.
Tag changes use the configured storage backend and survive restarts in persistent storage modes.

## CloudFormation

`AWS::S3Vectors::VectorBucket` and `AWS::S3Vectors::Index` create real S3 Vectors
resources. Both return their ARN from `Ref` and expose `CreationTime` through
`Fn::GetAtt`. The ARN attributes are `VectorBucketArn` and `IndexArn`, respectively.
An index accepts either `VectorBucketName` or `VectorBucketArn`.

```yaml
Resources:
  Vectors:
    Type: AWS::S3Vectors::VectorBucket
    Properties:
      EncryptionConfiguration:
        SseType: AES256
  Embeddings:
    Type: AWS::S3Vectors::Index
    Properties:
      VectorBucketArn: !Ref Vectors
      DataType: float32
      Dimension: 3
      DistanceMetric: cosine
      MetadataConfiguration:
        NonFilterableMetadataKeys: [text]
```

Omitted names are generated in lowercase. Tag changes preserve resource identity
and vector data, including removing tags dropped from the template. Other property
changes replace the resource; a custom-named resource needs a different name when
replacement would otherwise reuse its existing identity. Replacement cleanup and
rollback use the normal CloudFormation lifecycle and honor `UpdateReplacePolicy`.
Stack deletion removes indexes before their bucket. A bucket containing indexes
outside the stack causes deletion to fail.
