package co.featbit.server;

import co.featbit.commons.json.JsonHelper;
import co.featbit.commons.model.FBUser;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

final class EvaluatorImp extends Evaluator {

    EvaluatorImp(Getter<DataModel.FeatureFlag> flagGetter, Getter<DataModel.Segment> segmentGetter) {
        super(flagGetter, segmentGetter);
    }

    @Override
    EvalResult evaluate(DataModel.FeatureFlag flag, FBUser user, InsightTypes.Event event) {
        if (user == null || flag == null) {
            throw new IllegalArgumentException("null flag or empty user");
        }
        return matchUserVariation(flag, user, event);

    }

    private EvalResult matchUserVariation(DataModel.FeatureFlag flag, FBUser user, InsightTypes.Event event) {
        //return a value when flag is off or not match prerequisite rule
        EvalResult er = null;
        try {
            er = matchFeatureFlagDisabledUserVariation(flag);
            if (er != null) {
                return er;
            }
            //return the value of target user
            er = matchTargetedUserVariation(flag, user);
            if (er != null) return er;

            //return the value of matched rule
            er = matchConditionedUserVariation(flag, user);
            if (er != null) {
                return er;
            }
            //get value from default rule
            er = matchFallThroughUserVariation(flag, user);
            return er;
        } finally {
            if (er != null) {
                logger.info("FB JAVA SDK: User {}, Feature Flag {}, Flag Value {}", user.getKey(), flag.getKey(), er.getValue());
                if (event != null) {
                    event.add(InsightTypes.FlagEventVariation.of(flag.getKey(), er));
                }
            }
        }
    }

    private EvalResult matchFeatureFlagDisabledUserVariation(DataModel.FeatureFlag flag) {
        // case flag is off
        if (!flag.isEnabled()) {
            return EvalResult.of(flag.getVariationType(),
                    flag.getVariation(flag.getDisabledVariationId()),
                    REASON_FLAG_OFF,
                    flag.getKey(), flag.getName());
        }
        return null;
    }

    private EvalResult matchTargetedUserVariation(DataModel.FeatureFlag featureFlag, FBUser user) {
        return featureFlag.getTargetUsers().stream()
                .filter(target -> target.isTargeted(user.getKey()))
                .findFirst()
                .map(target -> EvalResult.of(featureFlag.getVariationType(),
                        featureFlag.getVariation(target.getVariationId()),
                        REASON_TARGET_MATCH,
                        featureFlag.getKey(),
                        featureFlag.getName()))
                .orElse(null);
    }

    private EvalResult matchConditionedUserVariation(DataModel.FeatureFlag featureFlag, FBUser user) {
        DataModel.TargetRule targetRule = featureFlag.getRules().stream().filter(rule -> ifUserMatchRule(user, rule.getConditions())).findFirst().orElse(null);
        // optional flatmap can't infer inner type of collection
        return targetRule == null ? null : getRollOutVariationOption(featureFlag,
                targetRule.getVariations(),
                user,
                REASON_RULE_MATCH,
                targetRule.getDispatchKey());
    }

    private boolean ifUserMatchRule(FBUser user, List<DataModel.Condition> conditions) {
        return conditions.stream().allMatch(condition -> ifUserMatchClause(user, condition));
    }

