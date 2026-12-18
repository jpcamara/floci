package io.floci.aws.services.s3vectors;

import io.floci.aws.core.common.AwsException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class S3VectorsMetadataFilter {

    /** The filter constraints an {@code ENHANCED} query takes, each value its filter evaluates counting as one. */
    private static final int MAX_ENHANCED_CONSTRAINTS = 100;
    private static final S3VectorsMetadataFilter MATCH_ALL = new S3VectorsMetadataFilter(metadata -> true);

    private final FilterNode root;

    private S3VectorsMetadataFilter(FilterNode root) {
        this.root = root;
    }

    /**
     * Compiles a QueryVectors {@code filter}. An {@code enhanced} query, one of an {@code ENHANCED} index or with
     * {@code queryMode} {@code ENHANCED}, takes {@code $startsWith} and at most 100 filter constraints (the user
     * guide's "Metadata filtering"). It gives no message for either refusal, so the wording is Floci's.
     */
    static S3VectorsMetadataFilter compile(Object filter, boolean enhanced) {
        if (filter == null) {
            return MATCH_ALL;
        }
        FilterNode root = compileFilter(filter, enhanced);
        if (enhanced && countConstraints(filter) > MAX_ENHANCED_CONSTRAINTS) {
            throw validation("A metadata filter must not use more than " + MAX_ENHANCED_CONSTRAINTS
                    + " filter constraints.");
        }
        return new S3VectorsMetadataFilter(root);
    }

    boolean matches(Map<String, Object> metadata) {
        return root.matches(metadata != null ? metadata : Map.of());
    }

    private static FilterNode compileFilter(Object filter, boolean enhanced) {
        if (!(filter instanceof Map<?, ?> clauses) || clauses.isEmpty()) {
            throw validation("A metadata filter must be a non-empty object.");
        }

        List<FilterNode> nodes = new ArrayList<>();
        for (Map.Entry<?, ?> clause : clauses.entrySet()) {
            if (!(clause.getKey() instanceof String key) || key.isEmpty()) {
                throw validation("Metadata filter keys must be non-empty strings.");
            }
            Operator operator = Operator.fromWireValue(key);
            if (operator == Operator.AND || operator == Operator.OR) {
                nodes.add(compileLogical(operator, clause.getValue(), enhanced));
            } else if (key.startsWith("$")) {
                throw validation("Unsupported metadata filter operator: " + key);
            } else {
                nodes.add(compileField(key, clause.getValue(), enhanced));
            }
        }
        return all(nodes);
    }

    private static FilterNode compileLogical(Operator operator, Object operand, boolean enhanced) {
        if (!(operand instanceof List<?> filters) || filters.isEmpty()) {
            throw validation(operator.wireValue + " requires a non-empty array of filters.");
        }
        List<FilterNode> nodes = new ArrayList<>();
        for (Object filter : filters) {
            nodes.add(compileFilter(filter, enhanced));
        }
        return operator == Operator.AND ? all(nodes) : any(nodes);
    }

    private static FilterNode compileField(String field, Object predicate, boolean enhanced) {
        if (!(predicate instanceof Map<?, ?> operators)) {
            return comparison(field, Operator.EQ, compileValueMatcher(predicate, Operator.EQ));
        }
        if (operators.isEmpty()) {
            throw validation("The predicate for metadata field " + field + " must not be empty.");
        }

        List<FilterNode> nodes = new ArrayList<>();
        for (Map.Entry<?, ?> entry : operators.entrySet()) {
            if (!(entry.getKey() instanceof String wireValue)) {
                throw validation("Metadata predicate operators must be strings.");
            }
            Operator operator = Operator.fromWireValue(wireValue);
            if (operator == null) {
                throw validation("Unsupported metadata filter operator: " + wireValue);
            }
            nodes.add(compileOperator(field, operator, entry.getValue(), enhanced));
        }
        return all(nodes);
    }

    private static FilterNode compileOperator(String field, Operator operator, Object operand,
                                              boolean enhanced) {
        return switch (operator) {
            case EQ, NE -> comparison(field, operator, compileValueMatcher(operand, operator));
            case GT, GTE, LT, LTE -> {
                if (!(operand instanceof Number number)) {
                    throw validation(operator.wireValue + " requires a numeric operand.");
                }
                BigDecimal expected = decimal(number, operator.wireValue + " operand");
                yield orderedComparison(field, operator, expected);
            }
            case STARTS_WITH -> {
                if (!enhanced) {
                    throw validation("$startsWith requires an ENHANCED index or queryMode ENHANCED.");
                }
                if (!(operand instanceof String prefix)) {
                    throw validation("$startsWith requires a string operand.");
                }
                yield comparison(field, Operator.EQ,
                        actual -> actual instanceof String text && text.startsWith(prefix));
            }
            case IN, NIN -> compileMembership(field, operator, operand);
            case EXISTS -> {
                if (!(operand instanceof Boolean expected)) {
                    throw validation("$exists requires a boolean operand.");
                }
                yield metadata -> metadata.containsKey(field) == expected;
            }
            case AND, OR -> throw validation("Unsupported field predicate operator: " + operator.wireValue);
        };
    }

    private static FilterNode comparison(String field, Operator operator, ValueMatcher expected) {
        if (operator == Operator.EQ) {
            return metadata -> metadata.containsKey(field) && valueMatches(metadata.get(field), expected);
        }
        return metadata -> !metadata.containsKey(field) || !valueMatches(metadata.get(field), expected);
    }

    private static FilterNode orderedComparison(String field, Operator operator, BigDecimal expected) {
        return switch (operator) {
            case GT -> metadata -> compareNumber(metadata, field, expected, comparison -> comparison > 0);
            case GTE -> metadata -> compareNumber(metadata, field, expected, comparison -> comparison >= 0);
            case LT -> metadata -> compareNumber(metadata, field, expected, comparison -> comparison < 0);
            case LTE -> metadata -> compareNumber(metadata, field, expected, comparison -> comparison <= 0);
            case EQ, NE, STARTS_WITH, IN, NIN, EXISTS, AND, OR ->
                    throw new IllegalArgumentException("Not an ordered comparison: " + operator.wireValue);
        };
    }

    private static boolean compareNumber(Map<String, Object> metadata, String field, BigDecimal expected,
                                         ComparisonMatcher matcher) {
        if (!metadata.containsKey(field)) {
            return false;
        }
        Object actual = metadata.get(field);
        if (!(actual instanceof Number number)) {
            return false;
        }
        return matcher.matches(decimal(number, "metadata field " + field).compareTo(expected));
    }

    private static FilterNode compileMembership(String field, Operator operator, Object operand) {
        if (!(operand instanceof List<?> candidates) || candidates.isEmpty()) {
            throw validation(operator.wireValue + " requires a non-empty array of primitive values.");
        }
        List<ValueMatcher> matchers = new ArrayList<>();
        for (Object candidate : candidates) {
            matchers.add(compileValueMatcher(candidate, operator));
        }

        boolean includeMatches = operator == Operator.IN;
        return metadata -> {
            if (!metadata.containsKey(field)) {
                return !includeMatches;
            }
            Object actual = metadata.get(field);
            boolean matched = false;
            for (ValueMatcher matcher : matchers) {
                if (valueMatches(actual, matcher)) {
                    matched = true;
                    break;
                }
            }
            return includeMatches == matched;
        };
    }

    private static boolean valueMatches(Object actual, ValueMatcher expected) {
        if (actual instanceof List<?> values) {
            for (Object value : values) {
                if (expected.matches(value)) {
                    return true;
                }
            }
            return false;
        }
        return expected.matches(actual);
    }

    private static ValueMatcher compileValueMatcher(Object value, Operator operator) {
        if (!(value instanceof String) && !(value instanceof Number) && !(value instanceof Boolean)) {
            throw validation(operator.wireValue + " requires a string, number, or boolean operand.");
        }
        if (value instanceof Number number) {
            BigDecimal expected = decimal(number, operator.wireValue + " operand");
            return actual -> actual instanceof Number actualNumber
                    && decimal(actualNumber, "metadata value").compareTo(expected) == 0;
        }
        return actual -> actual != null && actual.getClass() == value.getClass() && actual.equals(value);
    }

    /** The values {@code filter}, already compiled, evaluates: one for each operand, each of a list's counting. */
    private static int countConstraints(Object filter) {
        int constraints = 0;
        for (Map.Entry<?, ?> clause : ((Map<?, ?>) filter).entrySet()) {
            Operator operator = Operator.fromWireValue((String) clause.getKey());
            if (operator == Operator.AND || operator == Operator.OR) {
                for (Object child : (List<?>) clause.getValue()) {
                    constraints += countConstraints(child);
                }
            } else if (clause.getValue() instanceof Map<?, ?> operators) {
                for (Object operand : operators.values()) {
                    constraints += operand instanceof List<?> values ? values.size() : 1;
                }
            } else {
                constraints++;
            }
        }
        return constraints;
    }

    private static FilterNode all(List<FilterNode> nodes) {
        return metadata -> {
            for (FilterNode node : nodes) {
                if (!node.matches(metadata)) {
                    return false;
                }
            }
            return true;
        };
    }

    private static FilterNode any(List<FilterNode> nodes) {
        return metadata -> {
            for (FilterNode node : nodes) {
                if (node.matches(metadata)) {
                    return true;
                }
            }
            return false;
        };
    }

    private static BigDecimal decimal(Number number, String description) {
        try {
            return new BigDecimal(number.toString());
        } catch (NumberFormatException exception) {
            throw validation(description + " must be a finite number.");
        }
    }

    private static AwsException validation(String message) {
        return new AwsException("ValidationException", message, 400);
    }

    @FunctionalInterface
    private interface FilterNode {
        boolean matches(Map<String, Object> metadata);
    }

    @FunctionalInterface
    private interface ValueMatcher {
        boolean matches(Object actual);
    }

    @FunctionalInterface
    private interface ComparisonMatcher {
        boolean matches(int comparison);
    }

    private enum Operator {
        EQ("$eq"),
        NE("$ne"),
        GT("$gt"),
        GTE("$gte"),
        LT("$lt"),
        LTE("$lte"),
        STARTS_WITH("$startsWith"),
        IN("$in"),
        NIN("$nin"),
        EXISTS("$exists"),
        AND("$and"),
        OR("$or");

        private final String wireValue;

        Operator(String wireValue) {
            this.wireValue = wireValue;
        }

        private static Operator fromWireValue(String wireValue) {
            for (Operator operator : values()) {
                if (operator.wireValue.equals(wireValue)) {
                    return operator;
                }
            }
            return null;
        }
    }
}
