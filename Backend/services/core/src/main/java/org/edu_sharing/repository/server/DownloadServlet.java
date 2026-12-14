package org.edu_sharing.repository.server;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.SneakyThrows;
import org.alfresco.model.ContentModel;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.service.cmr.repository.ContentReader;
import org.alfresco.service.cmr.repository.NodeRef;
import org.alfresco.service.cmr.repository.StoreRef;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang.StringUtils;
import org.apache.log4j.Logger;
import org.edu_sharing.metadataset.v2.tools.MetadataHelper;
import org.edu_sharing.metadataset.v2.tools.MetadataTemplateRenderer;
import org.edu_sharing.repository.client.rpc.Share;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.authentication.ContextManagementFilter;
import org.edu_sharing.repository.server.tools.*;
import org.edu_sharing.repository.server.tracking.TrackingTool;
import org.edu_sharing.repository.tools.URLHelper;
import org.edu_sharing.restservices.NodeDao;
import org.edu_sharing.restservices.RepositoryDao;
import org.edu_sharing.service.InsufficientPermissionException;
import org.edu_sharing.service.nodeservice.NodeService;
import org.edu_sharing.service.nodeservice.NodeServiceFactory;
import org.edu_sharing.service.nodeservice.NodeServiceHelper;
import org.edu_sharing.service.permission.PermissionChecking;
import org.edu_sharing.service.share.GlobalShareService;
import org.edu_sharing.service.share.GlobalShareServiceImpl;
import org.edu_sharing.service.tracking.ActivityEventService;
import org.edu_sharing.service.tracking.ActivityOnNodeEventType;
import org.edu_sharing.spring.ApplicationContextFactory;
import org.edu_sharing.spring.servlet.SpringHttpServlet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StreamUtils;

import java.io.*;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;


@SuppressWarnings("SpringJavaInjectionPointsAutowiringInspection")
public class DownloadServlet extends SpringHttpServlet {
    static Logger logger = Logger.getLogger(DownloadServlet.class);


    @Autowired
    protected transient PermissionChecking permissionChecking;

    @Autowired
    protected transient ActivityEventService activityEventService;

    @SneakyThrows
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws ServletException, IOException {

        String nodeId = req.getParameter("nodeId");
        String repositoryId = req.getParameter("repositoryId");
        if (repositoryId != null && ApplicationInfoList.isLocalRepository(repositoryId)) {
            repositoryId = null;
        }
        String nodeIds = req.getParameter("nodeIds");
        String fileName = req.getParameter("fileName");
        Mode mode = req.getParameter("mode") != null ? Mode.valueOf(req.getParameter("mode")) : Mode.redirect;
        if (nodeIds != null) {
            downloadZip(req, resp, nodeIds.split(","), null, null, null, fileName);
            return;
        }
        try {
            downloadNodeInternal(nodeId, repositoryId, req, resp, fileName, mode);
        } catch (InsufficientPermissionException e) {
            resp.sendRedirect(URLHelper.getBaseUrl(true) + "/" + URLHelper.NG_COMPONENTS_ERROR + "/" + HttpServletResponse.SC_FORBIDDEN);
        }

    }

