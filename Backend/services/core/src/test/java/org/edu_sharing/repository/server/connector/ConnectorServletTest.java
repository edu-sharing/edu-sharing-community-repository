package org.edu_sharing.repository.server.connector;

import com.github.davidmoten.guavamini.Maps;
import org.edu_sharing.alfresco.action.RessourceInfoExecuter;
import org.edu_sharing.alfresco.service.connector.SimpleConnector;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.SimpleErrorWithDetailsException;
import org.hamcrest.CoreMatchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.alfresco.service.cmr.repository.NodeRef;
import org.alfresco.service.cmr.repository.StoreRef;
import org.edu_sharing.alfresco.service.connector.Connector;
import org.edu_sharing.alfresco.service.connector.ConnectorAppSelector;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.security.ConnectorLaunchSigner;
import org.edu_sharing.service.editlock.LockedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import java.io.Serializable;
import java.io.UnsupportedEncodingException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.MatcherAssert.assertThat;

class ConnectorServletTest {

    private ConnectorServlet underTest;

    @BeforeEach
    void setUp() {
        underTest = new ConnectorServlet();
    }

    @Test
    @Disabled
    void handleSimpleConnectorTestOauthFormCurriculum() throws UnsupportedEncodingException, SimpleErrorWithDetailsException {
        SimpleConnector connector = new SimpleConnector();
        SimpleConnector.SimpleConnectorApi api = new SimpleConnector.SimpleConnectorApi();
        connector.setApi(api);
        api.setUrl("https://curriculum-dev.schulcampus-rlp.de/api/v1/kanbans");
        api.setMethod(SimpleConnector.SimpleConnectorApi.Method.Post);
        api.setPostRequestHandler("org.edu_sharing.alfresco.service.connector.defaulthandler.CurriculumPostRequestHandler");
        api.setBodyHandler("org.edu_sharing.alfresco.service.connector.bodyhandler.CurriculumBodyHandler");
        api.setBodyType(SimpleConnector.SimpleConnectorApi.BodyType.Form);
        api.setBody(Map.ofEntries(
                        Map.entry("owner_cn", "uuid")
                )
        );
        SimpleConnector.SimpleConnectorAuthentication authentication = new SimpleConnector.SimpleConnectorAuthentication();
        api.setAuthentication(authentication);
        authentication.setUrl("https://curriculum-dev.schulcampus-rlp.de/oauth/token");
        authentication.setMethod(SimpleConnector.SimpleConnectorApi.Method.Post);
        authentication.setBodyType(SimpleConnector.SimpleConnectorApi.BodyType.Form);
        authentication.setType(SimpleConnector.SimpleConnectorAuthentication.AuthenticationType.OAuth);
        authentication.setBody(Map.ofEntries(
                        Map.entry("grant_type", "client_credentials"),
                        Map.entry("client_id", "xxx"),
                        Map.entry("client_secret", "xxx")
                )
        );
        connector.setId("test");
        HashMap<String, Serializable> result = underTest.handleSimpleConnector(Map.ofEntries(
                Map.entry("curriculum_title", new String[]{"Sample-Kanban " + UUID.randomUUID()}),
                Map.entry("curriculum_description", new String[]{"Sample-Kanban Description " + UUID.randomUUID()})
        ), connector, null);
        assertThat(result.get(CCConstants.CCM_PROP_IO_WWWURL).toString(), CoreMatchers.containsString("https://curriculum-dev.schulcampus-rlp.de/kanbans/"));
    }

    @Test
    void handleSimpleConnectorUrlWithoutApi() {
        SimpleConnector connector = simpleConnectorWithUrl("https://example.tld/md-editor/?nodeId={{nodeId}}&hidePicker=true");

        HashMap<String, Serializable> result = underTest.handleSimpleConnectorUrl(
                Map.of("nodeId", new String[]{"4711"}), connector
        );

        assertThat(result.get(CCConstants.CCM_PROP_IO_WWWURL),
                CoreMatchers.is("https://example.tld/md-editor/?nodeId=4711&hidePicker=true"));
        assertThat(result.get(CCConstants.CCM_PROP_CCRESSOURCETYPE),
                CoreMatchers.is(RessourceInfoExecuter.CCM_RESSOURCETYPE_CONNECTOR));
        assertThat(result.get(CCConstants.CCM_PROP_CCRESSOURCESUBTYPE), CoreMatchers.is("markdown"));
    }

