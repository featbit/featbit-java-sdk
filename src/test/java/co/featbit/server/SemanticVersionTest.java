package co.featbit.server;

import co.featbit.commons.json.JsonHelper;
import co.featbit.commons.model.FBUser;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SemanticVersionTest {
    private static final String[] OPS = {"SemVerIsOneOf", "SemVerNotOneOf", "SemVerLessThan",
            "SemVerLessEqualThan", "SemVerBiggerThan", "SemVerBiggerEqualThan"};

    @Test
    void synchronizedRuleCachesAreImmutableAndExcludedFromJson() {
        for (String op : OPS) {
            String value = op.equals(OPS[0]) || op.equals(OPS[1]) ? "[\"4\",\"5-beta\"]" : "4";
            String json = JsonHelper.serialize(condition(op, value));
            DataModel.Condition parsed = JsonHelper.deserialize(json, DataModel.Condition.class);
            assertEquals(json, JsonHelper.serialize(parsed));
            if (op.equals(OPS[0]) || op.equals(OPS[1])) {
                List<SemanticVersion> versions = parsed.getParsedSemanticVersions();
                assertEquals(2, versions.size());
                assertEquals(0, SemanticVersion.parse("4").compareTo(versions.get(0)));
                assertEquals(0, SemanticVersion.parse("5-beta").compareTo(versions.get(1)));
                assertThrows(UnsupportedOperationException.class, () -> versions.clear());
                assertNull(parsed.getParsedSemanticVersion());
            } else {
                assertEquals(0, SemanticVersion.parse("4").compareTo(parsed.getParsedSemanticVersion()));
                assertNull(parsed.getParsedSemanticVersions());
            }
        }
    }

    @Test
    void synchronizedRuleUpdatesReplaceValidAndInvalidCaches() {
        for (int i = 0; i < OPS.length; i++) {
            DataModel.Condition previous = null;
            for (String version : new String[]{"4", "invalid", "5"}) {
                String value = i < 2 ? JsonHelper.serialize(Collections.singletonList(version)) : version;
                DataModel.Condition current = JsonHelper.deserialize(
                        JsonHelper.serialize(condition(OPS[i], value)), DataModel.Condition.class);
                if (version.equals("invalid")) {
                    assertNull(current.getParsedSemanticVersions());
                    assertNull(current.getParsedSemanticVersion());
                    // A newly synchronized invalid rule must not affect the previous snapshot.
                    SemanticVersion old = i < 2 ? previous.getParsedSemanticVersions().get(0)
                            : previous.getParsedSemanticVersion();
                    assertEquals(0, SemanticVersion.parse("4").compareTo(old));
                } else {
                    SemanticVersion cached = i < 2 ? current.getParsedSemanticVersions().get(0)
                            : current.getParsedSemanticVersion();
                    assertEquals(0, SemanticVersion.parse(version).compareTo(cached));
                }
                previous = current;
            }
        }
    }

    @Test
    void validatesVersions() {
        for (String value : new String[]{"0", "1.2", "4-beta.1", "4+build.2", "4-beta.1+build.2",
                "4.2-beta+build", "1.2.3", "1.2.3-beta.2+build.01", "1.2.3-01a", "1.2-beta", "1--"}) {
            assertNotNull(SemanticVersion.parse(value), value);
        }
        for (String value : new String[]{null, "", "04", "4.", "4..0", "4.01", "4-01", "4-", "4+",
                "4-beta..1", "4+build..1", "4\n", "1.2.3.4", "v1.2.3", " 1.2.3", "1.2.3 ",
                "^1.2.3", "１.2.3", "1+build+extra", "1-beta_1", "1.2.03"}) {
            assertNull(SemanticVersion.parse(value), value);
        }
    }

    @Test
    void comparesVersionsWithoutNumericOverflow() {
        String[][] cases = {{"4", "4.0.0", "0"}, {"4.0", "4", "0"},
                {"4-beta.1", "4.0.0-beta.1", "0"}, {"4+build.2", "4.0.0", "0"},
                {"4.2-beta+build", "4.2.0-beta", "0"}, {"4-beta.1", "4", "-1"},
                {"4", "3.99.99", "1"}, {"1.10.0", "1.9.0", "1"}, {"1.2.4", "1.2.3", "1"},
                {"1.2.0-beta.2", "1.2.0-beta.10", "-1"}, {"1.3.0-beta.1", "1.2.0", "1"},
                {"1.2.0-1", "1.2.0-alpha", "-1"}, {"1.2.0-alpha", "1.2.0-alpha.1", "-1"},
                {"1.2.0-A", "1.2.0-a", "-1"},
                {"99999999999999999999.0.0", "99999999999999999998.0.0", "1"},
                {"1-99999999999999999999", "1-99999999999999999998", "1"}};
        for (String[] row : cases) {
            SemanticVersion left = SemanticVersion.parse(row[0]);
            SemanticVersion right = SemanticVersion.parse(row[1]);
            int expected = Integer.parseInt(row[2]);
            assertEquals(expected, Integer.signum(left.compareTo(right)), Arrays.toString(row));
            assertEquals(-expected, Integer.signum(right.compareTo(left)), Arrays.toString(row));
        }
        String[] precedence = {"1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta",
                "1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0"};
        for (int i = 0; i < precedence.length - 1; i++) {
            assertTrue(SemanticVersion.parse(precedence[i]).compareTo(SemanticVersion.parse(precedence[i + 1])) < 0);
        }
    }

    @Test
    void acceptsLongVersionsAndLists() {
        String large = String.join("", Collections.nCopies(257, "1"));
        assertNotNull(SemanticVersion.parse(large + ".0.0"));
        assertEquals(101, SemanticVersion.parseList(JsonHelper.serialize(Collections.nCopies(101, "1.2"))).size());
    }

    @TestFactory
    List<DynamicTest> operatorsMatchThroughFlagAndSegmentEvaluation() {
        List<DynamicTest> tests = new ArrayList<>();
        String[] users = {"3.9.9", "4", "4.2.0-beta.1", "4.2", "4.2.0", "4.2.0+build.2", "5", "v4.2.0", null};
        Integer[] comparisons = {-1, -1, -1, 0, 0, 0, 1, null, null};
        for (boolean segment : new boolean[]{false, true}) {
            for (int i = 0; i < users.length; i++) {
                final String user = users[i];
                Integer comparison = comparisons[i];
                boolean[] expected = comparison == null ? new boolean[6] : new boolean[]{comparison == 0,
                        comparison != 0, comparison < 0, comparison <= 0, comparison > 0, comparison >= 0};
                for (int j = 0; j < OPS.length; j++) {
                    final String op = OPS[j];
                    final boolean matches = expected[j];
                    final String rule = j < 2 ? "[\"3.0\",\"4.2.0\"]" : "4.2.0";
                    tests.add(DynamicTest.dynamicTest(op + " " + user + " segment=" + segment,
                            () -> assertEvaluation(user, Collections.singletonList(condition(op, rule)), segment, matches)));
                }
            }
        }
        return tests;
    }

    @Test
    void matchesVersionRangeInFlagsAndSegments() {
        List<DataModel.Condition> conditions = Arrays.asList(condition("SemVerBiggerEqualThan", "4"),
                condition("SemVerLessThan", "5"));
        for (boolean segment : new boolean[]{false, true}) {
            for (String version : new String[]{"4", "4.2-beta.1", "4.2+build.2"}) {
                assertEvaluation(version, conditions, segment, true);
            }
            for (String version : new String[]{"3.9.9", "5", "v4", null}) {
                assertEvaluation(version, conditions, segment, false);
            }
        }
    }

    @Test
    void invalidListsNeverMatchIncludingNegativeMembership() {
        for (String value : new String[]{null, "", "[]", "null", "[1]", "[null]", "[true]", "[{}]",
                "[\"4\",\"bad\"]", "[\"3\",\"bad\"]", "bad", "{}", "\"4\"", "['4']", "[4]",
                "[\"4\",]", "[\"4\"] trailing", "/*comment*/[\"4\"]", "[\"4\"] [\"5\"]"}) {
            for (String op : Arrays.copyOf(OPS, 2)) {
                assertEvaluation("4", Collections.singletonList(condition(op, value)), false, false);
            }
        }
    }

    @Test
    void malformedJsonListsDoNotMatchOrInterruptEvaluation() {
        for (String value : new String[]{"\uFEFF[\"4\"]", "[\"\\uZZZZ\"]", "[\"4\",\"\\uZZZZ\"]"}) {
            assertNull(SemanticVersion.parseList(value));
            for (String op : Arrays.copyOf(OPS, 2)) {
                for (String version : new String[]{"4", "5"}) {
                    for (boolean segment : new boolean[]{false, true}) {
                        assertEvaluation(version, Collections.singletonList(condition(op, value)), segment, false);
                    }
                }
            }
        }
    }

    @Test
    void validJsonWhitespaceAndUnicodeEscapesRemainSupported() {
        for (String value : new String[]{" \t\r\n[\"4\"] \t\r\n", "[\"\\u0034\"]"}) {
            assertEquals(1, SemanticVersion.parseList(value).size());
            for (boolean segment : new boolean[]{false, true}) {
                assertEvaluation("4", Collections.singletonList(condition(OPS[0], value)), segment, true);
                assertEvaluation("4", Collections.singletonList(condition(OPS[1], value)), segment, false);
                assertEvaluation("5", Collections.singletonList(condition(OPS[1], value)), segment, true);
            }
        }
    }

    @Test
    void invalidVersionsNeverMatch() {
        for (String invalid : new String[]{null, "", "invalid", "01.2.3", "１.2.3"}) {
            for (int i = 0; i < OPS.length; i++) {
                assertEvaluation(invalid, Collections.singletonList(condition(OPS[i], i < 2 ? "[\"4\"]" : "4")), false, false);
                if (i >= 2) {
                    assertEvaluation("4", Collections.singletonList(condition(OPS[i], invalid)), false, false);
                }
            }
        }
    }

    private static DataModel.Condition condition(String op, String value) {
        return new DataModel.Condition("appVersion", op, value);
    }

    private static void assertEvaluation(String version, List<DataModel.Condition> conditions, boolean throughSegment, boolean expected) {
        if (throughSegment) {
            assertEvaluation(version, conditions, "User is in segment", expected);
            assertEvaluation(version, conditions, "User is not in segment", !expected);
        } else {
            assertEvaluation(version, conditions, null, expected);
        }
    }

    private static void assertEvaluation(String version, List<DataModel.Condition> conditions,
                                         String segmentProperty, boolean expected) {
        DataModel.Segment segment = new DataModel.Segment("version-segment", false, new Date(0),
                Collections.emptyList(), Collections.emptyList(),
                Collections.singletonList(new DataModel.TargetRule(null, conditions, Collections.emptyList())));
        List<DataModel.Condition> flagConditions = segmentProperty != null
                ? Collections.singletonList(new DataModel.Condition(segmentProperty, "", "[\"version-segment\"]")) : conditions;
        DataModel.FeatureFlag flag = new DataModel.FeatureFlag("flag-id", new Date(0), false, true, "version flag", "version-flag", "boolean",
                Arrays.asList(new DataModel.Variation("on", "true"), new DataModel.Variation("off", "false")), Collections.emptyList(),
                Collections.singletonList(new DataModel.TargetRule("keyId", flagConditions,
                        Collections.singletonList(new DataModel.RolloutVariation("on", new double[]{0, 1})))),
                new DataModel.Fallthrough("keyId", Collections.singletonList(new DataModel.RolloutVariation("off", new double[]{0, 1}))), "off");
        // Exercise the same deserialization hooks used for synchronized flag and segment data.
        DataModel.FeatureFlag parsedFlag = JsonHelper.deserialize(JsonHelper.serialize(flag), DataModel.FeatureFlag.class);
        DataModel.Segment parsedSegment = JsonHelper.deserialize(JsonHelper.serialize(segment), DataModel.Segment.class);
        if (segmentProperty != null) {
            assertTrue(parsedFlag.containsSegment("version-segment"));
            assertTrue(parsedFlag.getRules().get(0).getConditions().get(0).getParsedValues() instanceof List);
        }
        Evaluator evaluator = new EvaluatorImp(key -> parsedFlag, key -> parsedSegment);
        FBUser.Builder builder = new FBUser.Builder("semver-user").userName("SemVer user");
        if (version != null) builder.custom("appVersion", version);
        Evaluator.EvalResult result = evaluator.evaluate(parsedFlag, builder.build(), null);
        assertEquals(Boolean.toString(expected), result.getValue());
        assertEquals(expected ? Evaluator.REASON_RULE_MATCH : Evaluator.REASON_FALLTHROUGH, result.getReason());
    }
}
