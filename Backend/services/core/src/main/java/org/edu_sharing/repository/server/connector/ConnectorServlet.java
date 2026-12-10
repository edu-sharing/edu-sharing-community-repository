package org.edu_sharing.repository.server.connector;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.alfresco.service.cmr.repository.NodeRef;
import org.alfresco.service.cmr.repository.StoreRef;
import org.apache.commons.collections.IteratorUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.NameValuePair;
import org.apache.http.client.entity.UrlEncodedFormEntity;
import org.apache.http.client.methods.RequestBuilder;
import org.apache.http.message.BasicNameValuePair;
import org.apache.http.util.EntityUtils;
import org.apache.log4j.Logger;
import org.edu_sharing.alfresco.action.RessourceInfoExecuter;
import org.edu_sharing.alfresco.service.connector.*;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.client.tools.UrlTool;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.MCAlfrescoBaseClient;
import org.edu_sharing.repository.server.SimpleErrorWithDetailsException;
import org.edu_sharing.repository.server.tools.ApplicationInfo;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.repository.server.tools.http.HttpQueryTool;
import org.edu_sharing.repository.server.tools.security.ConnectorLaunchSigner;
import org.edu_sharing.repository.server.tools.security.Encryption;
import org.edu_sharing.service.InsufficientPermissionException;
import org.edu_sharing.service.connector.ConnectorServiceFactory;
import org.edu_sharing.service.connector.SimpleConnectorAttributes;
import org.edu_sharing.service.editlock.EditLockServiceFactory;
import org.edu_sharing.service.editlock.LockedException;
import org.edu_sharing.service.mime.MimeTypesV2;
import org.edu_sharing.service.nodeservice.NodeService;
import org.edu_sharing.service.nodeservice.NodeServiceFactory;
import org.edu_sharing.service.nodeservice.NodeServiceHelper;
import org.edu_sharing.service.permission.PermissionService;
import org.edu_sharing.service.permission.PermissionServiceFactory;
import org.edu_sharing.service.toolpermission.ToolPermissionServiceFactory;
import org.edu_sharing.spring.servlet.SpringHttpServlet;
import org.jetbrains.annotations.NotNull;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.io.Serializable;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;


public class ConnectorServlet extends SpringHttpServlet {

	@Autowired
	ConnectorLaunchSigner connectorLaunchSigner;

	private static Logger logger = Logger.getLogger(ConnectorServlet.class);

	@Override
	protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
		String connectorId = req.getParameter("connectorId");
		String nodeId = req.getParameter("nodeId");


		Map<String,String> auth = AuthenticationToolAPI.getInstance().validateAuthentication(req.getSession());

		if(auth == null){
			resp.sendError(HttpServletResponse.SC_UNAUTHORIZED);
			return;
		}

		ApplicationInfo homeRepo = ApplicationInfoList.getHomeRepository();

