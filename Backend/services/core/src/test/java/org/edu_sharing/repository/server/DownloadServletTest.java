package org.edu_sharing.repository.server;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.edu_sharing.repository.server.authentication.ContextManagementFilter;
import org.edu_sharing.service.nodeservice.NodeService;
import org.edu_sharing.service.nodeservice.NodeServiceFactory;
import org.edu_sharing.service.nodeservice.NodeServiceHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DownloadServletTest {

    @AfterEach
    void tearDown() {
        ContextManagementFilter.accessTool.remove();
    }

    @Test
    void forbiddenDownloadAnswers403InsteadOfBeingWrappedInto500() {
        // Arrange
        ContextManagementFilter.accessTool.remove();
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getParameter("nodeId")).thenReturn("node-1");
        HttpServletResponse response = mock(HttpServletResponse.class);
        NodeService nodeService = mock(NodeService.class);
        when(nodeService.getProperty(any(), any(), any(), any())).thenReturn("file.html");
        NodeServiceFactory factory = mock(NodeServiceFactory.class);
        when(factory.getLocalService()).thenReturn(nodeService);
        try (MockedStatic<NodeServiceFactory> factories = Mockito.mockStatic(NodeServiceFactory.class);
             MockedStatic<NodeServiceHelper> helper = Mockito.mockStatic(NodeServiceHelper.class)) {
            factories.when(NodeServiceFactory::getInstance).thenReturn(factory);
            helper.when(() -> NodeServiceHelper.downloadAllowed("node-1")).thenReturn(false);

            // Act
            ErrorFilter.ErrorFilterException thrown = assertThrows(ErrorFilter.ErrorFilterException.class,
                    () -> new DownloadServlet().doGet(request, response));

            // Assert
            assertEquals(HttpServletResponse.SC_FORBIDDEN, thrown.getStatusCode());
            assertEquals(null, thrown.getCause());
        }
    }
}
