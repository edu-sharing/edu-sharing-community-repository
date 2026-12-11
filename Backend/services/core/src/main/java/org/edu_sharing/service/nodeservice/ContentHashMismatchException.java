package org.edu_sharing.service.nodeservice;

/**
 * Thrown when a conditional content write ({@link IfMatch}) finds that the content of the node
 * changed in the meantime. This is a business failure and is not retried by the transaction helper.
 */
public class ContentHashMismatchException extends RuntimeException {
    private final String currentHash;

    public ContentHashMismatchException(String currentHash) {
        super("Content hash does not match the If-Match precondition, current hash: " + currentHash);
        this.currentHash = currentHash;
    }

    /**
     * @return the current content hash, null if the node has no content
     */
    public String getCurrentHash() {
        return currentHash;
    }
}
