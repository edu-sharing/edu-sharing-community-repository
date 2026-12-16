package org.edu_sharing.alfresco.authentication;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

public interface LoginInterceptor {
    @Getter
    @Setter
    @Builder
    class LoginContext {
        private String authorityName;
        /**
         * scope (editorial team) of the request: the scope group of the context of the current domain, else the scope
         * selected in the switcher (session). null without a request, without a scope or while scopes are disabled
         */
        private String scopeId;
    }

    /**
     * called when the user logged in (any method, either locally or via oidc, authByApp, ticket etc.)
     */
    void onLogin(LoginContext context);

    /**
     * called when the user switched the active scope (switcher), {@link LoginContext#getScopeId()} is the new scope or
     * null (global). Runs as system in its own transaction, so use the authority of the context, not the current user
     */
    default void onScopeChanged(LoginContext context) {
    }
}
