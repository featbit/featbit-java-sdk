package co.featbit.server;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SegmentConditionTest {
    @Test
    void segmentPropertiesIdentifyReferencesAndPreserveOrder() {
        for (String property : Arrays.asList(Evaluator.IS_IN_SEGMENT_CLAUSE, Evaluator.NOT_IN_SEGMENT_CLAUSE)) {
            for (String op : Arrays.asList(null, "", Evaluator.IS_ONE_OF_CLAUSE, Evaluator.NOT_ONE_OF_CLAUSE)) {
                DataModel.Condition condition = new DataModel.Condition(property, op, "[\"second\",\"first\",\"second\"]");
                condition.afterDeserialization();
                assertTrue(condition.getParsedValues() instanceof List);
                assertEquals(Arrays.asList("second", "first", "second"), condition.getParsedValues());
                assertTrue(flag(condition).containsSegment("first"));
                assertFalse(flag(condition).containsSegment("missing"));
            }
        }
    }

    @Test
    void blankOperatorDoesNotMakeAnOrdinaryPropertyASegmentReference() {
        for (String op : Arrays.asList(null, "", " ")) {
            DataModel.Condition condition = new DataModel.Condition("country", op, "not a JSON list");
            condition.afterDeserialization();
            assertNull(condition.getParsedValues());
            assertFalse(flag(condition).containsSegment("first"));
        }
    }

    private static DataModel.FeatureFlag flag(DataModel.Condition condition) {
        return new DataModel.FeatureFlag("id", new Date(0), false, true, "flag", "flag", "boolean",
                Collections.emptyList(), Collections.emptyList(),
                Collections.singletonList(new DataModel.TargetRule("keyId", Collections.singletonList(condition),
                        Collections.emptyList())), null, null);
    }
}
