package com.nextvo.zenitsu.util;

/**
 * Dotted-decimal version comparison.
 *
 * Split out of {@link UpdateCheck} so the one piece of the update flow that can be wrong
 * in a way that matters — deciding whether something really is newer — is pure and can be
 * unit-tested on the JVM with no device, no network and no Android classes.
 */
public final class Versions {
    private Versions() {}

    /** True when the whole string is dotted decimal — nothing else may enter a comparison. */
    public static boolean isNumeric(String version) {
        if (version == null || version.isEmpty()) return false;
        String[] parts = version.split("\\.", -1);
        for (String part : parts) {
            if (part.isEmpty()) return false;
            for (int i = 0; i < part.length(); i++) {
                if (!Character.isDigit(part.charAt(i))) return false;
            }
        }
        return true;
    }

    /**
     * True when {@code candidate} is strictly ahead of {@code current}.
     *
     * Missing trailing segments count as zero, so {@code 1.1} is newer than {@code 1.0.9}
     * and {@code 1.0} is not newer than {@code 1.0}. A version that is not dotted decimal
     * is never newer than anything: a tag that says nothing must not win a comparison
     * against a version the owner is running.
     */
    public static boolean isNewer(String candidate, String current) {
        if (!isNumeric(candidate) || !isNumeric(current)) return false;
        String[] left = candidate.split("\\.");
        String[] right = current.split("\\.");
        int length = Math.max(left.length, right.length);
        for (int i = 0; i < length; i++) {
            int a = segment(left, i);
            int b = segment(right, i);
            if (a != b) return a > b;
        }
        return false;
    }

    private static int segment(String[] parts, int index) {
        if (index >= parts.length) return 0;
        try {
            return Integer.parseInt(parts[index]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
