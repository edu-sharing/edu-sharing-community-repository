package org.edu_sharing.spring.security.server.oauth2.delegated;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class DPoPSessionFilterTest {

    private final List<String> endedTickets = new ArrayList<>();
    private final DPoPSessionFilter underTest = new DPoPSessionFilter(endedTickets::add);

    private static HttpServletRequest requestWith(String authorization, HttpSession callerSession) {
        HttpServletRequest real = mock(HttpServletRequest.class);
        when(real.getHeader("Authorization")).thenReturn(authorization);
        when(real.getSession()).thenReturn(callerSession);
        when(real.getSession(anyBoolean())).thenReturn(callerSession);
        when(real.getRequestedSessionId()).thenReturn("caller-session-id");
        return real;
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
        DPoPSessionFilter failing = new DPoPSessionFilter(ticket -> {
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
}
