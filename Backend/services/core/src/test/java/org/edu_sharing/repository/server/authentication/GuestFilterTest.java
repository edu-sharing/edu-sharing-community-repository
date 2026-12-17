package org.edu_sharing.repository.server.authentication;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.edu_sharing.repository.server.AuthenticationTool;
import org.edu_sharing.repository.server.RepoFactory;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GuestFilterTest {

    private static final String REST_AUDIENCE = "https://repo.example.org/edu-sharing/rest";

    private final GuestFilter underTest = new GuestFilter();

    private static HttpServletRequest bearerRequest(String audience) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        String token = new PlainJWT(new JWTClaimsSet.Builder().subject("alice").audience(List.of(audience)).build()).serialize();
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        when(request.getContextPath()).thenReturn("/edu-sharing");
        when(request.getRequestURI()).thenReturn("/edu-sharing/rest/node/v1/nodes");
        return request;
    }

    private static MockedStatic<ApplicationInfoList> homeRepository() {
        ApplicationInfo home = mock(ApplicationInfo.class);
        when(home.getClientBaseUrl()).thenReturn("https://repo.example.org/edu-sharing");
        when(home.getAppId()).thenReturn("repo-app-1");
        MockedStatic<ApplicationInfoList> list = Mockito.mockStatic(ApplicationInfoList.class);
        list.when(ApplicationInfoList::getHomeRepository).thenReturn(home);
        return list;
    }

    @Test
    @DisplayName("F-004 AC-15 creates no guest session for a bearer request with the rest audience")
    void createsNoGuestSessionForABearerRequestWithTheRestAudience() throws Exception {
        // Arrange
        HttpServletRequest rest = bearerRequest(REST_AUDIENCE);
        HttpServletRequest other = bearerRequest("legacy-client-id");
        HttpServletResponse response = mock(HttpServletResponse.class);
        FilterChain restChain = mock(FilterChain.class);
        FilterChain otherChain = mock(FilterChain.class);
        AuthenticationTool authTool = mock(AuthenticationTool.class);

        try (MockedStatic<ApplicationInfoList> list = homeRepository();
             MockedStatic<RepoFactory> repoFactory = Mockito.mockStatic(RepoFactory.class)) {
            repoFactory.when(() -> RepoFactory.getAuthenticationToolInstance(anyString())).thenReturn(authTool);

            // Act
            underTest.doFilter(rest, response, restChain);

            // Assert
            verify(restChain).doFilter(rest, response);
            verify(rest, never()).getSession();
            verify(rest, never()).getSession(anyBoolean());
            repoFactory.verifyNoInteractions();

            // Act: another audience is handled by the guest filter as before
            underTest.doFilter(other, response, otherChain);

            // Assert
            repoFactory.verify(() -> RepoFactory.getAuthenticationToolInstance("repo-app-1"));
            verify(other).getSession(true);
            verify(otherChain).doFilter(other, response);
        }
    }
}
