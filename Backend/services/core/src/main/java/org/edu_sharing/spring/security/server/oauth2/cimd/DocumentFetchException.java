package org.edu_sharing.spring.security.server.oauth2.cimd;

/** A document could not be fetched: refused, unreachable, too slow, too large or not an answer of HTTP 200 with a JSON object. */
public class DocumentFetchException extends Exception {

    public DocumentFetchException(String message) {
        super(message);
    }

    public DocumentFetchException(String message, Throwable cause) {
        super(message, cause);
    }
}
