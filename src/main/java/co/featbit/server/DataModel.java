package co.featbit.server;

import co.featbit.commons.json.JsonHelper;
import co.featbit.server.exterior.DataStorageTypes;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ImmutableMap;
import com.google.gson.annotations.JsonAdapter;
import com.google.gson.reflect.TypeToken;
import org.jetbrains.annotations.NotNull;

import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public abstract class DataModel {

    private DataModel() {
    }

    /**
     * the object is an implementation of{@link DataStorageTypes.Item}, to represent the archived data
     */
    public final static class ArchivedItem implements DataStorageTypes.Item {
        private final String id;
        private final Long timestamp;
        private final Boolean isArchived = Boolean.TRUE;

        public ArchivedItem(String id, Long timestamp) {
            this.id = id;
            this.timestamp = timestamp;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public boolean isArchived() {
            return isArchived;
        }

        @Override
        public Long getTimestamp() {
            return timestamp;
        }

        @Override
        public Integer getType() {
            return FB_ARCHIVED_ITEM;
        }

        @Override
        public int compareTo(@NotNull DataStorageTypes.Item o) {
            return timestamp.compareTo(o.getTimestamp());
        }
    }

    static class StreamingMessage {
        static final String DATA_SYNC = "data-sync";
        static final String PING = "ping";

        protected final String messageType;

        StreamingMessage(String messageType) {
            this.messageType = messageType;
        }

        public String getMessageType() {
            return messageType;
        }
    }

    static class DataSyncMessage extends StreamingMessage {
        final InternalData data;

        DataSyncMessage(Long timestamp) {
            super(timestamp == null ? PING : DATA_SYNC);
            this.data = timestamp == null ? null : new InternalData(timestamp);
        }

        static class InternalData {
            Long timestamp;

            InternalData(Long timestamp) {
                this.timestamp = timestamp;
            }
        }
    }

    static class All extends StreamingMessage {
        private final Data data;

        All(String messageType, Data data) {
            super(messageType);
            this.data = data;
        }

        public Data data() {
            return data;
        }

        boolean isProcessData() {
            return DATA_SYNC.equalsIgnoreCase(messageType) && data != null && ("full".equalsIgnoreCase(data.eventType) || "patch".equalsIgnoreCase(data.eventType));
        }
    }

    /**
     * versioned data of feature flags and related data from feature flag center
     */
    @JsonAdapter(JsonHelper.AfterJsonParseDeserializableTypeAdapterFactory.class)
    static class Data implements JsonHelper.AfterJsonParseDeserializable {
        @VisibleForTesting
        /*private*/ String eventType;
        private final List<FeatureFlag> featureFlags;
        private final List<Segment> segments;
        private Long timestamp;

        Data(String eventType, List<FeatureFlag> featureFlags, List<Segment> segments) {
            this.eventType = eventType;
            this.featureFlags = featureFlags;
            this.segments = segments;
        }

        @Override
        public void afterDeserialization() {
            long v1 = (featureFlags != null) ? featureFlags.stream().map(flag -> flag.timestamp).max(Long::compare).orElse(0L) : 0L;
            long v2 = (segments != null) ? segments.stream().map(segment -> segment.timestamp).max(Long::compare).orElse(0L) : 0L;
            timestamp = Math.max(v1, v2);
        }

        public List<FeatureFlag> getFeatureFlags() {
            return featureFlags == null ? Collections.emptyList() : featureFlags;
        }

        public List<Segment> getSegments() {
            return segments == null ? Collections.emptyList() : segments;
        }

        public String getEventType() {
            return eventType;
        }

        public Long getTimestamp() {
            return timestamp;
        }

        Map<DataStorageTypes.Category, Map<String, DataStorageTypes.Item>> toStorageType() {
            Map<String, DataStorageTypes.Item> flags = new LinkedHashMap<>();
            for (FeatureFlag flag : getFeatureFlags()) {
                DataStorageTypes.Item item = flag.isArchived ? flag.toArchivedItem() : flag;
                flags.merge(flag.getKey(), item,
                        (existing, incoming) -> existing.getTimestamp() > incoming.getTimestamp() ? existing : incoming);
            }
            Map<String, DataStorageTypes.Item> segments = new LinkedHashMap<>();
            for (Segment segment : getSegments()) {
                DataStorageTypes.Item item = segment.isArchived() ? segment.toArchivedItem() : segment;
                segments.merge(segment.getId(), item,
                        (existing, incoming) -> existing.getTimestamp() > incoming.getTimestamp() ? existing : incoming);
            }
            return ImmutableMap.of(DataStorageTypes.FEATURES, ImmutableMap.copyOf(flags),
                    DataStorageTypes.SEGMENTS, ImmutableMap.copyOf(segments));
        }
    }

    @JsonAdapter(JsonHelper.AfterJsonParseDeserializableTypeAdapterFactory.class)
    static class Segment implements DataStorageTypes.Item, JsonHelper.AfterJsonParseDeserializable {
        private final String id;
        private final Boolean isArchived;
        final Date updatedAt;
        private Long timestamp;
        private final List<String> included;
        private final List<String> excluded;
        private final List<TargetRule> rules;
        private transient Set<String> includedSet;
        private transient Set<String> excludedSet;

        Segment(String id, Boolean isArchived, Date updatedAt, List<String> included, List<String> excluded, List<TargetRule> rules) {
            this.id = id;
            this.isArchived = isArchived;
            this.updatedAt = updatedAt;
            this.included = included;
            this.excluded = excluded;
            this.rules = rules;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public boolean isArchived() {
            return isArchived != null && isArchived;
        }

        @Override
        public Long getTimestamp() {
            return timestamp;
        }

        @Override
        public Integer getType() {
            return FB_SEGMENT;
        }

        public List<String> getIncluded() {
            return included == null ? Collections.emptyList() : included;
        }

        public List<String> getExcluded() {
            return excluded == null ? Collections.emptyList() : excluded;
        }

        public List<TargetRule> getRules() {
            return rules == null ? Collections.emptyList() : rules;
        }

        public Boolean isMatchUser(String userKeyId) {
            if (excludedSet().contains(userKeyId)) {
                return Boolean.FALSE;
            }

            if (includedSet().contains(userKeyId)) {
                return Boolean.TRUE;
            }
            // if no included or excluded, then it's to match rules
            return null;
        }

        private Set<String> includedSet() {
            return includedSet == null ? toSet(getIncluded()) : includedSet;
        }

        private Set<String> excludedSet() {
            return excludedSet == null ? toSet(getExcluded()) : excludedSet;
        }

        public DataStorageTypes.Item toArchivedItem() {
            return new ArchivedItem(this.id, this.timestamp);
        }

        @Override
        public void afterDeserialization() {
            this.timestamp = updatedAt.getTime();
            this.includedSet = toSet(getIncluded());
            this.excludedSet = toSet(getExcluded());
        }

        @Override
        public int compareTo(@NotNull DataStorageTypes.Item o) {
            return timestamp.compareTo(o.getTimestamp());
        }
    }

    @JsonAdapter(JsonHelper.AfterJsonParseDeserializableTypeAdapterFactory.class)
    static class FeatureFlag implements DataStorageTypes.Item, JsonHelper.AfterJsonParseDeserializable {
        final String id;
        final Date updatedAt;
        private Long timestamp;
        private final boolean isArchived;
        // Missing values from older servers keep evaluation event collection enabled.
        private Boolean insightsEnabled;
        private final boolean isEnabled;
        private final String name;
        private final String key;
        private final String variationType;
        private final List<Variation> variations;
        public final List<TargetUser> targetUsers;
        private final List<TargetRule> rules;
        private final Fallthrough fallthrough;
        private final String disabledVariationId;
        private transient Map<String, Variation> variationMap;

        FeatureFlag(String id, Date updatedAt, boolean isArchived, boolean isEnabled, String name, String key, String variationType, List<Variation> variations, List<TargetUser> targetUsers, List<TargetRule> rules, Fallthrough fallthrough, String disabledVariationId) {
            this.id = id;
            this.updatedAt = updatedAt;
            this.isArchived = isArchived;
            this.isEnabled = isEnabled;
            this.name = name;
            this.key = key;
            this.variationType = variationType;
            this.variations = variations;
            this.targetUsers = targetUsers;
            this.rules = rules;
            this.fallthrough = fallthrough;
            this.disabledVariationId = disabledVariationId;
        }

        public DataStorageTypes.Item toArchivedItem() {
            return new ArchivedItem(this.key, this.timestamp);
        }

        @Override
        public String getId() {
            return key;
        }

        @Override
        public boolean isArchived() {
            return isArchived;
        }

        @Override
        public Long getTimestamp() {
            return timestamp;
        }

        @Override
        public Integer getType() {
            return FB_FEATURE_FLAG;
        }

        public boolean isInsightsEnabled() {
            return !Boolean.FALSE.equals(insightsEnabled);
        }

        public boolean isEnabled() {
            return isEnabled;
        }

        public List<Variation> getVariations() {
            return variations == null ? Collections.emptyList() : variations;
        }

        public Variation getVariation(String id) {
            return variationMap.get(id);
        }

        public List<TargetUser> getTargetUsers() {
            return targetUsers == null ? Collections.emptyList() : targetUsers;
        }

        public List<TargetRule> getRules() {
            return rules == null ? Collections.emptyList() : rules;
        }

        public Fallthrough getFallthrough() {
            return fallthrough;
        }

        public String getDisabledVariationId() {
            return disabledVariationId;
        }

        public String getName() {
            return name;
        }

        public String getKey() {
            return key;
        }

        public String getVariationType() {
            return variationType;
        }

        Boolean containsSegment(String segmentId) {
            return getRules().stream()
                    .flatMap(rule -> rule.getConditions().stream())
                    .filter(cond -> Evaluator.IS_IN_SEGMENT_CLAUSE.equals(cond.getProperty())
                            || Evaluator.NOT_IN_SEGMENT_CLAUSE.equals(cond.getProperty()))
                    .flatMap(cond -> {
                        List<String> segments = JsonHelper
                                .deserialize(cond.getValue(), new TypeToken<List<String>>() {
                                }.getType());
                        return segments.stream();
                    }).collect(Collectors.toList()).contains(segmentId);
        }

        @Override
        public void afterDeserialization() {
            this.timestamp = updatedAt.getTime();
            if (!isArchived) {
                ImmutableMap.Builder<String, Variation> builder = ImmutableMap.builder();
                for (Variation variation : getVariations()) {
                    builder.put(variation.id, variation);
                }
                this.variationMap = builder.build();
            }
        }

        @Override
        public int compareTo(@NotNull DataStorageTypes.Item o) {
            return timestamp.compareTo(o.getTimestamp());
        }
    }

    static final class Variation {
        private final String id;
        private final String value;

        Variation(String id, String value) {
            this.id = id;
            this.value = value;
        }

        public String getId() {
            return id;
        }

        public String getValue() {
            return value;
        }
    }

    @JsonAdapter(JsonHelper.AfterJsonParseDeserializableTypeAdapterFactory.class)
    static final class TargetUser implements JsonHelper.AfterJsonParseDeserializable {
        private final List<String> keyIds;

        private final String variationId;

        private transient Set<String> keyIdSet;

        public TargetUser(List<String> keyIds, String variationId) {
            this.keyIds = keyIds;
            this.variationId = variationId;
        }

        public List<String> getKeyIds() {
            return keyIds == null ? Collections.emptyList() : keyIds;
        }

        public String getVariationId() {
            return variationId;
        }

        public boolean isTargeted(String user) {
            return (keyIdSet == null ? toSet(getKeyIds()) : keyIdSet).contains(user);
        }

        @Override
        public void afterDeserialization() {
            this.keyIdSet = toSet(getKeyIds());
        }
    }

    static final class TargetRule {
        private final String dispatchKey;

        private final List<Condition> conditions;

        private final List<RolloutVariation> variations;

        TargetRule(String dispatchKey, List<Condition> conditions, List<RolloutVariation> variations) {
            this.dispatchKey = dispatchKey;
            this.conditions = conditions;
            this.variations = variations;
        }

        public List<Condition> getConditions() {
            return conditions == null ? Collections.emptyList() : conditions;
        }

        public List<RolloutVariation> getVariations() {
            return variations == null ? Collections.emptyList() : variations;
        }

        public String getDispatchKey() {
            return dispatchKey;
        }
    }

    @JsonAdapter(JsonHelper.AfterJsonParseDeserializableTypeAdapterFactory.class)
    static final class Condition implements JsonHelper.AfterJsonParseDeserializable {
        private final String property;

        private final String op;

        private final String value;

        // the parsed value of a list operator, built once per sync; null when the value is not a list
        private transient Collection<String> parsedValues;

        // Parsed once per synchronized condition; null also represents an invalid rule value.
        private transient List<SemanticVersion> parsedSemanticVersions;
        private transient SemanticVersion parsedSemanticVersion;

        Condition(String property, String op, String value) {
            this.property = property;
            this.op = op;
            this.value = value;
        }

        public String getProperty() {
            return property;
        }

        public String getOp() {
            return op;
        }

        public String getValue() {
            return value;
        }

        Collection<String> getParsedValues() {
            return parsedValues;
        }

        List<SemanticVersion> getParsedSemanticVersions() {
            return parsedSemanticVersions;
        }

        SemanticVersion getParsedSemanticVersion() {
            return parsedSemanticVersion;
        }

        @Override
        public void afterDeserialization() {
            if (Evaluator.SEMVER_IS_ONE_OF_CLAUSE.equals(op) || Evaluator.SEMVER_NOT_ONE_OF_CLAUSE.equals(op)) {
                List<SemanticVersion> versions = SemanticVersion.parseList(value);
                parsedSemanticVersions = versions == null ? null : Collections.unmodifiableList(versions);
                return;
            }
            if (Evaluator.SEMVER_LT_CLAUSE.equals(op) || Evaluator.SEMVER_LE_CLAUSE.equals(op)
                    || Evaluator.SEMVER_GT_CLAUSE.equals(op) || Evaluator.SEMVER_GE_CLAUSE.equals(op)) {
                parsedSemanticVersion = SemanticVersion.parse(value);
                return;
            }
            // Segment conditions are identified by their property.
            boolean inSegment = Evaluator.IS_IN_SEGMENT_CLAUSE.equals(property)
                    || Evaluator.NOT_IN_SEGMENT_CLAUSE.equals(property);
            boolean oneOf = Evaluator.IS_ONE_OF_CLAUSE.equals(op) || Evaluator.NOT_ONE_OF_CLAUSE.equals(op);
            if (!oneOf && !inSegment) {
                return;
            }
            try {
                List<String> values = JsonHelper.deserialize(value, new TypeToken<List<String>>() {
                }.getType());
                // segments are checked in the listed order and evaluation stops at the first match, so keep that order
                parsedValues = values == null ? null : oneOf ? toSet(values) : Collections.unmodifiableList(values);
            } catch (RuntimeException e) {
                // leave it to evaluation, which keeps the original behavior for an invalid value
                parsedValues = null;
            }
        }
    }

    private static Set<String> toSet(List<String> values) {
        return Collections.unmodifiableSet(new HashSet<>(values));
    }

    static final class RolloutVariation {
        private final String id;

        private final double[] rollout;

        RolloutVariation(String id, double[] rollout) {
            this.id = id;
            this.rollout = rollout;
        }

        public String getId() {
            return id;
        }

        public double[] getRollout() {
            return rollout;
        }
    }

    static final class Fallthrough {
        private final String dispatchKey;

        private final List<RolloutVariation> variations;

        Fallthrough(String dispatchKey, List<RolloutVariation> variations) {
            this.dispatchKey = dispatchKey;
            this.variations = variations;
        }

        public List<RolloutVariation> getVariations() {
            return variations == null ? Collections.emptyList() : variations;
        }

        public String getDispatchKey() {
            return dispatchKey;
        }
    }

    static class DataExposer {
        private final List<FeatureFlag> featureFlags;
        private final List<Segment> segments;

        public DataExposer(List<FeatureFlag> featureFlags, List<Segment> segments) {
            this.featureFlags = featureFlags;
            this.segments = segments;
        }

        public List<FeatureFlag> getFeatureFlags() {
            return featureFlags;
        }

        public List<Segment> getSegments() {
            return segments;
        }
    }

}