    @Test
    void handleSimpleConnectorUrlDropsUnknownVariables() {
        SimpleConnector connector = simpleConnectorWithUrl("https://example.tld/md-editor/?nodeId={{unknown}}");

        HashMap<String, Serializable> result = underTest.handleSimpleConnectorUrl(Map.of(), connector);

        assertThat(result.get(CCConstants.CCM_PROP_IO_WWWURL), CoreMatchers.is("https://example.tld/md-editor/?nodeId="));
    }

    @Test
    void extractSimpleConnectorTargetRedirectModeRedirect() {
        SimpleConnector connector = simpleConnectorWithUrl("https://example.tld/md-editor/");
        connector.setRedirectMode(SimpleConnector.RedirectMode.Redirect);
        HashMap<String, Serializable> properties = underTest.handleSimpleConnectorUrl(Map.of(), connector);

        String redirect = underTest.extractSimpleConnectorTarget(connector, properties);

        assertThat(redirect, CoreMatchers.is("https://example.tld/md-editor/"));
        // the target must not be stored on the element, but the connector markers must remain
        assertThat(properties.containsKey(CCConstants.CCM_PROP_IO_WWWURL), CoreMatchers.is(false));
        assertThat(properties.get(CCConstants.CCM_PROP_CCRESSOURCESUBTYPE), CoreMatchers.is("markdown"));
    }

    @Test
    void extractSimpleConnectorTargetRedirectModeLinkIsDefault() {
        SimpleConnector connector = simpleConnectorWithUrl("https://example.tld/md-editor/");
        HashMap<String, Serializable> properties = underTest.handleSimpleConnectorUrl(Map.of(), connector);

        String redirect = underTest.extractSimpleConnectorTarget(connector, properties);

        // the target is resolved from the element, so it has to be kept in the properties
        assertThat(connector.getRedirectMode(), CoreMatchers.is(SimpleConnector.RedirectMode.Link));
        assertThat(redirect, CoreMatchers.nullValue());
        assertThat(properties.get(CCConstants.CCM_PROP_IO_WWWURL), CoreMatchers.is("https://example.tld/md-editor/"));
    }

    private static ApplicationInfo app(String id, String launchMethod) {
        ApplicationInfo app = Mockito.mock(ApplicationInfo.class);
        Mockito.when(app.getType()).thenReturn(ApplicationInfo.TYPE_CONNECTOR);
        Mockito.when(app.getAppId()).thenReturn(id);
        Mockito.when(app.getContentUrl()).thenReturn("https://connector.example/app/");
        Mockito.when(app.getString(ApplicationInfo.KEY_LAUNCH_METHOD, null)).thenReturn(launchMethod);
        return app;
    }

    @Test
    void selectsTheOnlyConnectorApp() throws Exception {
        // Arrange
        ApplicationInfo signed = app("c1", "signed");
        ApplicationInfo other = Mockito.mock(ApplicationInfo.class);
        Mockito.when(other.getType()).thenReturn(ApplicationInfo.TYPE_REPOSITORY);

        // Act
        ConnectorAppSelector.ConnectorAppSelection selection = ConnectorAppSelector.selectConnectorApp(List.of(other, signed));

        // Assert
        assertThat(selection.appInfo(), CoreMatchers.is(signed));
        assertThat(selection.legacyAmbiguous(), CoreMatchers.is(false));
    }

    @Test
    void severalConnectorAppsWithASignedOneAreAnError() {
        // Arrange
        List<ApplicationInfo> apps = List.of(app("old", null), app("new", "signed"));

        // Act
        ConnectorAppSelector.ConnectorSelectionException e = org.junit.jupiter.api.Assertions.assertThrows(
                ConnectorAppSelector.ConnectorSelectionException.class, () -> ConnectorAppSelector.selectConnectorApp(apps));

        // Assert
        assertThat(e.getMessage(), CoreMatchers.containsString("must not be registered at the same time"));
    }