    private boolean ifUserMatchClause(FBUser user, DataModel.Condition condition) {
        // Segment membership is identified by the property, even when the server supplies an op.
        if (IS_IN_SEGMENT_CLAUSE.equals(condition.getProperty())) {
            return inSegmentClause(user, condition);
        } else if (NOT_IN_SEGMENT_CLAUSE.equals(condition.getProperty())) {
            return !inSegmentClause(user, condition);
        }
        String op = condition.getOp();
        if (StringUtils.isBlank(op)) {
            return false;
        }
        if (op.equals(SEMVER_IS_ONE_OF_CLAUSE) || op.equals(SEMVER_NOT_ONE_OF_CLAUSE)
                || op.equals(SEMVER_LT_CLAUSE) || op.equals(SEMVER_LE_CLAUSE)
                || op.equals(SEMVER_GT_CLAUSE) || op.equals(SEMVER_GE_CLAUSE)) {
            return semanticVersionClause(user, condition);
        } else if (op.contains(THAN_CLAUSE)) {
            return thanClause(user, condition);
        } else if (op.equals(EQ_CLAUSE)) {
            return equalsClause(user, condition);
        } else if (op.equals(NEQ_CLAUSE)) {
            return !equalsClause(user, condition);
        } else if (op.equals(CONTAINS_CLAUSE)) {
            return containsClause(user, condition);
        } else if (op.equals(NOT_CONTAIN_CLAUSE)) {
            return !containsClause(user, condition);
        } else if (op.equals(IS_ONE_OF_CLAUSE)) {
            return oneOfClause(user, condition);
        } else if (op.equals(NOT_ONE_OF_CLAUSE)) {
            return !oneOfClause(user, condition);
        } else if (op.equals(STARTS_WITH_CLAUSE)) {
            return startsWithClause(user, condition);
        } else if (op.equals(ENDS_WITH_CLAUSE)) {
            return endsWithClause(user, condition);
        } else if (op.equals(IS_TRUE_CLAUSE)) {
            return trueClause(user, condition);
        } else if (op.equals(IS_FALSE_CLAUSE)) {
            return falseClause(user, condition);
        } else if (op.equals(MATCH_REGEX_CLAUSE)) {
            return matchRegExClause(user, condition);
        } else if (op.equals(NOT_MATCH_REGEX_CLAUSE)) {
            return !matchRegExClause(user, condition);
        } else if (op.equals(IS_IN_SEGMENT_CLAUSE)) {
            return inSegmentClause(user, condition);
        } else if (op.equals(NOT_IN_SEGMENT_CLAUSE)) {
            return !inSegmentClause(user, condition);
        }
        return false;
    }

    /**
     * Checks whether the user's version matches a SemVer rule condition.
     *
     * @param user the user whose attribute provides the version
     * @param condition the SemVer operator and rule value: a JSON array of version strings
     *                  for IsOneOf/NotOneOf, or a single version for comparisons
     * @return true when the condition matches; false for invalid versions, invalid or empty lists,
     *         or unsupported operators
     */
    private boolean semanticVersionClause(FBUser user, DataModel.Condition condition) {
        SemanticVersion version = SemanticVersion.parse(user.getProperty(condition.getProperty()));
        if (version == null) return false;

        String op = condition.getOp();
        if (SEMVER_IS_ONE_OF_CLAUSE.equals(op) || SEMVER_NOT_ONE_OF_CLAUSE.equals(op)) {
            List<SemanticVersion> versions = SemanticVersion.parseList(condition.getValue());
            // Invalid or empty lists never match, even for NotOneOf.
            if (versions == null) return false;
            // Compare versions rather than raw strings: "4", "4.0.0", and "4.0.0+build.1"
            // are equal because missing components default to zero and build metadata is ignored.
            boolean matches = versions.stream().anyMatch(candidate -> version.compareTo(candidate) == 0);
            return SEMVER_IS_ONE_OF_CLAUSE.equals(op) ? matches : !matches;
        }

        // <, <=, >, and >= compare against a single version.
        SemanticVersion rule = SemanticVersion.parse(condition.getValue());
        if (rule == null) return false;
        // compareTo handles numeric components and pre-release identifiers. A negative result
        // means the user's version is smaller, zero means equal, and a positive result means greater.
        int comparison = version.compareTo(rule);
        switch (op) {
            case SEMVER_LT_CLAUSE: return comparison < 0;
            case SEMVER_LE_CLAUSE: return comparison <= 0;
            case SEMVER_GT_CLAUSE: return comparison > 0;
            case SEMVER_GE_CLAUSE: return comparison >= 0;
            default: return false;
        }
    }

    private boolean inSegmentClause(FBUser user, DataModel.Condition condition) {
        String pv = user.getKey();
        try {
            Collection<String> segments = condition.getParsedValues();
            if (segments == null) {
                segments = JsonHelper.deserialize(condition.getValue(), new TypeToken<List<String>>() {
                }.getType());
            }
            return segments.stream().map(segmentGetter::get).anyMatch(segment -> {
                if (segment == null) {
                    return false;
                }
                Boolean userInSegment = segment.isMatchUser(pv);
                if (userInSegment == null) {
                    return segment
                            .getRules()
                            .stream()
                            .anyMatch(rule -> ifUserMatchRule(user, rule.getConditions()));
                }
                return userInSegment;
            });
        } catch (JsonParseException e) {
            return false;
        }
    }