    private void downloadNodeInternal(
            String nodeId,
            String repositoryId,
            HttpServletRequest req, HttpServletResponse resp,
            String fileName, Mode mode) throws ServletException, InsufficientPermissionException {
        try {
            // allow signature based auth from connector to bypass the download/content access
            NodeService nodeService = repositoryId == null ? NodeServiceFactory.getInstance().getLocalService() : NodeServiceFactory.getInstance().getService(repositoryId);
            logger.debug("Access tool: " + ContextManagementFilter.accessTool.get());

            NodeRef nodeRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
            String version = req.getParameter("version");
            if (version != null && version.isEmpty()) {
                version = null;}

            String name = null;
			 if(fileName != null ){
				 name = fileName;
			 }else{
				 if(version != null) {
					 name = (String)nodeService.getVersionProperty(nodeRef.getStoreRef().getProtocol(), nodeRef.getStoreRef().getIdentifier(), nodeRef.getId(), CCConstants.CM_NAME,version);
				 }
				 if(name == null) name = nodeService.getProperty(nodeRef.getStoreRef().getProtocol(), nodeRef.getStoreRef().getIdentifier(), nodeRef.getId(), CCConstants.CM_NAME);
			 }
			// metadata export only requires read permission (enforced via NodeDao), not download permission
            if ("true".equalsIgnoreCase(req.getParameter("metadata"))) {
                String metadata = getMetadataRenderer(nodeRef).render("io_text");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                out.write(metadata.getBytes());
				outputData(resp,name + ".txt", out, "text/plain");
                return;
            }
            if (repositoryId == null &&
					!NodeServiceHelper.downloadAllowed(nodeId) &&
					!(
							ContextManagementFilter.accessTool.get() != null &&
									(
											ApplicationInfo.TYPE_CONNECTOR.equals(ContextManagementFilter.accessTool.get().getApplicationInfo().getType()) ||
											(
													ApplicationInfo.TYPE_LMS.equals(ContextManagementFilter.accessTool.get().getApplicationInfo().getType()) &&
													"curriculum".equals(ContextManagementFilter.accessTool.get().getApplicationInfo().getSubtype())
											)
									)
					)
			) {
				logger.info("Download forbidden for node " + nodeId);
				throw new ErrorFilter.ErrorFilterException(HttpServletResponse.SC_FORBIDDEN);
			}String originalNodeId;
            if (repositoryId == null) {
                // do only track downloads if it was not accessed by the connector service
                if (ContextManagementFilter.accessTool.get() == null ||
                        !ApplicationInfo.TYPE_CONNECTOR.equals(ContextManagementFilter.accessTool.get().getApplicationInfo().getType())) {
                    activityEventService.trackActivityOnNode(nodeRef, null, ActivityOnNodeEventType.DOWNLOAD_MATERIAL, AuthenticationUtil.getFullyAuthenticatedUser());
                }
                originalNodeId = checkAndGetCollectionRef(nodeRef.getId());
            } else {
                originalNodeId = nodeRef.getId();
            }
            downloadNodeInternal(nodeId, resp, mode, originalNodeId, version, nodeService, nodeRef, name);

        } catch (ErrorFilter.ErrorFilterException e) {
            // already carries its status (e.g. 403): do not wrap it into a 500
            throw e;
        } catch (Throwable t) {
            logger.error(t);
            throw new ErrorFilter.ErrorFilterException(t);
        }
    }

    private void downloadNodeInternal(String nodeId, HttpServletResponse resp, Mode mode,
                                      String originalNodeId,
                                      String version, NodeService nodeService,
                                      NodeRef nodeRef, String name) throws Throwable {
        OutputStream bufferOut = resp.getOutputStream();
        InputStream is = null;
        Long length = null;
		String mimeType=null;
        try {
            if (originalNodeId != null) {
                String finalVersion = version;
                is = AuthenticationUtil.runAsSystem(() -> {
                    try {
                        return nodeService.getContent(
                                StoreRef.PROTOCOL_WORKSPACE,
                                StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
                                originalNodeId,
                                finalVersion,
                                ContentModel.PROP_CONTENT.toString());
                    } catch (Throwable ignored) {
                    }
                    return null;
                });

                length = AuthenticationUtil.runAsSystem(() -> {
                    try {
                        return nodeService.getContentLength(
                                StoreRef.PROTOCOL_WORKSPACE,
                                StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
                                originalNodeId,
                                finalVersion,
                                ContentModel.PROP_CONTENT.toString());
                    } catch (Throwable ignored) {
                    }
                    return null;
                });

				mimeType = AuthenticationUtil.runAsSystem(() -> {
					try{
						ContentReader contentReader = nodeService.getContentReader(StoreRef.PROTOCOL_WORKSPACE,
								StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
								originalNodeId,
								finalVersion,
								ContentModel.PROP_CONTENT.toString());
						if(contentReader != null) {
							return contentReader.getMimetype();
						}
					} catch (Throwable ignored) {
					}
					return null;
				});
            } else {

                is = nodeService.getContent(
                        StoreRef.PROTOCOL_WORKSPACE,
                        StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
                        nodeRef.getId(),
                        version,
                        ContentModel.PROP_CONTENT.toString());
                length = nodeService.getContentLength(
                        StoreRef.PROTOCOL_WORKSPACE,
                        StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
                        nodeRef.getId(),
                        version,
                        ContentModel.PROP_CONTENT.toString());
				ContentReader contentReader = nodeService.getContentReader(StoreRef.PROTOCOL_WORKSPACE,
						StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
						nodeRef.getId(),
						version,
						ContentModel.PROP_CONTENT.toString());
				if(contentReader != null) {
					mimeType = contentReader.getMimetype();
				}
            }
        } catch (Throwable ignored) {

        }
        if (is == null || is.available() == 0) {
            String externalLocation = getExternalLocation(nodeService, nodeRef);
            if (externalLocation != null) {
                if (mode.equals(Mode.passthrough)) {
                    Throwable throwable = handleStreamFromLocation(externalLocation, new org.edu_sharing.repository.server.tools.http.HttpQueryTool.Callback<Throwable>() {
                        @Override
                        public void handle(InputStream is) {
                            try {
                                setHeaders(resp, name, null);
                                //resp.setHeader("Content-Length",""+is.available());
                                StreamUtils.copy(is, bufferOut);
                            } catch (Throwable e) {
                                this.setResult(e);
                            }
                        }
                    });
                    if (throwable != null) {
                        throw throwable;
                    }
                    return;
                } else if (mode.equals(Mode.redirect)) {
                    resp.sendRedirect(externalLocation);
                    return;
                }
            }
            // no local content and no external location -> return an empty (0 byte) file with valid headers
            if (mimeType == null) {
                mimeType = nodeService.getProperty(nodeRef.getStoreRef().getProtocol(), nodeRef.getStoreRef().getIdentifier(), nodeRef.getId(), CCConstants.LOM_PROP_TECHNICAL_FORMAT);
            }
            setHeaders(resp, name, mimeType);
            resp.setHeader("Content-Length", "0");
            return;
        }
		setHeaders(resp, name,mimeType);
        if (length != null) {
            resp.setHeader("Content-Length", Long.toString(length));
        }
        StreamUtils.copy(is, bufferOut);
    }

