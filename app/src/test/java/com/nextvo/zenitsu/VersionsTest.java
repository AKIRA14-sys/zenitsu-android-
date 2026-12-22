package com.nextvo.zenitsu;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nextvo.zenitsu.util.Versions;

import org.junit.Test;

/**
 * The one part of the update flow that can be wrong in a way that matters: deciding
 * whether a published release really is ahead of the build on the phone. A false positive
 * nags the owner forever; a false negative hides an update. Both directions are pinned
 * here, including the tag shapes the repository actually publishes.
 */
public class VersionsTest {
    @Test
    public void acceptsOnlyDottedDecimal() {
        assertTrue(Versions.isNumeric("1.0.0"));
        assertTrue(Versions.isNumeric("1"));
        assertTrue(Versions.isNumeric("1.2.3.4"));
        assertFalse(Versions.isNumeric(""));
        assertFalse(Versions.isNumeric(null));
        assertFalse(Versions.isNumeric("1..2"));
        assertFalse(Versions.isNumeric("1.0.0-beta"));
        // The CI build's tag, which must never enter a comparison.
        assertFalse(Versions.isNumeric("zenitsu-debug"));
        assertFalse(Versions.isNumeric("v1.0.0"));
    }

    @Test
    public void ordersVersionsSegmentBySegment() {
        assertTrue(Versions.isNewer("1.0.1", "1.0.0"));
        assertTrue(Versions.isNewer("2.0.0", "1.9.9"));
        assertTrue(Versions.isNewer("1.1", "1.0.9"));
        assertFalse(Versions.isNewer("1.0.0", "1.0.0"));
        assertFalse(Versions.isNewer("0.9.0", "1.0.0"));
        // Missing trailing segments count as zero in both directions.
        assertFalse(Versions.isNewer("1.0", "1.0.0"));
        assertFalse(Versions.isNewer("1.0.0", "1.0"));
        assertFalse(Versions.isNewer("1.0.0", "1.0.0.1"));
    }

    @Test
    public void aTagThatSaysNothingNeverWins() {
        assertFalse(Versions.isNewer("zenitsu-debug", "1.0.0"));
        assertFalse(Versions.isNewer("1.0.0", "zenitsu-debug"));
        assertFalse(Versions.isNewer("", "1.0.0"));
        assertFalse(Versions.isNewer("v1.1.0", "1.0.0"));
    }
}
