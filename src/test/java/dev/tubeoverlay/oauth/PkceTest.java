package dev.tubeoverlay.oauth;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PkceTest {
    private static final Pattern VERIFIER_CHARS = Pattern.compile("^[A-Za-z0-9\\-._~]{43,128}$");

    @Test
    void challengeMatchesRfc7636Example() {
        // RFC 7636 Appendix B test vector.
        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challenge(verifier));
    }

    @Test
    void generatedVerifierUsesUrlSafeCharactersAndExpectedLength() {
        String verifier = Pkce.createVerifier();
        assertEquals(43, verifier.length());
        assertTrue(VERIFIER_CHARS.matcher(verifier).matches(), verifier);
    }

    @Test
    void generatedValuesAreUnique() {
        Set<String> verifiers = new HashSet<>();
        Set<String> states = new HashSet<>();
        for (int i = 0; i < 64; i++) {
            verifiers.add(Pkce.createVerifier());
            states.add(Pkce.createState());
        }
        assertEquals(64, verifiers.size());
        assertEquals(64, states.size());
        assertNotEquals(verifiers.iterator().next(), states.iterator().next());
    }
}