    /**
     * fetches the stream from the given (external) location
     */
    private Throwable handleStreamFromLocation(String location, org.edu_sharing.repository.server.tools.http.HttpQueryTool.Callback<Throwable> callback) {
        new org.edu_sharing.repository.server.tools.http.HttpQueryTool().queryStream(location, callback);
        return callback.getResult();
    }

    /**
     * returns the technical location (cclom:location) of the node, but only if it points to an external, resolvable url.
     * Every locally created io gets a "ccrep://&lt;appId&gt;/&lt;nodeId&gt;" self reference assigned by
     * {@code NodeCustomizationPolicies}, which must never be used as a redirect target or download source.
     *
     * @return the external location or null if there is none
     */
    private static String getExternalLocation(NodeService nodeService, NodeRef nodeRef) {
        String location = nodeService.getProperty(nodeRef.getStoreRef().getProtocol(), nodeRef.getStoreRef().getIdentifier(), nodeRef.getId(), CCConstants.LOM_PROP_TECHNICAL_LOCATION);
        if (StringUtils.isBlank(location) || location.startsWith(CCConstants.CCREP_PROTOCOL)) {
            return null;
        }
        return location;
    }

    private String checkAndGetCollectionRef(String nodeId) throws InsufficientPermissionException {
        NodeRef ref = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
        if (NodeServiceHelper.hasAspect(ref, CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE)) {
            NodeServiceHelper.validatePermissionRestrictedAccess(ref, CCConstants.PERMISSION_READ_ALL, CCConstants.PERMISSION_DOWNLOAD_CONTENT);
            return NodeServiceHelper.getProperty(ref, CCConstants.CCM_PROP_IO_ORIGINAL);
        } else {
            permissionChecking.checkNodePermissions(nodeId, new String[]{CCConstants.PERMISSION_READ_ALL, CCConstants.PERMISSION_DOWNLOAD_CONTENT});
        }
        return null;
    }

