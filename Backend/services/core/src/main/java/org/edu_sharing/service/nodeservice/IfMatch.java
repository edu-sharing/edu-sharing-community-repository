package org.edu_sharing.service.nodeservice;

import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Parsed value of an HTTP {@code If-Match} header, used for conditional content writes.
 * <p>
 * The entity tag of a node's content is its content hash (see {@link NodeService#getContentHash}).
 * A missing, blank or {@code *} header means "no condition". Otherwise the header is a comma separated
 * list of entity tags (quoted or unquoted); the condition holds if any strong tag equals the current hash.
 * Weak tags ({@code W/"..."}) never match, as required for {@code If-Match} (strong comparison).
 */
public final class IfMatch {
    private static final String WEAK_PREFIX = "W/";

    private final boolean conditional;
    private final List<String> tags;

    private IfMatch(boolean conditional, List<String> tags) {
        this.conditional = conditional;
        this.tags = Collections.unmodifiableList(tags);
    }

    /**
     * @param header the raw header value, may be null
     */
    public static IfMatch parse(String header) {
        if (StringUtils.isBlank(header) || "*".equals(header.trim())) {
            return new IfMatch(false, List.of());
        }
        List<String> tags = new ArrayList<>();
        for (String part : header.split(",")) {
            String tag = part.trim();
            if (tag.isEmpty() || tag.startsWith(WEAK_PREFIX)) {
                continue;
            }
            if (tag.length() >= 2 && tag.startsWith("\"") && tag.endsWith("\"")) {
                tag = tag.substring(1, tag.length() - 1);
            }
            tags.add(tag);
        }
        return new IfMatch(true, tags);
    }

    /**
     * @return true if a condition has to be checked, false if the write is unconditional
     */
    public boolean isConditional() {
        return conditional;
    }

    /**
     * @param currentHash the current content hash, null if there is no content
     * @return true if the write may proceed
     */
    public boolean matches(String currentHash) {
        if (!conditional) {
            return true;
        }
        return currentHash != null && tags.contains(currentHash);
    }

    /**
     * @return the hash as quoted entity tag, or null if there is no hash
     */
    public static String toETag(String hash) {
        return hash == null ? null : "\"" + hash + "\"";
    }
}
