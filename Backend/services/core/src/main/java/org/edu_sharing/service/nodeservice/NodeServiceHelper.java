package org.edu_sharing.service.nodeservice;

import org.alfresco.model.ContentModel;
import org.alfresco.repo.model.Repository;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.service.ServiceRegistry;
import org.alfresco.service.cmr.repository.ChildAssociationRef;
import org.alfresco.service.cmr.repository.NodeRef;
import org.alfresco.service.cmr.repository.StoreRef;
import org.alfresco.service.namespace.QName;
import org.apache.commons.lang.StringUtils;
import org.apache.log4j.Logger;
import org.edu_sharing.alfresco.tools.EduSharingNodeHelper;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.metadataset.v2.tools.MetadataHelper;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.client.tools.I18nAngular;
import org.edu_sharing.repository.client.tools.metadata.ValueTool;
import org.edu_sharing.repository.server.MCAlfrescoAPIClient;
import org.edu_sharing.repository.server.SearchResultNodeRef;
import org.edu_sharing.repository.server.tools.NameSpaceTool;
import org.edu_sharing.repository.server.tools.NodeTool;
import org.edu_sharing.service.mime.MimeTypesV2;
import org.edu_sharing.service.nodeservice.model.GetPreviewResult;
import org.edu_sharing.service.permission.PermissionException;
import org.edu_sharing.service.permission.PermissionServiceFactory;
import org.edu_sharing.service.permission.PermissionServiceHelper;
import org.edu_sharing.alfresco.RestrictedAccessException;
import org.edu_sharing.service.search.SearchService;
import org.edu_sharing.service.search.SearchServiceElastic;
import org.edu_sharing.service.search.SearchServiceFactory;
import org.edu_sharing.service.search.model.SortDefinition;
import org.springframework.context.ApplicationContext;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.Serializable;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

public class NodeServiceHelper {
	private static final String SEPARATOR = "/";
	private static final Lock lock = new ReentrantLock();
	private static final Map<String, String> cache = new HashMap<>();
	private static Logger logger=Logger.getLogger(NodeServiceHelper.class);

	/**
	 * Clean the CM_NAME property so it does not cause an org.alfresco.repo.node.integrity.IntegrityException
	 * @param cmNameReadableName
	 * @return
	 */
	public static String cleanupCmName(String cmNameReadableName){
		return EduSharingNodeHelper.cleanupCmName(cmNameReadableName);
	}

	/**
	 * enable or disable the create version for the node
	 * Note:Only works for local nodes!
	 */
	public static void setCreateVersion(String nodeId, boolean create) {
		new MCAlfrescoAPIClient().setProperty(nodeId, CCConstants.CCM_PROP_IO_CREATE_VERSION, create);
	}
	public static <T> Map<String, T> transformLongToShortProperties(Map<String, T> properties) {
		Map<String, T> result = new HashMap<>();
		for(Map.Entry<String, T> prop: properties.entrySet()){
			if(CCConstants.getValidLocalName(prop.getKey()) != null) {
				result.put(CCConstants.getValidLocalName(prop.getKey()), prop.getValue());
			}
		}
		return result;
	}
	public static Map<String, String[]> transformShortToLongProperties(Map<String, String[]> properties) {

		/**
		 * shortNames to long names
		 */
		Map<String,String[]>  propsLongKeys = new NameSpaceTool<String[]>()
				.transformKeysToLongQname(properties);

		Map<String, String[]> result = new HashMap<>();

		for (Map.Entry<String,String[]> property : propsLongKeys.entrySet()) {
			if(result.containsKey(property.getKey())) continue;

			result.put(property.getKey(), property.getValue());
		}

		return result;
	}

