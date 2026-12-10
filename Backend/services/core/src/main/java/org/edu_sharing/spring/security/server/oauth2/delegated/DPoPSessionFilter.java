package org.edu_sharing.spring.security.server.oauth2.delegated;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.repository.server.AuthenticationToolAPI;

import java.io.IOException;
import java.util.function.Consumer;

/**
 * Keeps a call with a DPoP bound access token ({@code Authorization: DPoP}, EDUC-5) away from the HTTP session of the caller: the rest of the
 * chain gets a request with a session that lives for this request only ({@link RequestLocalSessionRequest}). When the request is done the ticket
 * that was created for it is ended and the session is invalidated; a session the caller sent along (JSESSIONID) is neither read nor changed.
 * <p>
 * Must be mapped before every filter that may touch the session, i.e. before the Spring security chain and the context management filter. A
 * request without the {@code DPoP} scheme passes unchanged.
 */
@Slf4j
public class DPoPSessionFilter implements Filter {


    private final Consumer<String> ticketEnd;

    public DPoPSessionFilter() {
        this(ticket -> AuthenticationToolAPI.getInstance().logoutWithoutSecurityContext(ticket));
    }

    /** @param ticketEnd ends a ticket of the repository */
    DPoPSessionFilter(Consumer<String> ticketEnd) {
        this.ticketEnd = ticketEnd;
    }

    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) throws IOException, ServletException {
        if (!(req instanceof HttpServletRequest http) || !DelegatedAccessAuthenticator.isDPoPRequest(http)) {
            chain.doFilter(req, res);
            return;
        }
        RequestLocalSessionRequest wrapped = new RequestLocalSessionRequest(http);
        try {
            chain.doFilter(wrapped, res);
        } finally {
            String ticket = wrapped.ticket();
            wrapped.endSession();
            if (StringUtils.isNotBlank(ticket)) {
                try {
                    ticketEnd.accept(ticket);
                } catch (RuntimeException e) {
                    log.warn("could not end the ticket of a DPoP request: {}", e.getMessage(), e);
                }
            }
        }
    }
}