		boolean readOnly=true;
		boolean isCollection;
		String toolInstanceNodeId = null;
		NodeRef nodeRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
		NodeRef nodeRefOriginal = nodeRef;
		try{
			MCAlfrescoBaseClient repoClient = null;
			NodeService nodeService = NodeServiceFactory.getInstance().getLocalService();
			PermissionService permissionService = PermissionServiceFactory.getInstance().getLocalService();
			// if collection ref, use original node
			isCollection = NodeServiceHelper.hasAspect(nodeRef, CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE);
			if(isCollection){
				nodeRefOriginal = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeService.getProperty(StoreRef.PROTOCOL_WORKSPACE,StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),nodeId,CCConstants.CCM_PROP_IO_ORIGINAL));
			}
			// for writing, access to the original is required
			readOnly=!permissionService.hasPermission(StoreRef.PROTOCOL_WORKSPACE,StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),nodeRefOriginal.getId(),CCConstants.PERMISSION_WRITE);
			// check if user has permissions on the real node (i.e. the reference io)
			if(!permissionService.hasPermission(StoreRef.PROTOCOL_WORKSPACE,StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),nodeId,CCConstants.PERMISSION_READ_ALL)){
				resp.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}
			// run as system since we're may having redirected to an original io where the user might not have permissions on the original node
			String toolInstanceNodeRef = (String) NodeServiceHelper.getPropertiesOriginal(nodeRef).get(CCConstants.CCM_PROP_TOOL_OBJECT_TOOLINSTANCEREF);
			if(toolInstanceNodeRef != null) {
				toolInstanceNodeId = new NodeRef(toolInstanceNodeRef).getId();
			}
		}catch(Throwable e){
			logger.error(e.getMessage(),e);
			resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR,e.getMessage());
			return;
		}

		Connector connector = null;
		if(connectorId != null) {
			// use the unfiltered list, so a missing toolpermission leads to a 403 and not to an "unknown connector" error
			ConnectorList connectorList = ConnectorServiceFactory.getConnectorService().getConnectorList();
			connector = connectorList.getConnectors().stream().filter(c -> c.getId().equals(connectorId)).findAny().orElse(null);
			Optional<SimpleConnector> simpleConnector = connectorList.getSimpleConnectors() == null
					? Optional.empty()
					: connectorList.getSimpleConnectors().stream().filter(c -> c.getId().equals(connectorId)).findAny();

			if(connector == null && simpleConnector.isEmpty()){
				logger.error("no valid connector " + connectorId);
				resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR,"no valid connector");
				return;
			}

			if(!ToolPermissionServiceFactory.getInstance().hasToolPermissionForConnector(connectorId)){
				resp.sendError(HttpServletResponse.SC_FORBIDDEN);
				return;
			}

			if(simpleConnector.isPresent()) {
				Map<String, String[]> requestParameters = convertParameters(req);
				requestParameters.put(SimpleConnectorAttributes.ATTRIBUTE_ORIGINAL_NODE_ID,
						new String[]{ SimpleConnectorAttributes.resolveReferenceOriginalNodeId(nodeId) });
				HashMap<String, Serializable> properties;
				if(simpleConnector.get().getApi() == null) {
					if(StringUtils.isEmpty(simpleConnector.get().getUrl())) {
						logger.error("simple connector " + connectorId + " has neither an \"api\" nor an \"url\" configured");
						resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "no valid connector");
						return;
					}
					properties = handleSimpleConnectorUrl(requestParameters, simpleConnector.get());
				} else {
					// the target is provided by the api result / the postRequestHandler
					properties = handleSimpleConnector(requestParameters, simpleConnector.get(), nodeRefOriginal);
				}
				String redirect = extractSimpleConnectorTarget(simpleConnector.get(), properties);
				NodeServiceFactory.getInstance().getLocalService().updateNodeNative(nodeRefOriginal.getId(), properties);
				if(redirect == null) {
					try {
						// try to re-fetch to obey Node Interceptors!
						redirect = (String) NodeServiceHelper.getProperties(nodeRefOriginal).get(CCConstants.CCM_PROP_IO_WWWURL);
					} catch (Throwable e) {
						redirect = (String) properties.get(CCConstants.CCM_PROP_IO_WWWURL);
					}
				}
				if(StringUtils.isEmpty(redirect)) {
					logger.error("simple connector " + connectorId + " did not provide any target url (" + CCConstants.CCM_PROP_IO_WWWURL + ")");
					resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "no valid connector");
					return;
				}
				resp.sendRedirect(redirect);
				return;
			}
		}

		ApplicationInfo connectorAppInfo;
		try {
			ConnectorAppSelection selection = selectConnectorApp(ApplicationInfoList.getApplicationInfos().values());
			connectorAppInfo = selection.appInfo();
			if (selection.legacyAmbiguous()) {
				logger.warn("several connector apps are registered, none uses launch_method=" + ApplicationInfo.LAUNCH_METHOD_SIGNED
						+ ": using the last one (" + connectorAppInfo.getAppId() + "), the legacy launch is deprecated");
			}
		} catch (ConnectorSelectionException e) {
			logger.error(e.getMessage());
			resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, e.getMessage());
			return;
		}

		launch(req, resp, connectorAppInfo, connector, nodeRef, nodeRefOriginal, readOnly, toolInstanceNodeId, homeRepo,
				auth.get(CCConstants.AUTH_USERNAME));
	}

	/**
	 * The app that is registered as connector and receives the launch.
	 * <ul>
	 *   <li>exactly one: that one</li>
	 *   <li>several, at least one with {@code launch_method=signed}: not allowed (old and new connector at the same time), {@link ConnectorSelectionException}</li>
	 *   <li>several, none signed: the last one as before, flagged in {@link ConnectorAppSelection#legacyAmbiguous()} (deprecated)</li>
	 *   <li>none: {@link ConnectorSelectionException}</li>
	 * </ul>
	 * The order is the one of the given collection.
	 */
	static ConnectorAppSelection selectConnectorApp(Collection<ApplicationInfo> apps) throws ConnectorSelectionException {
		List<ApplicationInfo> connectors = apps.stream().filter(a -> ApplicationInfo.TYPE_CONNECTOR.equals(a.getType())).toList();
		if (connectors.isEmpty()) {
			throw new ConnectorSelectionException("no connector appinfo registered");
		}
		if (connectors.size() == 1) {
			return new ConnectorAppSelection(connectors.get(0), false);
		}
		if (connectors.stream().anyMatch(ConnectorServlet::isSigned)) {
			throw new ConnectorSelectionException("several connector apps are registered and at least one uses launch_method="
					+ ApplicationInfo.LAUNCH_METHOD_SIGNED + ": an old and a new connector must not be registered at the same time");
		}
		return new ConnectorAppSelection(connectors.get(connectors.size() - 1), true);
	}

	static boolean isSigned(ApplicationInfo app) {
		return ApplicationInfo.LAUNCH_METHOD_SIGNED.equals(app.getString(ApplicationInfo.KEY_LAUNCH_METHOD, null));
	}

	record ConnectorAppSelection(ApplicationInfo appInfo, boolean legacyAmbiguous) {
	}

	static class ConnectorSelectionException extends Exception {
		ConnectorSelectionException(String message) {
			super(message);
		}
	}

	/**
	 * Hands the user over to the connector: signed launch (form post of a JWS) if the app says {@code launch_method=signed}, otherwise the
	 * deprecated redirect with the encrypted payload (including the edit lock for TinyMCE).
	 */
	void launch(HttpServletRequest req, HttpServletResponse resp, ApplicationInfo connectorAppInfo, Connector connector, NodeRef nodeRef,
				NodeRef nodeRefOriginal, boolean readOnly, String toolInstanceNodeId, ApplicationInfo homeRepo, String user) throws IOException {
		String nodeId = nodeRef.getId();
		Map<String, Object> properties;
		try {
			properties = loadProperties(nodeRef);
		} catch (Throwable e1) {
			resp.sendError(HttpServletResponse.SC_BAD_REQUEST, "node id is invalid or can not be accessed");
			return;
		}
		boolean signed = isSigned(connectorAppInfo);
		if(!signed && connector != null && ConnectorService.ID_TINYMCE.equals(connector.getId())){
			try{
				if(!readOnly)
					lockNode(nodeRefOriginal);
			}catch( LockedException e){
				resp.sendError(HttpServletResponse.SC_FORBIDDEN, "node is locked by another user");
				return;
			}catch( InsufficientPermissionException e){
				resp.sendError(HttpServletResponse.SC_FORBIDDEN, e.getMessage());
				return;
			}
		}

		try{
			if(signed) {
				String tool = null;
				String mimetype = null;
				if(connector != null) {
					tool = connector.getConnectorId()!=null ? connector.getConnectorId() : connector.getId();
					mimetype = resolveMimetype(properties, nodeRef);
				}
				if(StringUtils.isNotBlank(toolInstanceNodeId)) {
					tool = "LTI";
				}
				String token = connectorLaunchSigner.sign(connectorAppInfo.getAppId(), user, nodeId, tool, mimetype, currentLanguage(), !readOnly);
				writeSignedLaunch(resp, connectorAppInfo.getContentUrl(), token);
				return;
			}

			JSONObject jsonObject = new JSONObject();
			// connector get's the real node id. API can handle permissions for references this way
			jsonObject.put("node",nodeId);

			if(connector != null) {
				jsonObject.put("endpoint",connector.getUrl());
				jsonObject.put("tool", connector.getConnectorId()!=null ? connector.getConnectorId() : connector.getId());
				jsonObject.put("defaultCreateElement", connector.getDefaultCreateElement());
				String mimetype = resolveMimetype(properties, nodeRef);
				jsonObject.put("mimetype",mimetype);
				for(ConnectorFileType filetype : connector.getFiletypes()){
					if(filetype.getMimetype().equals(mimetype))
						jsonObject.put("filetype", filetype.getFiletype());
				}

				for(ConnectorFileType filetype : connector.getFiletypes()){
					if(filetype.getMimetype().equals(mimetype))
						jsonObject.put("filetype", filetype.getFiletype());
				}
			}

			if(toolInstanceNodeId != null && !toolInstanceNodeId.trim().equals("")) {
				jsonObject.put("tool","LTI");
			}
			// hint that connector should start in edit mode (i.e. for onlyOffice read/preview mode skip)
			jsonObject.put("preferEdit", Boolean.parseBoolean(req.getParameter("preferEdit")));
			jsonObject.put("ts", System.currentTimeMillis() / 1000);
			jsonObject.put("sessionId", req.getSession().getId());
			jsonObject.put("language", currentLanguage());
			jsonObject.put("ticket", req.getSession().getAttribute(CCConstants.AUTH_TICKET));
			jsonObject.put("api_url",homeRepo.getClientBaseUrl() + "/rest");
			jsonObject.put("appid",homeRepo.getAppId());

			logger.debug("jsonObject:" + jsonObject);


			pushToConnector(jsonObject,connectorAppInfo,resp);

		}catch(Exception e){
			logger.error(e.getMessage(), e);
			resp.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR,e.getMessage());
			return;
		}
	}

	Map<String, Object> loadProperties(NodeRef nodeRef) {
		try {
			return NodeServiceHelper.getPropertiesOriginal(nodeRef);
		} catch (Throwable t) {
			throw new IllegalArgumentException(t);
		}
	}

	void lockNode(NodeRef nodeRefOriginal) throws LockedException, InsufficientPermissionException {
		EditLockServiceFactory.getEditLockService().lock(nodeRefOriginal);
	}

	String resolveMimetype(Map<String, Object> properties, NodeRef nodeRef) {
		return MimeTypesV2.getMimeType(properties, NodeServiceHelper.getType(nodeRef));
	}

	/**
	 * The two-letter language of the current user (e.g. {@code de}) from {@code getCurrentLanguage()}, as the connector expects it for the
	 * {@code lang} claim; not {@code getCurrentLocale()}, which returns e.g. {@code de_DE}. Null if it cannot be determined.
	 */
	String currentLanguage() {
		try {
			return AuthenticationToolAPI.getInstance().getCurrentLanguage();
		} catch (Throwable t) {
			return null;
		}
	}

	/**
	 * Answers with a page that posts the signed token to {@code <contenturl>/launch} by itself. The token is in the body of a POST, not in a url,
	 * so it does not end up in logs or the history of the browser. The inline script is allowed by the default {@code angular.headers}
	 * Content-Security-Policy of {@code /eduservlet/*} ({@code script-src} contains {@code 'unsafe-inline'}, also in the stricter variant of the
	 * reference configuration); without it the {@code noscript} button does the same.
	 */
	void writeSignedLaunch(HttpServletResponse resp, String contentUrl, String token) throws IOException {
		resp.setContentType("text/html; charset=UTF-8");
		resp.setCharacterEncoding("UTF-8");
		resp.setHeader("Cache-Control", "no-store");
		resp.setHeader("Pragma", "no-cache");
		resp.getWriter().write(buildLaunchForm(contentUrl, token));
	}

	/**
	 * The page that posts the token to {@code <contenturl>/launch}: {@code /launch} is appended to the path of the content url, a query string
	 * and a fragment stay where they are. Values are HTML-escaped.
	 */
	static String buildLaunchForm(String contentUrl, String token) {
		UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(StringUtils.defaultString(contentUrl));
		String path = StringUtils.removeEnd(StringUtils.defaultString(builder.build().getPath()), "/");
		String action = builder.replacePath(path + "/launch").build().toUriString();
		return """
				<!DOCTYPE html>
				<html><head><meta charset="UTF-8"><title>Launch</title></head><body>
				<form id="launch" method="POST" action="%s">
				<input type="hidden" name="launch" value="%s">
				<noscript><button type="submit">Continue</button></noscript>
				</form>
				<script>document.getElementById('launch').submit();</script>
				</body></html>""".formatted(HtmlUtils.htmlEscape(action), HtmlUtils.htmlEscape(token));
	}

	private Map<String, String[]> convertParameters(HttpServletRequest req) {
		HashMap<String, String[]> converted = new HashMap<>();
		IteratorUtils.toList(req.getParameterNames().asIterator()).forEach(key -> converted.put(key.toString(), req.getParameterValues(key.toString())));
		return converted;
	}

	/**
	 * a connector without an api: the configured url is the target of the element
	 */
	HashMap<String, Serializable> handleSimpleConnectorUrl(Map<String, String[]> requestParameters, SimpleConnector simpleConnector) {
		HashMap<String, Serializable> properties = simpleConnectorBaseProperties(simpleConnector);
		properties.put(CCConstants.CCM_PROP_IO_WWWURL,
				SimpleConnectorAttributes.replaceForUrl(requestParameters, simpleConnector.getUrl()));
		return properties;
	}

	/**
	 * @return the target url in case it should not be stored on the element
	 *         ({@link SimpleConnector.RedirectMode#Redirect}, the url is removed from the given properties),
	 *         null in case it has to be resolved from the element after the properties were written
	 *         ({@link SimpleConnector.RedirectMode#Link})
	 */
	String extractSimpleConnectorTarget(SimpleConnector simpleConnector, Map<String, Serializable> properties) {
		if(SimpleConnector.RedirectMode.Redirect.equals(simpleConnector.getRedirectMode())) {
			return (String) properties.remove(CCConstants.CCM_PROP_IO_WWWURL);
		}
		return null;
	}

	/**
	 * properties marking the element as being handled by the given connector
	 */
	private HashMap<String, Serializable> simpleConnectorBaseProperties(SimpleConnector simpleConnector) {
		HashMap<String, Serializable> properties = new HashMap<>();
		properties.put(CCConstants.CCM_PROP_CCRESSOURCETYPE, RessourceInfoExecuter.CCM_RESSOURCETYPE_CONNECTOR);
		properties.put(CCConstants.CCM_PROP_CCRESSOURCESUBTYPE, simpleConnector.getId());
		return properties;
	}

	HashMap<String, Serializable> handleSimpleConnector(Map<String, String[]> requestParameters, SimpleConnector simpleConnector, NodeRef nodeRefOriginal) throws UnsupportedEncodingException, SimpleErrorWithDetailsException {
		RequestBuilder builder = null;
		String url = SimpleConnectorAttributes.replaceForUrl(requestParameters, simpleConnector.getApi().getUrl());
		if(simpleConnector.getApi().getMethod().equals(SimpleConnector.SimpleConnectorApi.Method.Post)) {
			builder = RequestBuilder.post(url);
			try {
				SimpleConnectorHelper.addAuthentication(simpleConnector, builder);
			}catch(Throwable t){
				throw new SimpleErrorWithDetailsException("Authentication failed for connector " + simpleConnector.getId() + ". Check the configuration.");
			}
			if(simpleConnector.getApi().getBodyType() == null) {

			} else if(simpleConnector.getApi().getBodyType().equals(SimpleConnector.SimpleConnectorApi.BodyType.Form)) {
				List<? extends NameValuePair> data = mapSimpleConnectorBody(requestParameters, simpleConnector);
				try {
					logger.debug(EntityUtils.toString(new UrlEncodedFormEntity(data, StandardCharsets.UTF_8)));
				}catch(Throwable ignored) {}
				builder.setEntity(new UrlEncodedFormEntity(data, StandardCharsets.UTF_8));
				builder.setHeader("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
			}
		}
		String resultStr = new HttpQueryTool().query(builder);
		try {
			JSONObject result = new JSONObject(resultStr);
			HashMap<String, Serializable> properties = simpleConnectorBaseProperties(simpleConnector);
		if(StringUtils.isNotEmpty(simpleConnector.getApi().getPostRequestHandler())) {
			SimpleConnector.ConnectorRequest request = new SimpleConnector.ConnectorRequest(
					requestParameters, simpleConnector, nodeRefOriginal
			);
			try {
				properties.putAll(
						((SimpleConnector.PostRequestHandler)Class.forName(simpleConnector.getApi().getPostRequestHandler()).getDeclaredConstructor().newInstance()).handleRequest(request, result)
				);
			} catch (Throwable t) {
				throw new RuntimeException("Error for postRequestHandler", t);
			}
		}
		return properties;
		} catch(JSONException e) {
			logger.warn("Invalid json received from API " + builder, e);
			throw e;
		}
	}

	@NotNull
	private List<BasicNameValuePair> mapSimpleConnectorBody(Map<String, String[]> requestParameters, SimpleConnector simpleConnector) {
		List<BasicNameValuePair> pairs = simpleConnector.getApi().getBody().entrySet().stream()
				.map((e) -> new BasicNameValuePair(e.getKey(), SimpleConnectorAttributes.replace(requestParameters, e.getValue().toString(), StringUtils::join)))
				.filter(f -> StringUtils.isNotBlank(f.getValue()))
				.collect(Collectors.toList());
		if (StringUtils.isNotEmpty(simpleConnector.getApi().getBodyHandler())) {
			try {
				SimpleConnector.BodyHandler handler = ((SimpleConnector.BodyHandler) Class.forName(simpleConnector.getApi().getBodyHandler()).getDeclaredConstructor().newInstance());
				pairs = handler.handle(pairs, requestParameters, simpleConnector);
			} catch(Exception e) {
				logger.warn(e.getMessage(), e);
			}
		}
		return pairs;
	}

	/**
	 * Legacy launch: redirect with the payload encrypted for the connector (AES, key RSA-encrypted) in the url.
	 *
	 * @deprecated use the signed launch ({@code launch_method=signed}, see {@link ConnectorLaunchSigner}), which posts a JWS signed by this
	 * repository and carries neither session id nor ticket
	 */
	@Deprecated
	public void pushToConnector(JSONObject jsonObject, ApplicationInfo connectorAppInfo, HttpServletResponse resp) throws Exception{
		/**
		 * encrypt the values with AES to prevent the length limit of 245 bytes with RSA
		 */
		KeyGenerator keygen = KeyGenerator.getInstance("AES");
		//maybe use 256:
		//http://www.oracle.com/technetwork/java/javase/downloads/jce8-download-2133166.html
		keygen.init(128);
		SecretKey aesKey = keygen.generateKey();
		Encryption eAES = new Encryption("AES");
		byte[] encrypted = eAES.encrypt(jsonObject.toString(), aesKey);
		String url = UrlTool.setParam(connectorAppInfo.getContentUrl(), "e", URLEncoder.encode(java.util.Base64.getEncoder().encodeToString(encrypted)));

		/**
		 * encrypt the AES key with RSA public key
		 */
		Encryption eRSA = new Encryption("RSA");
		byte[] aesKeyEncrypted = eRSA.encrypt(aesKey.getEncoded(), eRSA.getPemPublicKey(connectorAppInfo.getPublicKey()));
		url = UrlTool.setParam(url, "k", URLEncoder.encode(java.util.Base64.getEncoder().encodeToString(aesKeyEncrypted)));
		logger.info("url:" + url + "  length:" + url.length());
		resp.sendRedirect(url);
	}
}