	public static List<Map<String,Object>> getSubobjects(NodeService service, String nodeId) throws Throwable {
		List<Map<String,Object>> result = new ArrayList<>();
		List<String> filter=new ArrayList<>();
		filter.add("files");
		SortDefinition sort=new SortDefinition();
		sort.addSortDefinitionEntry(new SortDefinition.SortDefinitionEntry(CCConstants.getValidLocalName(CCConstants.CCM_PROP_CHILDOBJECT_ORDER),true));
		sort.addSortDefinitionEntry(new SortDefinition.SortDefinitionEntry(CCConstants.getValidLocalName(CCConstants.CM_NAME),true));
		List<ChildAssociationRef> childs=service.getChildrenChildAssociationRefAssoc(nodeId,null,filter,sort);
		for(ChildAssociationRef child : childs) {
			NodeRef ref = child.getChildRef();
			Map<String, Object> props = service.getProperties(ref.getStoreRef().getProtocol(),ref.getStoreRef().getIdentifier(),ref.getId());
			result.add(props);
		}
		return result;
	}

    public static boolean isChildOf(NodeService nodeService,String childId, String parentId) {
		for(ChildAssociationRef ref : nodeService.getChildrenChildAssociationRef(parentId)){
			if(ref.getChildRef().getId().equals(childId))
				return true;
		}
		return false;
    }

	/**
	 * return the property from a local stored node via a node ref (shortcut)
	 * @param nodeRef
	 * @param key
	 * @return
	 */
    public static String getProperty(NodeRef nodeRef,String key){
		return NodeServiceFactory.getInstance().getLocalService().getProperty(nodeRef.getStoreRef().getProtocol(),nodeRef.getStoreRef().getIdentifier(),nodeRef.getId(),key);
	}
	public static void setProperty(NodeRef nodeRef, String key, Serializable value, boolean skipDefinitionChecks){
		NodeServiceFactory.getInstance().getLocalService().setProperty(nodeRef.getStoreRef().getProtocol(),nodeRef.getStoreRef().getIdentifier(),nodeRef.getId(),key,value, skipDefinitionChecks);
	}
	public static void addAspect(NodeRef nodeRef,String aspect){
		NodeServiceFactory.getInstance().getLocalService().addAspect(nodeRef.getId(),aspect);
	}
	public static void removeAspect(NodeRef nodeRef,String aspect){
		NodeServiceFactory.getInstance().getLocalService().removeAspect(nodeRef.getId(),aspect);
	}
	public static void removeProperty(NodeRef nodeRef,String key){
		NodeServiceFactory.getInstance().getLocalService().removeProperty(nodeRef.getStoreRef().getProtocol(),nodeRef.getStoreRef().getIdentifier(),nodeRef.getId(),key);
	}

	public static void removeNode(NodeRef nodeRef,boolean recycle){
		NodeServiceFactory.getInstance().getLocalService().removeNode(nodeRef.getId(), null, recycle);
	}

	/**
	 * returns true if the value is not empty
	 * This will not only return false for null values, but also for empty strings and lists with only empty string
	 */
	public static boolean hasPropertyValue(NodeRef nodeRef, String key) {
		Serializable property = getPropertyNative(nodeRef, key);
		if(property == null) {
			return false;
		}
		if(property instanceof String) {
			return !((String) property).trim().isEmpty();
		} else if(property instanceof Collection) {
			if(((Collection<?>) property).isEmpty()) {
				return false;
			}
			if(((Collection<?>) property).iterator().next() instanceof String) {
				return ((Collection<?>) property).stream().map((p) -> (String) p).filter(Objects::nonNull).map(String::trim).noneMatch(String::isEmpty);
			} else {
				// don't know what to do, we assume it has a value if it is NOT a null value
				return ((Collection<?>) property).stream().anyMatch(Objects::nonNull);
			}
		} else {
			return true;
		}
	}

