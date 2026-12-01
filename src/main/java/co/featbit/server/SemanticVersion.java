package co.featbit.server;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Parses and compares versions using SemVer 2.0 rules.
 * As an extension to the standard, missing minor and patch numbers default to zero,
 * including versions with suffixes: "4-beta.1" is treated as "4.0.0-beta.1".
 *
 * <p>See <a href="https://semver.org/">the SemVer 2.0 specification</a>,
 * especially section 11 for version comparison rules.</p>
 */
final class SemanticVersion implements Comparable<SemanticVersion> {
    private static final Pattern NUMBER = Pattern.compile("0|[1-9][0-9]*");
    private static final Pattern IDENTIFIER = Pattern.compile("[0-9A-Za-z-]+");
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    // Major, minor and patch components, e.g. "4.2" becomes ["4", "2", "0"].
    private final String[] components;

    // Dot-separated pre-release identifiers, e.g. "beta.1" becomes ["beta", "1"];
    // empty for a release without a pre-release suffix.
    private final String[] prerelease;

    private SemanticVersion(String[] components, String[] prerelease) {
        this.components = components;
        this.prerelease = prerelease;
    }

    // Split and validate identifiers separately to avoid recursive regex matching on long versions.
    static SemanticVersion parse(String value) {
        if (value == null || value.isEmpty()) return null;
        int build = value.indexOf('+');
        if (build >= 0) {
            if (!validIdentifiers(value.substring(build + 1), false)) return null;
            value = value.substring(0, build);
        }
        String[] prerelease = new String[0];
        int suffix = value.indexOf('-');
        if (suffix >= 0) {
            String identifiers = value.substring(suffix + 1);
            if (!validIdentifiers(identifiers, true)) return null;
            prerelease = identifiers.split("\\.");
            value = value.substring(0, suffix);
        }
        String[] parts = value.split("\\.", -1);
        if (parts.length > 3) return null;
        String[] components = {"0", "0", "0"};
        for (int i = 0; i < parts.length; i++) {
            if (!NUMBER.matcher(parts[i]).matches()) return null;
            components[i] = parts[i];
        }
        return new SemanticVersion(components, prerelease);
    }

    private static boolean validIdentifiers(String value, boolean prerelease) {
        for (String identifier : value.split("\\.", -1)) {
            if (!IDENTIFIER.matcher(identifier).matches()) return false;
            if (prerelease && DIGITS.matcher(identifier).matches()
                    && !NUMBER.matcher(identifier).matches()) return false;
        }
        return true;
    }

    static List<SemanticVersion> parseList(String value) {
        if (value == null) return null;
        // Gson skips a leading BOM even in strict mode; the Evaluation Server rejects it.
        if (value.startsWith("\uFEFF")) return null;
        // Gson's ordinary deserialization accepts nonstandard JSON and coerces numbers to strings.
        // Read strictly so malformed lists have the same behavior as the Evaluation Server.
        try (JsonReader reader = new JsonReader(new StringReader(value))) {
            reader.setLenient(false);
            if (reader.peek() != JsonToken.BEGIN_ARRAY) return null;
            reader.beginArray();
            List<SemanticVersion> versions = new ArrayList<>();
            while (reader.hasNext()) {
                if (reader.peek() != JsonToken.STRING) return null;
                SemanticVersion version = parse(reader.nextString());
                if (version == null) return null;
                versions.add(version);
            }
            reader.endArray();
            return reader.peek() == JsonToken.END_DOCUMENT && !versions.isEmpty() ? versions : null;
        } catch (IOException | IllegalStateException | NumberFormatException e) {
            return null;
        }
    }

    private static int compareNumber(String left, String right) {
        // No fixed-width integer conversion: arbitrarily large numeric identifiers are valid.
        return left.length() == right.length() ? left.compareTo(right)
                : Integer.compare(left.length(), right.length());
    }

    /**
     * Compares this version with another version to determine which is greater.
     *
     * <p>Build metadata does not affect precedence:
     * 1.0.0+build.1 and 1.0.0+build.2 compare equally.</p>
     *
     * @param other the non-null, parsed version to compare against
     * @return a negative number if this version is smaller than other,
     *         zero if they are equal, or a positive number if this version is greater than other
     */
    @Override
    public int compareTo(SemanticVersion other) {
        // Compare major, minor and patch numerically, in that order. The first difference wins:
        // 2.0.0 > 1.99.99, 1.10.0 > 1.9.99, and 1.2.4 > 1.2.3.
        // Parsed numeric components have no leading zeroes, so compareNumber can compare them
        // without converting to a fixed-width integer or risking numeric overflow.
        for (int i = 0; i < components.length; i++) {
            int result = compareNumber(components[i], other.components[i]);
            if (result != 0) return result;
        }
        // With identical major/minor/patch components, a release without a pre-release suffix
        // has higher precedence than a pre-release: 1.0.0 > 1.0.0-beta.
        // Boolean comparison uses true > false; if neither has a suffix, both are true and equal.
        if (prerelease.length == 0 || other.prerelease.length == 0) {
            return Boolean.compare(prerelease.length == 0, other.prerelease.length == 0);
        }
        // Both versions have pre-release suffixes. Compare their dot-separated identifiers
        // from left to right, stopping at the first difference (e.g. "beta.2" => ["beta", "2"]).
        for (int i = 0; i < Math.min(prerelease.length, other.prerelease.length); i++) {
            String left = prerelease[i];
            String right = other.prerelease[i];
            boolean leftNumeric = DIGITS.matcher(left).matches();
            boolean rightNumeric = DIGITS.matcher(right).matches();
            // Two numeric identifiers compare numerically: beta.2 < beta.10.
            // A numeric identifier has lower precedence than a non-numeric one: 1 < alpha.
            // Two non-numeric identifiers compare by ordinal character order, case-sensitively:
            // alpha < beta and A < a. Parsing restricts identifiers to ASCII letters, digits and '-'.
            int result = leftNumeric && rightNumeric ? compareNumber(left, right)
                    : leftNumeric != rightNumeric ? (leftNumeric ? -1 : 1) : left.compareTo(right);
            if (result != 0) return result;
        }
        // All shared identifiers are equal. The longer suffix has higher precedence:
        // 1.0.0-alpha < 1.0.0-alpha.1. Equal lengths mean equal version precedence.
        return Integer.compare(prerelease.length, other.prerelease.length);
    }
}
