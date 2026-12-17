package org.edu_sharing.repository.server;

import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpSession;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.service.tracking.ActivityEventService;
import org.edu_sharing.service.tracking.UserActivityEventType;
import org.edu_sharing.spring.ApplicationContextFactory;
import org.edu_sharing.spring.security.server.oauth2.delegated.RequestLocalSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthenticationToolAbstractTest {

    private final AuthenticationToolAbstract tool = Mockito.mock(AuthenticationToolAbstract.class, Mockito.CALLS_REAL_METHODS);

    @Test
    void storeAuthInfoInSession_requestLocalSession_doesNotTrackLogin() {
        // Arrange
        ActivityEventService activityEventService = mock(ActivityEventService.class);
        HttpSession session = new RequestLocalSession(mock(ServletContext.class));

        // Act
        try (MockedStatic<ApplicationContextFactory> factory = mockFactory(activityEventService)) {
            tool.storeAuthInfoInSession("user", "ticket", CCConstants.AUTH_TYPE_DEFAULT, session);
        }

        // Assert
        verify(activityEventService, never()).trackActivityOnUser(any(), any());
        assertEquals("user", session.getAttribute(CCConstants.AUTH_USERNAME));
        assertEquals("ticket", session.getAttribute(CCConstants.AUTH_TICKET));
    }

    @Test
    @DisplayName("F-004 AC-17 stores the identity in a request local session without login tracking")
    void storesTheIdentityInARequestLocalSessionWithoutLoginTracking() {
        // Arrange
        ActivityEventService activityEventService = mock(ActivityEventService.class);
        HttpSession session = new RequestLocalSession(mock(ServletContext.class));

        // Act
        try (MockedStatic<ApplicationContextFactory> factory = mockFactory(activityEventService)) {
            tool.storeAuthInfoInSession("alice", "ticket-1", CCConstants.AUTH_TYPE_OAUTH, session);
        }

        // Assert
        assertEquals("alice", session.getAttribute(CCConstants.AUTH_USERNAME));
        assertEquals("ticket-1", session.getAttribute(CCConstants.AUTH_TICKET));
        assertEquals(CCConstants.AUTH_TYPE_OAUTH, session.getAttribute(CCConstants.AUTH_TYPE));
        verify(activityEventService, never()).trackActivityOnUser(any(), eq(UserActivityEventType.LOGIN_USER_SESSION));
    }

    @Test
    void storeAuthInfoInSession_normalSession_tracksLogin() {
        // Arrange
        ActivityEventService activityEventService = mock(ActivityEventService.class);
        HttpSession session = mock(HttpSession.class);

        // Act
        try (MockedStatic<ApplicationContextFactory> factory = mockFactory(activityEventService)) {
            tool.storeAuthInfoInSession("user", "ticket", CCConstants.AUTH_TYPE_DEFAULT, session);
        }

        // Assert
        verify(activityEventService).trackActivityOnUser("user", UserActivityEventType.LOGIN_USER_SESSION);
    }

    private MockedStatic<ApplicationContextFactory> mockFactory(ActivityEventService activityEventService) {
        ApplicationContext applicationContext = mock(ApplicationContext.class);
        when(applicationContext.getBean(ActivityEventService.class)).thenReturn(activityEventService);
        MockedStatic<ApplicationContextFactory> factory = Mockito.mockStatic(ApplicationContextFactory.class);
        factory.when(ApplicationContextFactory::getApplicationContext).thenReturn(applicationContext);
        return factory;
    }
}
