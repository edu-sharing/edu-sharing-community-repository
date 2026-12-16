package org.edu_sharing.restservices.login.v1.model;

import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Data
public class OAuth2Consent {
    public static final String SESS_ATT_CLIENT_ID = "consent.client_id";
    public static final String SESS_ATT_STATE = "consent.state";
    public static final String SESS_ATT_SCOPES = "consent.scopes";
    String clientId;
    String state;
    List<String> scopes;

    /**
     * Splits scope values on whitespace. Spring redirects with one space-delimited value,
     * but repeated parameters are accepted too. Order is kept, empties and duplicates dropped.
     */
    public static List<String> splitScopes(List<String> rawScopes) {
        Set<String> result = new LinkedHashSet<>();
        if (rawScopes != null) {
            for (String raw : rawScopes) {
                if (raw == null) {
                    continue;
                }
                for (String scope : raw.trim().split("\\s+")) {
                    if (!scope.isEmpty()) {
                        result.add(scope);
                    }
                }
            }
        }
        return new ArrayList<>(result);
    }
}