    @Test
    void severalLegacyConnectorAppsKeepTheLastOneAndAreFlagged() throws Exception {
        // Arrange
        ApplicationInfo first = app("a", null);
        ApplicationInfo last = app("b", null);

        // Act
        ConnectorAppSelector.ConnectorAppSelection selection = ConnectorAppSelector.selectConnectorApp(List.of(first, last));

        // Assert
        assertThat(selection.appInfo(), CoreMatchers.is(last));
        assertThat(selection.legacyAmbiguous(), CoreMatchers.is(true));
    }

    @Test
    void noConnectorAppIsAnError() {
        // Arrange
        List<ApplicationInfo> apps = List.of();

        // Act
        ConnectorAppSelector.ConnectorSelectionException e = org.junit.jupiter.api.Assertions.assertThrows(
                ConnectorAppSelector.ConnectorSelectionException.class, () -> ConnectorAppSelector.selectConnectorApp(apps));

        // Assert
        assertThat(e.getMessage(), CoreMatchers.is("no connector appinfo registered"));
    }

    @Test
    void buildsAnAutoSubmittingFormWithEscapedValues() {
        // Arrange
        String contentUrl = "https://c.example/app/";
        String token = "a.b\"<c>&'";

        // Act
        String html = ConnectorServlet.buildLaunchForm(contentUrl, token);

        // Assert
        assertThat(html, CoreMatchers.containsString("method=\"POST\" action=\"https://c.example/app/launch\""));
        assertThat(html, CoreMatchers.containsString("<input type=\"hidden\" name=\"launch\" value=\"a.b&quot;&lt;c&gt;&amp;&#39;\">"));
        assertThat(html, CoreMatchers.containsString("<noscript><button type=\"submit\">"));
        assertThat(html, CoreMatchers.containsString(".submit()"));
    }

    @Test
    void formActionWorksWithoutATrailingSlash() {
        // Arrange
        String contentUrl = "https://c.example/app";

        // Act
        String html = ConnectorServlet.buildLaunchForm(contentUrl, "t");

        // Assert
        assertThat(html, CoreMatchers.containsString("action=\"https://c.example/app/launch\""));
    }

    @Test
    void formActionAppendsLaunchToThePathAndKeepsQueryAndFragment() {
        // Arrange
        String contentUrl = "https://c.example/app/?x=1#top";

        // Act
        String html = ConnectorServlet.buildLaunchForm(contentUrl, "t");

        // Assert
        assertThat(html, CoreMatchers.containsString("action=\"https://c.example/app/launch?x=1#top\""));
    }

    @Test
    void formActionEscapesTheUrlAndKeepsTheQuery() {
        // Arrange
        String contentUrl = "https://c.example/app?x=1&y=\"2";

        // Act
        String html = ConnectorServlet.buildLaunchForm(contentUrl, "t");

        // Assert
        assertThat(html, CoreMatchers.containsString("action=\"https://c.example/app/launch?x=1&amp;y=&quot;2\""));
    }

    private ConnectorServlet launchServlet(ConnectorLaunchSigner signer) {
        ConnectorServlet servlet = Mockito.spy(new ConnectorServlet());
        servlet.connectorLaunchSigner = signer;
        Mockito.doReturn(Map.of()).when(servlet).loadProperties(ArgumentMatchers.any());
        Mockito.doReturn("text/plain").when(servlet).resolveMimetype(ArgumentMatchers.any(), ArgumentMatchers.any());
        Mockito.doReturn("de").when(servlet).currentLanguage();
        return servlet;
    }

    private static Connector tinymce() {
        Connector connector = Mockito.mock(Connector.class);
        Mockito.when(connector.getId()).thenReturn(org.edu_sharing.alfresco.service.connector.ConnectorService.ID_TINYMCE);
        Mockito.when(connector.getConnectorId()).thenReturn(null);
        return connector;
    }

    @Test
    void signedLaunchPostsTheTokenWithoutLockingTheNode() throws Exception {
        // Arrange
        ConnectorLaunchSigner signer = Mockito.mock(ConnectorLaunchSigner.class);
        Mockito.when(signer.sign("new", "alice", "n1", org.edu_sharing.alfresco.service.connector.ConnectorService.ID_TINYMCE, "text/plain", "de", true)).thenReturn("the.signed.token");
        ConnectorServlet servlet = launchServlet(signer);
        HttpServletResponse resp = Mockito.mock(HttpServletResponse.class);
        StringWriter body = new StringWriter();
        Mockito.when(resp.getWriter()).thenReturn(new PrintWriter(body, true));
        NodeRef node = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, "n1");

