package com.nextvo.zenitsu;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nextvo.zenitsu.data.ApiException;

import org.junit.Test;

/** The status helpers the screens switch on, and the default sentences for bare statuses. */
public class ApiExceptionTest {
    @Test
    public void carriesTheBackendsOwnSentence() {
        ApiException error = new ApiException(502, "Zenitsu could not reach a provider. Nothing was changed.", "all_unavailable", "");
        assertEquals("Zenitsu could not reach a provider. Nothing was changed.", error.getMessage());
        assertEquals("all_unavailable", error.failure);
    }

    @Test
    public void suppliesADefaultSentenceWhenNoneIsGiven() {
        assertEquals("Your session has expired. Sign in again.", new ApiException(401, null, null, "").getMessage());
        assertEquals("This account is not an administrator.", new ApiException(403, " ", null, "").getMessage());
        assertEquals("Daily limit reached. Try again tomorrow.", new ApiException(429, null, "budget_exhausted", "").getMessage());
        assertEquals("Zenitsu is not configured on the server.", new ApiException(503, null, null, "").getMessage());
        assertTrue(new ApiException(401, null, null, "").isUnauthorized());
        assertTrue(new ApiException(0, null, "network", "").isNetwork());
        assertFalse(new ApiException(409, null, null, "").isNetwork());
        assertTrue(new ApiException(409, null, null, "").isConflict());
    }
}
