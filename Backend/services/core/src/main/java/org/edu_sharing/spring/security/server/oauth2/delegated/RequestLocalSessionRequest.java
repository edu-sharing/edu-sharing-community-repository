package org.edu_sharing.spring.security.server.oauth2.delegated;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpSession;
import org.edu_sharing.repository.client.tools.CCConstants;

/**
 * The request of a call with a DPoP bound access token (EDUC-5). Such a call is authenticated for the duration of this request only: it must
 * neither use nor change the HTTP session of the caller (a JSESSIONID that is sent along is ignored), and it must not leave a session behind.
 * <p>
 * This wrapper answers {@code getSession} with a {@link RequestLocalSession}. It has to be the first wrapper of the chain ({@link
 * DPoPSessionFilter} is mapped before every other filter), so that every later filter and servlet, and the {@code Context} of the request, see
 * it instead of the real session. It is ended by {@link #release()}.
 */
public final class RequestLocalSessionRequest extends HttpServletRequestWrapper {

    private RequestLocalSession session;

    public RequestLocalSessionRequest(HttpServletRequest request) {
        super(request);
    }

    @Override
    public HttpSession getSession() {
        return getSession(true);
    }

    @Override
    public HttpSession getSession(boolean create) {
        if (session == null && create) {
            session = new RequestLocalSession(getServletContext());
        }
        return session;
    }

    @Override
    public String getRequestedSessionId() {
        return null;
    }

    @Override
    public boolean isRequestedSessionIdValid() {
        return false;
    }

    @Override
    public boolean isRequestedSessionIdFromCookie() {
        return false;
    }

    @Override
    public boolean isRequestedSessionIdFromURL() {
        return false;
    }

    @Override
    public String changeSessionId() {
        throw new IllegalStateException("a call with a DPoP bound access token has no session of its own to change");
    }

    /**
     * The ticket of the repository the call was authenticated with, or null. It is a ticket of this call only ({@code
     * authentication.ticket.useSingleTicketPerUser=false}), so ending it does not log out another session of the user.
     */
    String ticket() {
        return session == null || !session.isValid() ? null : (String) session.getAttribute(CCConstants.AUTH_TICKET);
    }

    /** Invalidates the session of this request. */
    void endSession() {
        if (session != null && session.isValid()) {
            session.invalidate();
        }
    }
}