    public void downloadZip(HttpServletRequest req, HttpServletResponse resp, String[] nodeIds, String parentNodeId, String token, String password, String zipName) throws Exception {
        if (zipName == null || zipName.isEmpty())
            zipName = "Download.zip";

        if (nodeIds == null || nodeIds.length == 0) {
            String message = "missing nodeIds";
            resp.sendError(HttpServletResponse.SC_PRECONDITION_FAILED, message);
            return;
        }

        Share share = null;
        GlobalShareService globalShareService = ApplicationContextFactory.getApplicationContext().getBean(GlobalShareService.class);
        if (parentNodeId != null && token != null) {
            try {
                share = globalShareService.getShare(parentNodeId, token);
                if (share == null)
                    throw new Exception();
                if (!share.isDownloadAllowed()) {
                    throw new Exception("the share does not allow downloads");
                }
                if (share.getPassword() != null && (!share.getPassword().equals(GlobalShareServiceImpl.encryptPassword(password)))) {
                    throw new Exception();
                }
                if (share.getExpiryDate() != GlobalShareService.EXPIRY_DATE_UNLIMITED) {
                    if (new Date(System.currentTimeMillis()).after(new Date(share.getExpiryDate()))) {
                        resp.sendRedirect(URLTool.getNgMessageUrl("share_expired"));
                        return;
                    }
                }
            } catch (Throwable t) {
                t.printStackTrace();
                resp.sendRedirect(URLTool.getNgMessageUrl("invalid_share"));
                return;
            }
            for (String node : nodeIds) {
                if (!globalShareService.isNodeAccessibleViaShare(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, parentNodeId), node)) {
                    resp.sendRedirect(URLTool.getErrorPageUrl(req, "" + HttpServletResponse.SC_FORBIDDEN));
                    return;
                }

            }
        }


		/*
		if(appId == null || appId.trim().equals("")){
			String message = "missing appId";
			logger.error(message);
			resp.sendError(HttpServletResponse.SC_PRECONDITION_FAILED,message);
			return;
		}
		*/


        NodeService nodeService = NodeServiceFactory.getInstance().getLocalService();

		setHeaders(resp, zipName,"application/zip");
		ZipOutputStream zos = new ZipOutputStream(resp.getOutputStream());
        zos.setMethod(ZipOutputStream.DEFLATED);

        List<String> errors = new ArrayList<>();
        List<String> filenames = new ArrayList<>();


