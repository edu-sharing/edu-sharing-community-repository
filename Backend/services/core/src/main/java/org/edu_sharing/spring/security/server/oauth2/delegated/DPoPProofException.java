package org.edu_sharing.spring.security.server.oauth2.delegated;

/**
 * A DPoP proof (RFC 9449) that is not accepted.
 */
public class DPoPProofException extends Exception {

    public static final String INVALID_DPOP_PROOF = "invalid_dpop_proof";
    public static final String USE_DPOP_NONCE = "use_dpop_nonce";

    private final String error;

    public DPoPProofException(String error, String message) {
        super(message);
        this.error = error;
    }

    /** The error code of RFC 9449: {@link #INVALID_DPOP_PROOF} or {@link #USE_DPOP_NONCE}. */
    public String getError() {
        return error;
    }
}