	/**
	 * gets the native property
	 * if a special runtime property (e.g. _DISPLAYNAME) is requested, it will also resolve it
	 * WARNING: this method is not optimized for performance!
	 */
	public static Serializable getPropertyNativeWithMapping(NodeRef nodeRef, String key) throws Throwable {
		if(key.endsWith(CCConstants.DISPLAYNAME_SUFFIX)) {
			Map<String, Object> props = getProperties(nodeRef);
			MetadataHelper.addVirtualDisplaynameProperties(
					MetadataHelper.getMetadataset(nodeRef),
					props
			);
			return (Serializable) props.get(key);
		}
		return getPropertyNative(nodeRef, key);
	}
		public static Serializable getPropertyNative(NodeRef nodeRef, String key){
		ApplicationContext applicationContext = AlfAppContextGate.getApplicationContext();
		ServiceRegistry serviceRegistry = (ServiceRegistry) applicationContext.getBean(ServiceRegistry.SERVICE_REGISTRY);
		return serviceRegistry.getNodeService().getProperty(nodeRef,QName.createQName(key));
	}

	/**
	 * returns the requested property
	 * if the given ref is a elastic ref, it will be directly returned
	 * otherwise, getPropertyNative will be called
	 * @param nodeRef
	 * @param key
	 * @return
	 */
	public static Serializable getPropertyFromNodeRef(org.edu_sharing.service.model.NodeRef nodeRef, String key){
		if(org.edu_sharing.service.model.NodeRef.Origin.Elasticsearch.equals(nodeRef.getOrigin())) {
			return (Serializable) nodeRef.getProperties().get(key);
		} else {
			return getPropertyNative(nodeRef.asAlfrescoNodeRef(), key);
		}
	}
	public static String getType(NodeRef nodeRef){
		return NodeServiceFactory.getInstance().getLocalService().getType(nodeRef.getStoreRef().getProtocol(),nodeRef.getStoreRef().getIdentifier(),nodeRef.getId());
	}
	public static NodeRef getPrimaryParent(NodeRef nodeRef){
		return new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE,
				NodeServiceFactory.getInstance().getLocalService().getPrimaryParent(nodeRef.getStoreRef().getProtocol(),nodeRef.getStoreRef().getIdentifier(),nodeRef.getId())
		);
	}
	public static List<ChildAssociationRef> getChildrenChildAssociationRefType(NodeRef nodeRef, String type){
    	return NodeServiceFactory.getInstance().getLocalService().getChildrenChildAssociationRefType(nodeRef.getId(), type);
	}
	public static String[] getAspects(NodeRef nodeRef){
		return NodeServiceFactory.getInstance().getLocalService().getAspects(nodeRef.getStoreRef().getProtocol(),nodeRef.getStoreRef().getIdentifier(),nodeRef.getId());
	}
	public static boolean hasAspect(NodeRef nodeRef,String aspect){
		return NodeServiceFactory.getInstance().getLocalService().hasAspect(nodeRef.getStoreRef().getProtocol(),nodeRef.getStoreRef().getIdentifier(),nodeRef.getId(),aspect);
	}
    public static Map<String, Object> getProperties(NodeRef nodeRef) throws Throwable {
        return NodeServiceFactory.getInstance().getLocalService().getProperties(nodeRef.getStoreRef().getProtocol(),nodeRef.getStoreRef().getIdentifier(),nodeRef.getId());
    }
	public static Map<String, Object> getPropertiesVersion(NodeRef nodeRef, String version) throws Throwable {
    	if(version == null){
    		return getProperties(nodeRef);
		}
		Map<String, Map<String, Object>> versionHistory = NodeServiceFactory.getInstance().getLocalService().getVersionHistory(nodeRef.getId());

		if (versionHistory != null) {
			for (Map<String, Object> versionData : versionHistory.values()) {
				if(version.equals(versionData.get(CCConstants.CM_PROP_VERSIONABLELABEL))){
					return versionData;
				}
			}
		}
		throw new IllegalArgumentException("No version " + version +" found for node " + nodeRef);
	}

	/**
	 * return the native properties
	 * this means:
	 *  - no edu-sharing caches
	 *  - no post-processing for dates or valuespaces
	 *  - no type conversion, use raw alfresco types
	 * @return
	 */
	public static Map<QName, Serializable> getPropertiesNative(NodeRef nodeRef) throws Throwable {
		ApplicationContext applicationContext = AlfAppContextGate.getApplicationContext();
		ServiceRegistry serviceRegistry = (ServiceRegistry) applicationContext.getBean(ServiceRegistry.SERVICE_REGISTRY);
		return serviceRegistry.getNodeService().getProperties(nodeRef);
	}
	public static InputStream getContent(NodeRef nodeRef) throws Throwable {
		return NodeServiceFactory.getInstance().getLocalService().getContent(nodeRef.getStoreRef().getProtocol(),nodeRef.getStoreRef().getIdentifier(),nodeRef.getId(),null, ContentModel.PROP_CONTENT.toString());
	}

	public static void validatePermissionRestrictedAccess(NodeRef nodeRef, String... permissions) throws RestrictedAccessException {
		if(hasRestrictedAccess(nodeRef, permissions)){
			throw new RestrictedAccessException(nodeRef.getId());
		}
	}

	/**
	 * the id of the remote repository the node is a placeholder for (ccm:remoterepository),
	 * access to its content requires the toolpermission TOOLPERMISSION_REPOSITORY_&lt;id&gt;
	 *
	 * @return null if the node is no remote object
	 */
	public static String getRemoteRepositoryId(NodeRef nodeRef) {
		return AuthenticationUtil.runAsSystem(() -> {
			ServiceRegistry serviceRegistry = (ServiceRegistry) AlfAppContextGate.getApplicationContext().getBean(ServiceRegistry.SERVICE_REGISTRY);
			if (!serviceRegistry.getNodeService().hasAspect(nodeRef, QName.createQName(CCConstants.CCM_ASPECT_REMOTEREPOSITORY))) {
				return null;
			}
			return (String) serviceRegistry.getNodeService().getProperty(nodeRef, QName.createQName(CCConstants.CCM_PROP_REMOTEOBJECT_REPOSITORYID));
		});
	}

	/**
	 * the id of the remote repository a collection reference points to (the reference carries the ccm:remoterepository
	 * aspect of its original, older references are resolved via their original)
	 *
	 * @return null if the node is no collection reference of a remote object
	 */
	public static String getCollectionReferenceRemoteRepositoryId(NodeRef nodeRef) {
		return AuthenticationUtil.runAsSystem(() -> {
			org.alfresco.service.cmr.repository.NodeService nodeService = ((ServiceRegistry) AlfAppContextGate.getApplicationContext().getBean(ServiceRegistry.SERVICE_REGISTRY)).getNodeService();
			if (!nodeService.exists(nodeRef) || !nodeService.hasAspect(nodeRef, QName.createQName(CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE))) {
				return null;
			}
			String remoteId = getRemoteRepositoryId(nodeRef);
			if (remoteId != null) {
				return remoteId;
			}
			String originalNodeId = (String) nodeService.getProperty(nodeRef, QName.createQName(CCConstants.CCM_PROP_IO_ORIGINAL));
			if (originalNodeId == null) {
				return null;
			}
			NodeRef original = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, originalNodeId);
			return nodeService.exists(original) ? getRemoteRepositoryId(original) : null;
		});
	}

	/**
	 * the node which holds the ccm:restricted_access state and the relevant acl:
	 * the original for collection references, otherwise the node itself
	 */
	public static NodeRef getRestrictedAccessSource(NodeRef nodeRef) {
		return AuthenticationUtil.runAsSystem(() -> {
			if (NodeServiceHelper.hasAspect(nodeRef, CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE)) {
				String originalNodeId = NodeServiceHelper.getProperty(nodeRef, CCConstants.CCM_PROP_IO_ORIGINAL);
				if (originalNodeId != null) {
					return new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, originalNodeId);
				}
			}
			return nodeRef;
		});
	}

	/**
	 * the permissions which are still granted via an indirect access (e.g. a usage) on a node with ccm:restricted_access,
	 * derived from ccm:restricted_access_permissions (same as for collections, see {@link PermissionServiceHelper#getEffectivePermissions})
	 *
	 * @return null if the node (for collection references: its original) has no restricted access
	 */
	public static Set<String> getRestrictedAccessGrantedPermissions(NodeRef nodeRef) {
		NodeRef source = getRestrictedAccessSource(nodeRef);
		return AuthenticationUtil.runAsSystem(() -> {
			Boolean restricted = (Boolean) NodeServiceHelper.getPropertyNative(source, CCConstants.CCM_PROP_RESTRICTED_ACCESS);
			if (restricted == null || !restricted) {
				return null;
			}
			List<?> restrictedPermissions = (List<?>) NodeServiceHelper.getPropertyNative(source, CCConstants.CCM_PROP_RESTRICTED_ACCESS_PERMISSIONS);
			if (restrictedPermissions == null) {
				return Collections.emptySet();
			}
			return restrictedPermissions.stream()
					.map(String::valueOf)
					.map(PermissionServiceHelper::getAllIncludingPermissions)
					.flatMap(Collection::stream)
					.collect(Collectors.toSet());
		});
	}

	public static boolean hasRestrictedAccess(NodeRef nodeRef, String... permissions) {
		// a remote object without the toolpermission of its repository is handled like ccm:restricted_access
		// without any ccm:restricted_access_permissions: only the metadata
		if (Arrays.stream(permissions).anyMatch(NodeServiceInterceptor::isRemoteRepositoryRestrictedPermission)
				&& NodeServiceInterceptor.isRemoteRepositoryRestricted(nodeRef.getId())) {
			return true;
		}
		if(NodeServiceHelper.hasAspect(nodeRef,CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE)) {
			String originalNodeId = NodeServiceHelper.getProperty(nodeRef, CCConstants.CCM_PROP_IO_ORIGINAL);
			Boolean restricted = (Boolean) AuthenticationUtil.runAsSystem(() -> NodeServiceHelper.getPropertyNative(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, originalNodeId), CCConstants.CCM_PROP_RESTRICTED_ACCESS));
			if (restricted != null && restricted && !Arrays.stream(permissions).allMatch((permission) -> PermissionServiceHelper.hasPermission(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, originalNodeId), permission))) {
				List<?> restrictedPermissions = (List<?>) AuthenticationUtil.runAsSystem(() -> NodeServiceHelper.getPropertyNative(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, originalNodeId), CCConstants.CCM_PROP_RESTRICTED_ACCESS_PERMISSIONS));
				if(restrictedPermissions != null) {
					/*for (String permission : permissions) {
						PermissionReference pr = permissionModel.getPermissionReference(null, permissions);
						Set<PermissionReference> granteePermissions = permissionModel.getGranteePermissions(pr);
					}*/
					/*
					 * map the permissions to simplified values as stored in the CCM_PROP_RESTRICTED_ACCESS_PERMISSIONS
					 */
					Map<String, String> permissionsMapped = new HashMap<>() {{
                        put(CCConstants.PERMISSION_READ_PREVIEW, CCConstants.PERMISSION_READ_ALL);
                    }};
                    return !Arrays.stream(permissions)
                            .filter((permission) -> !PermissionServiceHelper.hasPermission(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, originalNodeId), permission))
                            .map(permission -> permissionsMapped.getOrDefault(permission, permission))
                            .allMatch(restrictedPermissions::contains);
                }
			}
		}
		return false;
	}

	public static void writeContent(NodeRef nodeRef,InputStream content,String mimetype) throws Throwable {
		NodeServiceFactory.getInstance().getLocalService().writeContent(
				nodeRef.getStoreRef(),
				nodeRef.getId(),
				content,
				mimetype,
				null,
				ContentModel.PROP_CONTENT.toString()
		);
	}

	/**
	 * write the given text as text/plain content to node
	 * @param nodeRef
	 * @param content
	 * @throws Throwable
	 */
	public static void writeContentText(NodeRef nodeRef,String content) throws Throwable {
		NodeServiceFactory.getInstance().getLocalService().writeContent(
				nodeRef.getStoreRef(),
				nodeRef.getId(),
				new ByteArrayInputStream(content.getBytes()),
				"text/plain",
				null,
				ContentModel.PROP_CONTENT.toString()
		);
	}
    /**
     * Get all properties automatically splitted by multivalue
     * Each property is always returned as an array
     * @return
     * @throws Throwable
     */
    public static Map<String, String[]> getPropertiesMultivalue(Map<String, ?> properties) {
        Map<String, String[]> propertiesMultivalue = new HashMap<>();
        if(properties!=null) {
			properties.forEach((key, value) -> {
				String[] result = value==null ? null : ValueTool.getMultivalue(value.toString());
				if(value instanceof Collection) {
					if(((Collection) value).size() > 0 && ((Collection) value).iterator().next() instanceof String) {
						result = (String[]) ((Collection) value).toArray(new String[0]);
					}
				}
				propertiesMultivalue.put(key, result);
			});
			return propertiesMultivalue;
		}
        return null;
    }
	/**
	 * Get all properties automatically concated from multivalue to singlevalue
	 * Each property is always returned as an array
	 * @return
	 * @throws Throwable
	 */
	public static Map<String, Object> getPropertiesSinglevalue(Map<String, String[]> properties) {
		Map<String, Object> propertiesMultivalue = new HashMap<>();
		if(properties!=null) {
			properties.forEach((key, value) -> convertMutlivaluePropToGeneric(value, propertiesMultivalue, key));
			return propertiesMultivalue;
		}
		return null;
	}
    public static boolean downloadAllowed(String nodeId){
		NodeRef ref=new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE,nodeId);
		return new MCAlfrescoAPIClient().downloadAllowed(
				nodeId,
				getProperty(ref,CCConstants.CCM_PROP_IO_COMMONLICENSE_KEY),
				getProperty(ref,CCConstants.CCM_PROP_EDITOR_TYPE)
		);
	}

	public static String renameNode(String oldName,int number){
		String[] split=oldName.split("\\.");
		int i=split.length-2;
		i=Math.max(0, i);
		split[i]+=" - "+number;
		return String.join(".",split);
	}

	/**
	 * Find all nodes that are having the properties set in the properties match
	 * @param parent The start folder
	 * @param types The node type to filter
	 * @param properties The properties that must match
	 * @return
	 */
	public static List<NodeRef> findNodeByPropertiesRecursive(NodeRef parent, List<String> types, Map<String, Object> properties){
		NodeService nodeService = NodeServiceFactory.getInstance().getLocalService();
		List<NodeRef> list = nodeService.getChildrenRecursive(parent.getStoreRef(), parent.getId(), types, RecurseMode.Folders);
		return list.stream().filter((ref) ->
				properties.entrySet().stream().allMatch((e) ->
						Objects.equals(NodeServiceHelper.getProperty(ref, e.getKey()),e.getValue()))
		).collect(Collectors.toList());
	}

	public static GetPreviewResult getPreview(NodeRef ref) {
		return NodeServiceFactory.getInstance().getLocalService().getPreview(ref.getStoreRef().getProtocol(),ref.getStoreRef().getIdentifier(),ref.getId(), null, null);
	}
	public static GetPreviewResult getPreview(NodeRef ref, Map<String, Object> nodeProps) {
		return NodeServiceFactory.getInstance().getLocalService().getPreview(ref.getStoreRef().getProtocol(),ref.getStoreRef().getIdentifier(),ref.getId(), nodeProps, null);
	}
	public static GetPreviewResult getPreview(org.edu_sharing.service.model.NodeRef ref) {
		return NodeServiceFactory.getInstance().getService(ref.getRepositoryId()).getPreview(ref.getStoreProtocol(),ref.getStoreId(),ref.getNodeId(), null, null);
	}
	public static NodeRef getCompanyHome() {
		ApplicationContext applicationContext = AlfAppContextGate.getApplicationContext();
		Repository repositoryHelper = (Repository) applicationContext.getBean("repositoryHelper");
		return repositoryHelper.getCompanyHome();
	}
	public static NodeRef getNodeInCompanyNode(String name){
		return getNodeByName(getCompanyHome(), CCConstants.CCM_TYPE_MAP, name);
	}
	public static NodeRef getNodeByName(NodeRef parent, String type, String name){
		return NodeServiceFactory.getInstance().getLocalService().getChild(parent.getStoreRef(), parent.getId(), type, CCConstants.CM_NAME, name);
	}
	public static void blockImport(NodeRef node) throws Exception {
		setProperty(node, CCConstants.CCM_PROP_IO_IMPORT_BLOCKED, true, false);
		PermissionServiceFactory.getInstance().getLocalService().setPermissions(node.getId(), new ArrayList<>(), false);
	}


	public static String getContainerId(String rootId, String pattern) {
		if(StringUtils.isBlank(pattern)) {
			return rootId;
		}
		String result = null;
		try{
			MCAlfrescoAPIClient client = new MCAlfrescoAPIClient();
			// request node


			String[] patterns = pattern.split(SEPARATOR);

			DateFormat[] formatter = new DateFormat[patterns.length];
			for (int i = 0, c = patterns.length; i<c; ++i) {
				formatter[i] = new SimpleDateFormat(patterns[i]);
			}

			String[] items = new String[formatter.length];
			StringBuilder path = new StringBuilder();

			Date date = new Date();

			for (int i = 0, c = formatter.length; i < c; ++i) {
				items[i] = formatter[i].format(date);

				if (i > 0) {
					path.append(SEPARATOR);
				}
				path.append(items[i]);
			}

			try{
				lock.lock();
				String key = path.toString();
				result = cache.get(rootId + "_" + key);
				//if a transaction fails and will be rollbacked an id for a node remains in cache that does not longer exists
				if(result != null && !client.exists(result)){
					cache.remove(result);
					result = null;
				}
				if(result == null){
					result = NodeTool.createOrGetNodeByName(rootId, items);
					cache.put(rootId + "_" + key, result);
				}
			} catch(Throwable e) {
				logger.error(e.getMessage(), e);
			} finally {
				lock.unlock();
			}

		}catch (Throwable e) {
			logger.error(e.getMessage(), e);
		}
		return result;
	}
	/**
	 * Find the path to a container based on a pattern
	 * @param rootPath
	 * @param pattern Splitted by "/" - a date like pattern, e.g. yyyy/MM/dd/HH/mm/ss/SS
	 * @return the node id of the target folder
	 */
	public static String getContainerIdByPath(String rootPath, String pattern){
		try {
			String rootId = getContainerRootPath(rootPath);
			return getContainerId(rootId, pattern);
		}catch(Throwable t){
			logger.error(t.getMessage(), t);
		}
		return null;
	}

	public static String getContainerRootPath(String rootPath) throws Throwable {

		SearchService localService = SearchServiceFactory.getInstance().getLocalService();
		SearchResultNodeRef searchResultNodeRef = localService.searchByDisplayPath(rootPath, SearchServiceElastic.WORKSPACE_INDEX);
		String rootId = null;
		if (searchResultNodeRef.getNodeCount() != 1) {
			if(searchResultNodeRef.getNodeCount() > 1) throw new IllegalArgumentException("The path must reference a unique node.");


			String startAt = getCompanyHome().getId();
			String collectionPath = rootPath;
			String pathCompanyHome = "app:company_home/";

			if(collectionPath.startsWith(pathCompanyHome)){
				collectionPath = collectionPath.replace(pathCompanyHome, "");
			}

			collectionPath = collectionPath.replaceAll("[a-zA-Z]*:", "");
			collectionPath = (collectionPath.startsWith("/"))? collectionPath.replaceFirst("/", "") : collectionPath;
			rootId = NodeTool.createOrGetNodeByName(startAt , collectionPath.split("/"));
		}else{
			rootId = searchResultNodeRef.getData().get(0).getNodeId();
		}
		return rootId;
	}

	/** fetches the properties from the original node
	 * if the node is a collection ref, the permissions will be handled accordingly
	 * @param nodeRef
	 * @return
	 */
	public static Map<String, Object> getPropertiesOriginal(NodeRef nodeRef) throws Throwable{
		if(NodeServiceHelper.hasAspect(nodeRef, CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE)){
			if(!PermissionServiceHelper.hasPermission(nodeRef, CCConstants.PERMISSION_READ)){
				throw new PermissionException(nodeRef.toString(), CCConstants.PERMISSION_READ);
			}
			// @TODO: Additional permissions check might later required for licensed content
			NodeRef original;
			Serializable originalProp = NodeServiceHelper.getPropertyNative(nodeRef, CCConstants.CCM_PROP_IO_ORIGINAL);
			if(originalProp instanceof String){
				original = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, (String) originalProp);
			} else {
				original = (NodeRef) originalProp;
			}
			return AuthenticationUtil.runAsSystem(() -> {
				try {
					return NodeServiceHelper.getProperties(original);
				} catch (Throwable throwable) {
					throw new RuntimeException(throwable);
				}
			});
		}
		return NodeServiceHelper.getProperties(nodeRef);
	}

	public static void convertMutlivaluePropToGeneric(String[] arr, Map<String, Object> target, String property) {
		if(arr != null){
			if(arr.length==0)
				target.put(property,null);
			else if(arr.length > 1)
				target.put(property,new ArrayList<>(Arrays.asList(arr)));
			else
				target.put(property, arr[0]);
		}
	}

	public static List<NodeRef> getParentPath(NodeRef target){
		List<NodeRef> path = new ArrayList<>();
		NodeRef currentNode = target;
		path.add(currentNode);
		while(currentNode != null){
			String parent=null;
			try {
				parent = NodeServiceFactory.getInstance().getLocalService().getPrimaryParent(currentNode.getId());
			}catch(Exception e){
			}
			if(parent != null){
				currentNode = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, parent);
				path.add(currentNode);
			} else {
				currentNode = null;
			}
		}
		Collections.reverse(path);
		return path;
	}

	public static void copyProperty(NodeRef sourceNode, NodeRef targetNode, String property) {
		NodeServiceHelper.setProperty(targetNode, property, NodeServiceHelper.getProperty(sourceNode, property), false);
	}

	public static boolean exists(NodeRef node) {
		return NodeServiceFactory.getInstance().getLocalService().exists(node.getStoreRef().getProtocol(), node.getStoreRef().getIdentifier(), node.getId());
	}

	/**
	 * add virtual properties
	 * @return
	 */
	public static Map<String, Object> addVirtualProperties(String type, List<String> aspects, Map<String, Object> properties) {
		properties.put(CCConstants.VIRT_PROP_TYPE, CCConstants.getValidLocalName(type));
		properties.put(CCConstants.VIRT_PROP_MEDIATYPE, I18nAngular.getTranslationAngular("common", "MEDIATYPE." + MimeTypesV2.getNodeType(new MimeTypesV2.NodeInfo(type,
				properties,
				aspects), MimeTypesV2.Type.Mediatype)
		));
		return properties;
	}

	public static void renameNode(NodeRef node, String newName) {
		NodeServiceHelper.setProperty(node, CCConstants.CM_NAME, newName, false);
	}
}