        // Act
        servlet.launch(Mockito.mock(HttpServletRequest.class), resp, app("new", "signed"), tinymce(), node, node, false, null, null, "alice");

        // Assert
        Mockito.verify(servlet, Mockito.never()).lockNode(ArgumentMatchers.any());
        Mockito.verify(servlet, Mockito.never()).pushToConnector(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any());
        Mockito.verify(resp).setContentType("text/html; charset=UTF-8");
        Mockito.verify(resp).setHeader("Cache-Control", "no-store");
        Mockito.verify(resp).setHeader("Pragma", "no-cache");
        assertThat(body.toString(), CoreMatchers.containsString("action=\"https://connector.example/app/launch\""));
        assertThat(body.toString(), CoreMatchers.containsString("name=\"launch\" value=\"the.signed.token\""));
    }

    @Test
    void signedLaunchUsesLtiAsToolForToolInstancesAndReadOnlyAct() throws Exception {
        // Arrange
        ConnectorLaunchSigner signer = Mockito.mock(ConnectorLaunchSigner.class);
        Mockito.when(signer.sign("new", "alice", "n1", "LTI", "text/plain", "de", false)).thenReturn("lti.token");
        ConnectorServlet servlet = launchServlet(signer);
        HttpServletResponse resp = Mockito.mock(HttpServletResponse.class);
        StringWriter body = new StringWriter();
        Mockito.when(resp.getWriter()).thenReturn(new PrintWriter(body, true));
        NodeRef node = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, "n1");

        // Act
        servlet.launch(Mockito.mock(HttpServletRequest.class), resp, app("new", "signed"), tinymce(), node, node, true, "tool-instance", null, "alice");

        // Assert
        assertThat(body.toString(), CoreMatchers.containsString("value=\"lti.token\""));
    }

    @Test
    void legacyLaunchLocksTheNodeForTinymceAndRedirectsWithPayload() throws Exception {
        // Arrange
        ConnectorServlet servlet = launchServlet(Mockito.mock(ConnectorLaunchSigner.class));
        Mockito.doNothing().when(servlet).lockNode(ArgumentMatchers.any());
        Mockito.doNothing().when(servlet).pushToConnector(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any());
        HttpServletResponse resp = Mockito.mock(HttpServletResponse.class);
        HttpServletRequest req = Mockito.mock(HttpServletRequest.class, Mockito.RETURNS_DEEP_STUBS);
        ApplicationInfo home = Mockito.mock(ApplicationInfo.class);
        NodeRef node = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, "n1");
        ApplicationInfo legacyApp = app("old", null);

        // Act
        servlet.launch(req, resp, legacyApp, tinymce(), node, node, false, null, home, "alice");

        // Assert
        Mockito.verify(servlet).lockNode(node);
        Mockito.verify(servlet).pushToConnector(ArgumentMatchers.any(), ArgumentMatchers.eq(legacyApp), ArgumentMatchers.eq(resp));
        Mockito.verify(resp, Mockito.never()).setContentType(ArgumentMatchers.anyString());
    }

    @Test
    void legacyLaunchAnswers403IfTheNodeIsLocked() throws Exception {
        // Arrange
        ConnectorServlet servlet = launchServlet(Mockito.mock(ConnectorLaunchSigner.class));
        Mockito.doThrow(new LockedException(Mockito.mock(org.edu_sharing.service.editlock.LockBy.class))).when(servlet).lockNode(ArgumentMatchers.any());
        HttpServletResponse resp = Mockito.mock(HttpServletResponse.class);
        NodeRef node = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, "n1");

        // Act
        servlet.launch(Mockito.mock(HttpServletRequest.class), resp, app("old", null), tinymce(), node, node, false, null, null, "alice");

        // Assert
        Mockito.verify(resp).sendError(HttpServletResponse.SC_FORBIDDEN, "node is locked by another user");
        Mockito.verify(servlet, Mockito.never()).pushToConnector(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any());
    }

    private SimpleConnector simpleConnectorWithUrl(String url) {
        SimpleConnector connector = new SimpleConnector();
        connector.setId("markdown");
        connector.setUrl(url);
        return connector;
    }
}
