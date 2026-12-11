package org.edu_sharing.restservices;

import org.edu_sharing.service.nodeservice.ContentHashMismatchException;

import java.io.Serializable;
import java.util.Collections;
import java.util.Map;

/**
 * A conditional request (If-Match) failed because the content changed in the meantime (HTTP 412).
 */
public class DAOPreconditionFailedException extends DAOException {
    private final String currentHash;

    DAOPreconditionFailedException(ContentHashMismatchException cause, String nodeId) {
        super(cause, nodeId);
        this.currentHash = cause.getCurrentHash();
    }

    /**
     * @return the current content hash, null if the node has no content
     */
    public String getCurrentHash() {
        return currentHash;
    }

    @Override
    public Map<String, Serializable> getDetails() {
        return currentHash == null ? Collections.emptyMap() : Map.of("hash", currentHash);
    }
}