    private boolean trueClause(FBUser user, DataModel.Condition condition) {
        String pv = user.getProperty(condition.getProperty());
        return pv != null && pv.equalsIgnoreCase("true");
    }

    private boolean falseClause(FBUser user, DataModel.Condition condition) {
        String pv = user.getProperty(condition.getProperty());
        return pv != null && pv.equalsIgnoreCase("false");
    }

    private boolean matchRegExClause(FBUser user, DataModel.Condition condition) {
        String pv = user.getProperty(condition.getProperty());
        String condValue = condition.getValue();
        return pv != null && condValue != null && Pattern.compile(condValue).matcher(pv).matches();
    }

    private boolean endsWithClause(FBUser user, DataModel.Condition condition) {
        String pv = user.getProperty(condition.getProperty());
        String condValue = condition.getValue();
        return pv != null && pv.endsWith(condValue);
    }

    private boolean startsWithClause(FBUser user, DataModel.Condition condition) {
        String pv = user.getProperty(condition.getProperty());
        String condValue = condition.getValue();
        return pv != null && pv.startsWith(condValue);
    }

    private boolean thanClause(FBUser user, DataModel.Condition condition) {
        String pv = user.getProperty(condition.getProperty());
        String condValue = condition.getValue();
        if (!StringUtils.isNumeric(pv) || !StringUtils.isNumeric(condValue)) {
            return false;
        }
        double pvNumber = new BigDecimal(pv).setScale(5, RoundingMode.HALF_UP).doubleValue();
        double cvNumber = new BigDecimal(condValue).setScale(5, RoundingMode.HALF_UP).doubleValue();
        switch (condition.getOp()) {
            case GE_CLAUSE:
                return pvNumber >= cvNumber;
            case GT_CLAUSE:
                return pvNumber > cvNumber;
            case LE_CLAUSE:
                return pvNumber <= cvNumber;
            case LT_CLAUSE:
                return pvNumber < cvNumber;
            default:
                return false;
        }
    }

    private boolean equalsClause(FBUser user, DataModel.Condition condition) {
        String pv = user.getProperty(condition.getProperty());
        String condValue = condition.getValue();
        return condValue != null && condValue.equals(pv);
    }

    private boolean containsClause(FBUser user, DataModel.Condition condition) {
        String pv = user.getProperty(condition.getProperty());
        String condValue = condition.getValue();
        return pv != null && pv.contains(condValue);
    }

    private boolean oneOfClause(FBUser user, DataModel.Condition condition) {
        String pv = user.getProperty(condition.getProperty());
        try {
            Collection<String> clauseValues = condition.getParsedValues();
            if (clauseValues == null) {
                clauseValues = JsonHelper.deserialize(condition.getValue(), new TypeToken<List<String>>() {
                }.getType());
            }
            return pv != null && clauseValues.contains(pv);
        } catch (JsonParseException e) {
            return false;
        }
    }

    private EvalResult matchFallThroughUserVariation(DataModel.FeatureFlag featureFlag, FBUser user) {
        DataModel.Fallthrough fallthrough = featureFlag.getFallthrough();
        return getRollOutVariationOption(
                featureFlag,
                fallthrough.getVariations(),
                user,
                REASON_FALLTHROUGH,
                fallthrough.getDispatchKey());
    }

    private EvalResult getRollOutVariationOption(DataModel.FeatureFlag featureFlag,
                                                 Collection<DataModel.RolloutVariation> rollouts,
                                                 FBUser user,
                                                 String reason,
                                                 String dispatchKey) {
        dispatchKey = StringUtils.isEmpty(dispatchKey) ? "keyid" : dispatchKey;
        String userAttr = user.getProperty(dispatchKey);
        userAttr = userAttr == null ? "" : userAttr;
        String dispatchKeyValue = String.join("", featureFlag.getKey(), userAttr);
        return rollouts.stream()
                .filter(rollout -> VariationSplittingAlgorithm.ifKeyBelongsPercentage(dispatchKeyValue, rollout.getRollout()))
                .findFirst()
                .map(rollout -> EvalResult.of(featureFlag.getVariationType(),
                        featureFlag.getVariation(rollout.getId()),
                        reason,
                        featureFlag.getKey(),
                        featureFlag.getName()))
                .orElse(null);
    }
}