        try {
            AuthenticationUtil.RunAsWork<Boolean> runAll = () -> {
                for (String nodeId : nodeIds) {
                    try {
                        /**
                         * Collection change nodeRef to original
                         */
                        boolean isCollectionRef = false;
                        String originalNodeId = checkAndGetCollectionRef(nodeId);
                        TrackingTool.trackActivityOnNode(nodeId, null, ActivityOnNodeEventType.DOWNLOAD_MATERIAL);
                        if (originalNodeId != null) {
                            nodeId = originalNodeId;
                            isCollectionRef = true;
                        }
                        String finalNodeId = nodeId;

                        AuthenticationUtil.RunAsWork work = () -> {
                            addNodeToZip(resp, finalNodeId, zos, nodeService, errors, filenames);
                            return null;
                        };
                        if (isCollectionRef)
                            AuthenticationUtil.runAsSystem(work);
                        else
                            work.doWork();
                    } catch (InsufficientPermissionException e) {
                        logger.debug(e);
                        String filename = nodeService.getProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), nodeId, CCConstants.CM_NAME);
                        errors.add(filename + ": " + I18nServer.getTranslationDefaultResourcebundle("downloadServlet.downloadNotAllowed"));
                    } catch (Throwable t) {
                        logger.warn(t.getMessage(), t);
                        throw t;
                    }
                }
                if (errors.size() > 0) {
                    ZipEntry entry = new ZipEntry("Info.txt");
                    zos.putNextEntry(entry);
                    zos.write(StringUtils.join(errors, "\r\n").getBytes());
                }
                zos.close();
                return true;
            };
            boolean result;
            if (share != null) {
                result = AuthenticationUtil.runAsSystem(runAll);
            } else {
                result = runAll.doWork();
            }
		}
		catch(Throwable t){
            t.printStackTrace();
            throw t;
        }
    }

    private static void addNodeToZip(HttpServletResponse resp,
                                     String finalNodeId,
                                     ZipOutputStream zos, NodeService nodeService, List<String> errors, List<String> filenames) throws IOException, InsufficientPermissionException {
        try {
            addMetadataFile(finalNodeId, zos);
        } catch (Throwable t) {
            logger.warn("Could not export metadata for node " + finalNodeId, t);
        }
        String filename = nodeService.getProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), finalNodeId, CCConstants.CM_NAME);
        String wwwurl = nodeService.getProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), finalNodeId, CCConstants.CCM_PROP_IO_WWWURL);
        if (wwwurl != null) {
            errors.add(filename + ": " + I18nServer.getTranslationDefaultResourcebundle("downloadServlet.isLink") + "(" + wwwurl + ")");
            return;
        }
        InputStream reader = null;
        try {
            reader = nodeService.getContent(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), finalNodeId, null, ContentModel.PROP_CONTENT.toString());
        } catch (Throwable t) {
        }
        if (reader == null) {
            errors.add(filename + ": " + I18nServer.getTranslationDefaultResourcebundle("downloadServlet.noContent"));
            return;
        }
        if (!NodeServiceHelper.downloadAllowed(finalNodeId)) {
            errors.add(filename + ": " + I18nServer.getTranslationDefaultResourcebundle("downloadServlet.downloadNotAllowed"));
            return;
        }
        resp.setContentType("application/zip");

        DataInputStream in = new DataInputStream(reader);
        if (filenames.contains(filename)) {
            String[] splitted = filename.split("\\.");
            splitted[Math.max(0, splitted.length - 2)] += " - " + finalNodeId;
            filename = StringUtils.join(splitted, ".");
        }
        filenames.add(filename);
        ZipEntry entry = new ZipEntry(filename);
        zos.putNextEntry(entry);
        byte[] buffer = new byte[1024];
        while (true) {
            int l = in.read(buffer);
            if (l <= 0)
                break;
            zos.write(buffer, 0, l);
        }
        in.close();
    }

    private static void addMetadataFile(String nodeId, ZipOutputStream zos) throws Throwable {
        NodeRef nodeRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
        String filename = NodeServiceHelper.getProperty(nodeRef, CCConstants.CM_NAME);
        filename += ".txt";
        MetadataTemplateRenderer render = getMetadataRenderer(nodeRef);
        ZipEntry entry = new ZipEntry("metadata/" + filename);
        zos.putNextEntry(entry);
        zos.write(render.render("io_text").getBytes());
    }

    private static MetadataTemplateRenderer getMetadataRenderer(NodeRef nodeRef) throws Throwable {
        // inherit the props so childobjects will get all properties
        // only local nodes are supported right now
        NodeDao nodeDao = NodeDao.getNode(RepositoryDao.getHomeRepository(), nodeRef.getId());
        Map<String, Object> props = nodeDao.getInheritedPropertiesFromParent();
        MetadataTemplateRenderer render = new MetadataTemplateRenderer(
                MetadataHelper.getMetadataset(nodeRef),
                nodeRef
                , AuthenticationUtil.getFullyAuthenticatedUser(),
                nodeDao.getNativeType(),
                nodeDao.getAspectsNative(),
                props
        );
        render.setRenderingMode(MetadataTemplateRenderer.RenderingMode.TEXT);
        return render;
    }

	private static void outputData(HttpServletResponse resp, String filename, ByteArrayOutputStream bufferOut, String mimeType) throws IOException {
		setHeaders(resp, filename, mimeType);
        resp.setHeader("Content-Length", "" + bufferOut.size());
        resp.getOutputStream().write(bufferOut.toByteArray());
    }

	private static void outputData(HttpServletResponse resp, String filename, File file, String mimeType) throws IOException {
		setHeaders(resp, filename,mimeType);
        resp.setHeader("Content-Length", "" + file.length());
        IOUtils.copy(new FileInputStream(file), resp.getOutputStream());
    }


	private static void setHeaders(HttpServletResponse resp, String filename, String mimeType) throws IOException {
		mimeType = (mimeType == null) ? "application/octet-stream" : mimeType;
		resp.setHeader("Content-type",mimeType);
        resp.setHeader("Content-Transfer-Encoding", "binary");
        resp.setHeader("Content-Disposition", "attachment; filename=\"" + cleanName(filename) + "\"");
    }

    public static String cleanName(String name) {
        return name.replaceAll("[^a-zA-Z0-9-_\\.äöüßÄÖÜ]", "_");
    }

    /**
     * The mode, only relevant if content is not stored localy but using the TECHNICAL_LOCATION
     * Default is redirect
     */
    enum Mode {
        redirect, // redirect the request to the TECHNICAL_LOCATION
        passthrough, // Fetch the stream from the TECHNICAL_LOCATION, and pass it to the client (like a proxy)

    }
}
