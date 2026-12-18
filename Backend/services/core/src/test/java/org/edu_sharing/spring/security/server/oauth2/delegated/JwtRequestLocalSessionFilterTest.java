package org.edu_sharing.spring.security.server.oauth2.delegated;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import org.edu_sharing.alfresco.repository.server.authentication.Context;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletException;
import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class JwtRequestLocalSessionFilterTest {

    private static final String REST_AUDIENCE = "https://repo.example.org/edu-sharing/rest";

    private final List<String> endedTickets = new ArrayList<>();
    private final JwtRequestLocalSessionFilter underTest = new JwtRequestLocalSessionFilter(endedTickets::add);

    private static HttpServletRequest requestWith(String authorization, HttpSession callerSession) {
        HttpServletRequest real = mock(HttpServletRequest.class);
        when(real.getHeader("Authorization")).thenReturn(authorization);
        when(real.getSession()).thenReturn(callerSession);
        when(real.getSession(anyBoolean())).thenReturn(callerSession);
        when(real.getRequestedSessionId()).thenReturn("caller-session-id");
        when(real.getContextPath()).thenReturn("/edu-sharing");
        when(real.getRequestURI()).thenReturn("/edu-sharing/rest/node/v1/nodes");
        when(real.getServletPath()).thenReturn("/rest");
        when(real.getPathInfo()).thenReturn("/node/v1/nodes");
        return real;
    }

    /** the servlet container maps the request URI (without the context path) to a servlet path and a path info, here for the mappings of web.xml */
    private static HttpServletRequest requestWith(String authorization, HttpSession callerSession, String uri) {
        HttpServletRequest real = requestWith(authorization, callerSession);
        when(real.getRequestURI()).thenReturn(uri);
        String path = uri.substring("/edu-sharing".length());
        if (path.startsWith("/rest/")) {
            when(real.getServletPath()).thenReturn("/rest");
            when(real.getPathInfo()).thenReturn(path.substring("/rest".length()));
        } else {
            when(real.getServletPath()).thenReturn(path);
            when(real.getPathInfo()).thenReturn(null);
        }
        return real;
    }

    private static String token(String... audience) {
        return new PlainJWT(new JWTClaimsSet.Builder().subject("alice").audience(List.of(audience)).build()).serialize();
    }

    private static String bearerFor(String... audience) {
        return "Bearer " + token(audience);
    }

    private final JwtRequestLocalSessionFilter restUnderTest = new JwtRequestLocalSessionFilter(endedTickets::add, () -> REST_AUDIENCE);

    private HttpServletRequest passedTo(FilterChain chain) throws Exception {
        ArgumentCaptor<ServletRequest> captor = ArgumentCaptor.forClass(ServletRequest.class);
        verify(chain).doFilter(captor.capture(), any());
        return (HttpServletRequest) captor.getValue();
    }

    private static FilterChain chainSetting(String... tickets) throws Exception {
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            HttpSession session = ((HttpServletRequest) invocation.getArgument(0)).getSession();
            for (String ticket : tickets) {
                session.setAttribute(CCConstants.AUTH_TICKET, ticket);
            }
            return null;
        }).when(chain).doFilter(any(ServletRequest.class), any());
        return chain;
    }

    @Test
    void theChainGetsASessionOfItsOwnAndTheSessionOfTheCallerIsNeverTouched() throws Exception {
        // Arrange
        HttpSession callerSession = mock(HttpSession.class);
        HttpServletRequest real = requestWith("DPoP token", callerSession);
        FilterChain chain = mock(FilterChain.class);
        HttpSession[] seen = new HttpSession[1];
        doAnswer(invocation -> {
            HttpServletRequest passed = invocation.getArgument(0);
            seen[0] = passed.getSession();
            // what the authentication does and what a filter asks for
            seen[0].setAttribute(CCConstants.AUTH_TICKET, "ticket-1");
            assertNull(passed.getRequestedSessionId());
            assertFalse(passed.isRequestedSessionIdValid());
            assertSame(seen[0], passed.getSession(false));
            return null;
        }).when(chain).doFilter(any(ServletRequest.class), any());

        // Act
        underTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        assertNotSame(callerSession, seen[0]);
        verify(real, never()).getSession();
        verify(real, never()).getSession(anyBoolean());
        verify(real, never()).getRequestedSessionId();
        verify(real, never()).changeSessionId();
        verifyNoMoreInteractions(callerSession);
    }

    @Test
    void endsTheSessionOfTheRequestAndItsTicketWhenTheRequestIsDone() throws Exception {
        // Arrange
        HttpServletRequest real = requestWith("DPoP token", mock(HttpSession.class));
        FilterChain chain = mock(FilterChain.class);
        HttpSession[] seen = new HttpSession[1];
        doAnswer(invocation -> {
            seen[0] = ((HttpServletRequest) invocation.getArgument(0)).getSession();
            seen[0].setAttribute(CCConstants.AUTH_TICKET, "ticket-1");
            return null;
        }).when(chain).doFilter(any(ServletRequest.class), any());

        // Act
        underTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        assertEquals(List.of("ticket-1"), endedTickets);
        assertThrows(IllegalStateException.class, () -> seen[0].getAttribute(CCConstants.AUTH_TICKET));
    }

    @Test
    void endsTheSessionAlsoWhenTheChainFails() throws Exception {
        // Arrange
        HttpServletRequest real = requestWith("DPoP token", mock(HttpSession.class));
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            ((HttpServletRequest) invocation.getArgument(0)).getSession().setAttribute(CCConstants.AUTH_TICKET, "ticket-2");
            throw new java.io.IOException("boom");
        }).when(chain).doFilter(any(ServletRequest.class), any());

        // Act
        assertThrows(java.io.IOException.class, () -> underTest.doFilter(real, mock(HttpServletResponse.class), chain));

        // Assert
        assertEquals(List.of("ticket-2"), endedTickets);
    }

    @Test
    void doesNotEndATicketThatWasNeverMade() throws Exception {
        // Arrange
        HttpServletRequest real = requestWith("DPoP token", mock(HttpSession.class));
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        assertTrue(endedTickets.isEmpty());
    }

    @Test
    void aFailureToEndTheTicketDoesNotFailTheRequest() throws Exception {
        // Arrange
        JwtRequestLocalSessionFilter failing = new JwtRequestLocalSessionFilter(ticket -> {
            throw new IllegalStateException("alfresco is gone");
        });
        HttpServletRequest real = requestWith("DPoP token", mock(HttpSession.class));
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            ((HttpServletRequest) invocation.getArgument(0)).getSession().setAttribute(CCConstants.AUTH_TICKET, "ticket-3");
            return null;
        }).when(chain).doFilter(any(ServletRequest.class), any());

        // Act
        assertDoesNotThrow(() -> failing.doFilter(real, mock(HttpServletResponse.class), chain));

        // Assert
        verify(chain).doFilter(any(ServletRequest.class), any());
    }

    @Test
    void anyOtherRequestPassesUnchanged() throws Exception {
        // Arrange
        HttpSession callerSession = mock(HttpSession.class);
        HttpServletRequest bearer = requestWith("Bearer token", callerSession);
        HttpServletResponse response = mock(HttpServletResponse.class);
        FilterChain chain = mock(FilterChain.class);

        // Act
        underTest.doFilter(bearer, response, chain);

        // Assert
        verify(chain).doFilter(bearer, response);
        assertTrue(endedTickets.isEmpty());
    }

    @Test
    @DisplayName("F-004 AC-1 a bearer token for the rest audience gets a request local session")
    void bearerForTheRestAudienceGetsARequestLocalSession() throws Exception {
        // Arrange
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class));
        HttpServletRequest graphql = requestWith("bEaReR " + token("other", REST_AUDIENCE), mock(HttpSession.class), "/edu-sharing/graphql");
        HttpSession[] seen = new HttpSession[4];
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            HttpServletRequest passed = invocation.getArgument(0);
            assertNull(passed.getSession(false));
            seen[0] = passed.getSession();
            seen[1] = passed.getSession(true);
            seen[2] = passed.getSession(false);
            return null;
        }).when(chain).doFilter(any(ServletRequest.class), any());

        // Act
        restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);
        HttpServletRequest passedGraphql;
        FilterChain graphqlChain = mock(FilterChain.class);
        restUnderTest.doFilter(graphql, mock(HttpServletResponse.class), graphqlChain);
        passedGraphql = passedTo(graphqlChain);

        // Assert
        assertInstanceOf(RequestLocalSession.class, seen[0]);
        assertSame(seen[0], seen[1]);
        assertSame(seen[0], seen[2]);
        assertInstanceOf(RequestLocalSessionRequest.class, passedGraphql);
    }

    @Test
    @DisplayName("F-004 AC-2 the container session is never touched")
    void theContainerSessionIsNeverTouched() throws Exception {
        // Arrange
        HttpSession callerSession = mock(HttpSession.class);
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), callerSession);
        FilterChain chain = chainSetting("ticket-1");

        // Act
        restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        HttpServletRequest passed = passedTo(chain);
        assertNull(passed.getRequestedSessionId());
        verify(real, never()).getSession();
        verify(real, never()).getSession(anyBoolean());
        verify(real, never()).getRequestedSessionId();
        verifyNoMoreInteractions(callerSession);
    }

    @Test
    @DisplayName("F-004 AC-3 decides by the audience of the unverified token")
    void decidesByTheAudienceOfTheUnverifiedToken() throws Exception {
        // Arrange
        SignedJWT forged = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256),
                new JWTClaimsSet.Builder().subject("alice").audience(REST_AUDIENCE).build());
        forged.sign(new MACSigner(new byte[32]));
        String tampered = forged.serialize();
        tampered = tampered.substring(0, tampered.length() - 4) + "AAAA";
        HttpServletRequest rest = requestWith("Bearer " + tampered, mock(HttpSession.class));
        HttpServletRequest other = requestWith(bearerFor("another-client"), mock(HttpSession.class));
        FilterChain restChain = mock(FilterChain.class);
        FilterChain otherChain = mock(FilterChain.class);

        // Act
        restUnderTest.doFilter(rest, mock(HttpServletResponse.class), restChain);
        restUnderTest.doFilter(other, mock(HttpServletResponse.class), otherChain);

        // Assert
        assertInstanceOf(RequestLocalSessionRequest.class, passedTo(restChain));
        assertSame(other, passedTo(otherChain));
        // the request was rejected before the authentication made a ticket
        assertTrue(endedTickets.isEmpty());
    }

    @Test
    @DisplayName("F-004 AC-4 a bearer token for another audience passes unchanged")
    void aBearerTokenForAnotherAudiencePassesUnchanged() throws Exception {
        // Arrange
        for (String audience : List.of("legacy-client-id", "https://other.example.org/edu-sharing/rest", "https://repo.example.org/edu-sharing")) {
            HttpServletRequest real = requestWith(bearerFor(audience), mock(HttpSession.class));
            HttpServletResponse response = mock(HttpServletResponse.class);
            FilterChain chain = mock(FilterChain.class);

            // Act
            restUnderTest.doFilter(real, response, chain);

            // Assert
            verify(chain).doFilter(real, response);
        }
        assertTrue(endedTickets.isEmpty());
    }

    @Test
    @DisplayName("F-004 AC-5 an unparseable bearer value or a token without audience passes unchanged")
    void anUnparseableBearerValueOrATokenWithoutAudiencePassesUnchanged() throws Exception {
        // Arrange
        String withoutAudience = "Bearer " + new PlainJWT(new JWTClaimsSet.Builder().subject("alice").build()).serialize();
        for (String header : List.of("Bearer not-a-jwt", "Bearer a.b.c", "Bearer ", "Bearer", withoutAudience)) {
            HttpServletRequest real = requestWith(header, mock(HttpSession.class));
            HttpServletResponse response = mock(HttpServletResponse.class);
            FilterChain chain = mock(FilterChain.class);

            // Act
            restUnderTest.doFilter(real, response, chain);

            // Assert
            verify(chain).doFilter(real, response);
        }
    }

    @Test
    @DisplayName("F-004 AC-6 basic, ticket, no header and the self validated endpoint pass unchanged")
    void basicTicketNoHeaderAndTheSelfValidatedEndpointPassUnchanged() throws Exception {
        // Arrange
        List<HttpServletRequest> requests = List.of(
                requestWith("Basic dXNlcjpwdw==", mock(HttpSession.class)),
                requestWith("EDU-TICKET TICKET_1", mock(HttpSession.class)),
                requestWith(null, mock(HttpSession.class)),
                requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class), "/edu-sharing/rest/ltiplatform/v13/openid-registration"));

        for (HttpServletRequest real : requests) {
            HttpServletResponse response = mock(HttpServletResponse.class);
            FilterChain chain = mock(FilterChain.class);

            // Act
            restUnderTest.doFilter(real, response, chain);

            // Assert
            verify(chain).doFilter(real, response);
        }
    }

    @Test
    @DisplayName("F-004 AC-7 a DPoP request is wrapped exactly once")
    void aDPoPRequestIsWrappedExactlyOnce() throws Exception {
        // Arrange
        HttpServletRequest real = requestWith("DPoP " + token(REST_AUDIENCE), mock(HttpSession.class));
        FilterChain chain = mock(FilterChain.class);

        // Act
        restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        HttpServletRequest passed = passedTo(chain);
        RequestLocalSessionRequest wrapper = assertInstanceOf(RequestLocalSessionRequest.class, passed);
        assertSame(real, wrapper.getRequest());
        assertSame(wrapper, org.springframework.web.util.WebUtils.getNativeRequest(passed, RequestLocalSessionRequest.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/edu-sharing/eduservlet/connector", "/edu-sharing/eduservlet/render", "/edu-sharing/components/render/1", "/edu-sharing/rest2/node", "/edu-sharing/restricted"})
    @DisplayName("F-004 AC-8 a bearer request with the rest audience to other paths than rest, graphql, preview and eduservlet download passes unchanged")
    void otherPathsThanRestGraphqlPreviewAndDownloadPassUnchanged(String uri) throws Exception {
        // Arrange
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class), uri);
        HttpServletResponse response = mock(HttpServletResponse.class);
        FilterChain chain = mock(FilterChain.class);

        // Act
        restUnderTest.doFilter(real, response, chain);

        // Assert
        verify(chain).doFilter(real, response);
    }

    @Test
    @DisplayName("F-004 AC-9 ends the ticket and the session when the request is done")
    void endsTheTicketAndTheSessionWhenTheRequestIsDone() throws Exception {
        // Arrange
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class));
        HttpSession[] seen = new HttpSession[1];
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            seen[0] = ((HttpServletRequest) invocation.getArgument(0)).getSession();
            seen[0].setAttribute(CCConstants.AUTH_TICKET, "ticket-1");
            return null;
        }).when(chain).doFilter(any(ServletRequest.class), any());

        // Act
        restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        assertEquals(List.of("ticket-1"), endedTickets);
        assertThrows(IllegalStateException.class, () -> seen[0].getAttribute(CCConstants.AUTH_TICKET));
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 500})
    @DisplayName("F-004 AC-10 ends the ticket on an exception and on an error status")
    void endsTheTicketOnAnExceptionAndOnAnErrorStatus(int status) throws Exception {
        // Arrange: an error status without an exception
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class));
        HttpServletResponse response = mock(HttpServletResponse.class);
        FilterChain statusChain = mock(FilterChain.class);
        doAnswer(invocation -> {
            ((HttpServletRequest) invocation.getArgument(0)).getSession().setAttribute(CCConstants.AUTH_TICKET, "ticket-status");
            ((HttpServletResponse) invocation.getArgument(1)).setStatus(status);
            return null;
        }).when(statusChain).doFilter(any(ServletRequest.class), any());
        FilterChain failingChain = mock(FilterChain.class);
        doAnswer(invocation -> {
            ((HttpServletRequest) invocation.getArgument(0)).getSession().setAttribute(CCConstants.AUTH_TICKET, "ticket-exception");
            throw new ServletException("boom");
        }).when(failingChain).doFilter(any(ServletRequest.class), any());

        // Act
        restUnderTest.doFilter(real, response, statusChain);
        assertThrows(ServletException.class, () -> restUnderTest.doFilter(real, response, failingChain));

        // Assert
        assertEquals(List.of("ticket-status", "ticket-exception"), endedTickets);
    }

    @Test
    @DisplayName("F-004 AC-11 ends no ticket that was never made")
    void endsNoTicketThatWasNeverMade() throws Exception {
        // Arrange
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class));
        FilterChain chain = mock(FilterChain.class);

        // Act
        restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        assertInstanceOf(RequestLocalSessionRequest.class, passedTo(chain));
        assertTrue(endedTickets.isEmpty());
    }

    @Test
    @DisplayName("F-004 AC-12 a failure to end the ticket does not fail the request")
    void aFailureToEndTheTicketDoesNotFailTheRequestOfABearerCall() throws Exception {
        // Arrange
        JwtRequestLocalSessionFilter failing = new JwtRequestLocalSessionFilter(ticket -> {
            throw new IllegalStateException("alfresco is gone");
        }, () -> REST_AUDIENCE);
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class));
        FilterChain chain = chainSetting("ticket-3");

        // Act
        assertDoesNotThrow(() -> failing.doFilter(real, mock(HttpServletResponse.class), chain));

        // Assert
        verify(chain).doFilter(any(ServletRequest.class), any());
    }

    @Test
    @DisplayName("F-004 AC-13 ends the current ticket when the chain replaced it")
    void endsTheCurrentTicketWhenTheChainReplacedIt() throws Exception {
        // Arrange
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class));
        FilterChain chain = chainSetting("ticket-old", "ticket-new");

        // Act
        restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        assertEquals(List.of("ticket-new"), endedTickets);
    }

    @Test
    @DisplayName("F-004 AC-14 a cookie session sent along is neither read nor changed")
    void aCookieSessionSentAlongIsNeitherReadNorChanged() throws Exception {
        // Arrange
        HttpSession cookieSession = mock(HttpSession.class);
        when(cookieSession.getAttribute(CCConstants.AUTH_TICKET)).thenReturn("browser-ticket");
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), cookieSession);
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            HttpServletRequest passed = invocation.getArgument(0);
            // what the authentication does: store the user of the token in the session of the request
            passed.getSession().setAttribute(CCConstants.AUTH_USERNAME, "alice");
            passed.getSession().setAttribute(CCConstants.AUTH_TICKET, "token-ticket");
            return null;
        }).when(chain).doFilter(any(ServletRequest.class), any());

        // Act
        restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        verifyNoMoreInteractions(cookieSession);
        verify(real, never()).getSession();
        verify(real, never()).getSession(anyBoolean());
        assertEquals(List.of("token-ticket"), endedTickets);
    }

    @Test
    @DisplayName("F-004 AC-16 later filters see the request local session")
    void laterFiltersSeeTheRequestLocalSession() throws Exception {
        // Arrange
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class));
        HttpSession[] seen = new HttpSession[1];
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            // what the context management filter does with the request it gets
            Context.newInstance(invocation.getArgument(0), invocation.getArgument(1), mock(ServletContext.class));
            seen[0] = Context.getCurrentInstance().getRequest().getSession();
            return null;
        }).when(chain).doFilter(any(ServletRequest.class), any());

        // Act
        try {
            restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);
        } finally {
            Context.setInstance(null);
        }

        // Assert
        assertInstanceOf(RequestLocalSession.class, seen[0]);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/edu-sharing/preview", "/edu-sharing/eduservlet/download"})
    @DisplayName("F-008 AC-2 a token for the rest audience in the header on preview and download gets a request local session")
    void aTokenForTheRestAudienceOnPreviewAndDownloadGetsARequestLocalSession(String uri) throws Exception {
        // Arrange
        HttpSession callerSession = mock(HttpSession.class);
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), callerSession, uri);
        FilterChain chain = chainSetting("ticket-1");

        // Act
        restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        HttpServletRequest passed = assertInstanceOf(RequestLocalSessionRequest.class, passedTo(chain));
        assertInstanceOf(RequestLocalSession.class, passed.getSession(false));
        assertNull(passed.getRequestedSessionId());
        verify(real, never()).getSession();
        verify(real, never()).getSession(anyBoolean());
        verify(real, never()).getRequestedSessionId();
        verify(real).setAttribute(JwtRequestLocalSessionFilter.REQUEST_LOCAL_ATTRIBUTE, Boolean.TRUE);
        verifyNoMoreInteractions(callerSession);
    }

    @Test
    @DisplayName("F-008 AC-11 marks a request with a request local session through further wrappers, and no other request")
    void marksARequestWithARequestLocalSessionAlsoThroughFurtherWrappers() throws Exception {
        // Arrange
        HttpServletRequest marked = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class));
        HttpServletRequest legacy = requestWith(bearerFor("legacy-client-id"), mock(HttpSession.class));
        HttpServletRequest dpop = requestWith("DPoP " + token(REST_AUDIENCE), mock(HttpSession.class));
        java.util.Map<String, Object> attributes = new java.util.HashMap<>();
        for (HttpServletRequest real : List.of(marked, legacy, dpop)) {
            doAnswer(invocation -> {
                attributes.put(invocation.getArgument(0), invocation.getArgument(1));
                return null;
            }).when(real).setAttribute(anyString(), any());
        }
        when(marked.getAttribute(JwtRequestLocalSessionFilter.REQUEST_LOCAL_ATTRIBUTE)).thenAnswer(invocation -> attributes.get(invocation.getArgument(0)));
        boolean[] seen = new boolean[1];
        FilterChain chain = (rq, rs) -> seen[0] = JwtRequestLocalSessionFilter.isMarked(new jakarta.servlet.http.HttpServletRequestWrapper((HttpServletRequest) rq));

        // Act
        restUnderTest.doFilter(marked, mock(HttpServletResponse.class), chain);
        restUnderTest.doFilter(legacy, mock(HttpServletResponse.class), mock(FilterChain.class));
        restUnderTest.doFilter(dpop, mock(HttpServletResponse.class), mock(FilterChain.class));

        // Assert
        assertTrue(seen[0]);
        verify(legacy, never()).setAttribute(anyString(), any());
        verify(dpop, never()).setAttribute(anyString(), any());
        assertFalse(JwtRequestLocalSessionFilter.isMarked(legacy));
    }

    @Test
    @DisplayName("F-008 AC-10 decides from the servlet path and the path info of the container, not from the raw request uri")
    void decidesFromTheServletPathAndThePathInfoOfTheContainer() throws Exception {
        // Arrange: the container maps these raw uris to the REST and GraphQL servlets
        HttpServletRequest withParameters = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class), "/edu-sharing/rest;x=y/node/v1/nodes");
        HttpServletRequest encoded = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class), "/edu-sharing/%72est/node/v1/nodes");
        HttpServletRequest graphql = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class), "/edu-sharing/gra%70hql");
        // the raw uri looks like the REST API, the container maps it elsewhere (and the other way round: a raw uri that is not /rest)
        HttpServletRequest elsewhere = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class), "/edu-sharing/rest/node/v1/nodes");
        when(elsewhere.getServletPath()).thenReturn("/components");
        when(elsewhere.getPathInfo()).thenReturn("/render");
        HttpServletRequest withoutPath = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class), "/edu-sharing/rest/node/v1/nodes");
        when(withoutPath.getServletPath()).thenReturn(null);
        List<HttpServletRequest> wrapped = List.of(withParameters, encoded, graphql);
        for (HttpServletRequest real : List.of(withParameters, encoded)) {
            when(real.getServletPath()).thenReturn("/rest");
            when(real.getPathInfo()).thenReturn("/node/v1/nodes");
        }
        when(graphql.getServletPath()).thenReturn("/graphql");
        when(graphql.getPathInfo()).thenReturn(null);

        // Act / Assert
        for (HttpServletRequest real : wrapped) {
            FilterChain chain = mock(FilterChain.class);
            restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);
            assertInstanceOf(RequestLocalSessionRequest.class, passedTo(chain));
        }
        for (HttpServletRequest real : List.of(elsewhere, withoutPath)) {
            HttpServletResponse response = mock(HttpServletResponse.class);
            FilterChain chain = mock(FilterChain.class);
            restUnderTest.doFilter(real, response, chain);
            verify(chain).doFilter(real, response);
        }
    }

    @Test
    @DisplayName("F-008 AC-10 the self validated endpoint is decided from the path info as well")
    void theSelfValidatedEndpointIsDecidedFromThePathInfoAsWell() throws Exception {
        // Arrange
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class), "/edu-sharing/rest;a=b/ltiplatform/v13/openid-registration");
        when(real.getServletPath()).thenReturn("/rest");
        when(real.getPathInfo()).thenReturn("/ltiplatform/v13/openid-registration");
        HttpServletResponse response = mock(HttpServletResponse.class);
        FilterChain chain = mock(FilterChain.class);

        // Act
        restUnderTest.doFilter(real, response, chain);

        // Assert
        verify(chain).doFilter(real, response);
    }

    @Test
    @DisplayName("F-008 AC-6 a token without the rest audience on preview and download passes unchanged")
    void aTokenWithoutTheRestAudienceOnPreviewAndDownloadPassesUnchanged() throws Exception {
        // Arrange
        for (String uri : List.of("/edu-sharing/preview", "/edu-sharing/eduservlet/download")) {
            HttpServletRequest real = requestWith(bearerFor("legacy-client-id"), mock(HttpSession.class), uri);
            HttpServletResponse response = mock(HttpServletResponse.class);
            FilterChain chain = mock(FilterChain.class);

            // Act
            restUnderTest.doFilter(real, response, chain);

            // Assert
            verify(chain).doFilter(real, response);
            verify(real, never()).setAttribute(anyString(), any());
        }
    }

    @Test
    @DisplayName("F-008 AC-7 a malformed bearer header gets no request local session")
    void aMalformedBearerHeaderGetsNoRequestLocalSession() throws Exception {
        // Arrange
        String jwt = token(REST_AUDIENCE);
        for (String header : List.of("Bearer" + jwt, "Bearer\t" + jwt, "Bearer ", "Bearer " + jwt + " x")) {
            HttpServletRequest real = requestWith(header, mock(HttpSession.class));
            HttpServletResponse response = mock(HttpServletResponse.class);
            FilterChain chain = mock(FilterChain.class);

            // Act
            restUnderTest.doFilter(real, response, chain);

            // Assert
            verify(chain).doFilter(real, response);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/edu-sharing/preview", "/edu-sharing/eduservlet/download"})
    @DisplayName("F-008 AC-44 a cookie session sent along to preview and download is neither read nor changed")
    void aCookieSessionSentAlongToPreviewAndDownloadIsNeitherReadNorChanged(String uri) throws Exception {
        // Arrange
        HttpSession cookieSession = mock(HttpSession.class);
        when(cookieSession.getAttribute(CCConstants.AUTH_TICKET)).thenReturn("browser-ticket");
        HttpServletRequest real = requestWith(bearerFor(REST_AUDIENCE), cookieSession, uri);
        FilterChain chain = mock(FilterChain.class);
        doAnswer(invocation -> {
            HttpServletRequest passed = invocation.getArgument(0);
            // what the authentication does: store the user of the token in the session of the request
            passed.getSession().setAttribute(CCConstants.AUTH_USERNAME, "alice");
            passed.getSession().setAttribute(CCConstants.AUTH_TICKET, "token-ticket");
            return null;
        }).when(chain).doFilter(any(ServletRequest.class), any());

        // Act
        restUnderTest.doFilter(real, mock(HttpServletResponse.class), chain);

        // Assert
        verifyNoMoreInteractions(cookieSession);
        verify(real, never()).getSession();
        verify(real, never()).getSession(anyBoolean());
        verify(real, never()).getRequestedSessionId();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/edu-sharing/preview", "/edu-sharing/eduservlet/download"})
    @DisplayName("F-008 AC-45 ends the ticket of a request on preview or download when the request is done")
    void endsTheTicketOfARequestOnPreviewOrDownloadWhenTheRequestIsDone(String uri) throws Exception {
        // Arrange
        HttpServletRequest ok = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class), uri);
        HttpServletRequest failing = requestWith(bearerFor(REST_AUDIENCE), mock(HttpSession.class), uri);
        FilterChain okChain = chainSetting("ticket-ok");
        FilterChain failingChain = mock(FilterChain.class);
        doAnswer(invocation -> {
            ((HttpServletRequest) invocation.getArgument(0)).getSession().setAttribute(CCConstants.AUTH_TICKET, "ticket-failing");
            throw new ServletException("boom");
        }).when(failingChain).doFilter(any(ServletRequest.class), any());

        // Act
        restUnderTest.doFilter(ok, mock(HttpServletResponse.class), okChain);
        assertThrows(ServletException.class, () -> restUnderTest.doFilter(failing, mock(HttpServletResponse.class), failingChain));

        // Assert
        assertEquals(List.of("ticket-ok", "ticket-failing"), endedTickets);
    }

    @Test
    @DisplayName("F-004 AC-21 is mapped first in web xml under its new name")
    void isMappedFirstInWebXmlUnderItsNewName() throws Exception {
        // Arrange
        Path webXml = Path.of("../webapp/src/main/webapp/WEB-INF/web.xml");
        org.w3c.dom.Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(Files.newInputStream(webXml));

        // Act
        NodeList filters = document.getElementsByTagName("filter");
        String filterClass = null;
        for (int i = 0; i < filters.getLength(); i++) {
            Element filter = (Element) filters.item(i);
            if ("JWT Request Local Session Filter".equals(text(filter, "filter-name"))) {
                filterClass = text(filter, "filter-class");
            }
        }
        NodeList mappings = document.getElementsByTagName("filter-mapping");
        List<String> firstMappings = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Element mapping = (Element) mappings.item(i);
            firstMappings.add(text(mapping, "filter-name") + " " + text(mapping, "url-pattern"));
        }

        // Assert
        assertEquals(JwtRequestLocalSessionFilter.class.getName(), filterClass);
        String name = "JWT Request Local Session Filter ";
        assertEquals(List.of(name + "/rest/*", name + "/graphql", name + "/graphql/*", name + "/eduservlet/*", name + "/preview"), firstMappings);
        assertFalse(Files.readString(webXml).contains("DPoP Session Filter"));
    }

    private static String text(Element parent, String tag) {
        return parent.getElementsByTagName(tag).item(0).getTextContent().trim();
    }
}
