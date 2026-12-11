package org.edu_sharing.service.nodeservice;

import com.typesafe.config.Config;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.alfresco.model.ContentModel;
import org.alfresco.repo.model.Repository;
import org.alfresco.repo.policy.BehaviourFilter;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.repo.security.permissions.AccessDeniedException;
import org.alfresco.repo.transaction.AlfrescoTransactionSupport;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.repo.version.EduVersion2ServiceImpl;
import org.alfresco.service.cmr.dictionary.DictionaryService;
import org.alfresco.service.cmr.dictionary.PropertyDefinition;
import org.alfresco.service.cmr.repository.*;
import org.alfresco.service.cmr.repository.NodeService;
import org.alfresco.service.cmr.security.AccessStatus;
import org.alfresco.service.cmr.security.OwnableService;
import org.alfresco.service.cmr.version.Version;
import org.alfresco.service.cmr.version.VersionDoesNotExistException;
import org.alfresco.service.cmr.version.VersionHistory;
import org.alfresco.service.cmr.version.VersionService;
import org.alfresco.service.namespace.NamespaceService;
import org.alfresco.service.namespace.QName;
import org.alfresco.service.namespace.QNamePattern;
import org.alfresco.service.namespace.RegexQNamePattern;
import org.apache.commons.lang.ArrayUtils;
import org.apache.commons.lang.NotImplementedException;
import org.apache.commons.lang3.StringUtils;
import org.edu_sharing.alfresco.authentication.HttpContext;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.alfresco.policy.NodeCustomizationPolicies;
import org.edu_sharing.alfresco.policy.OnCopyIOPolicy;
import org.edu_sharing.alfresco.repository.server.authentication.Context;
import org.edu_sharing.alfresco.service.search.CMISSearchHelper;
import org.edu_sharing.alfresco.tools.EduSharingNodeHelper;
import org.edu_sharing.metadataset.v2.MetadataSet;
import org.edu_sharing.metadataset.v2.MetadataWidget;
import org.edu_sharing.metadataset.v2.tools.MetadataHelper;
import org.edu_sharing.metadataset.v2.tools.MetadataSearchHelper;
import org.edu_sharing.repository.client.rpc.User;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.MCAlfrescoAPIClient;
import org.edu_sharing.repository.server.RepoFactory;
import org.edu_sharing.repository.server.appcontext.ApplicationInfoContextHolder;
import org.edu_sharing.repository.server.tools.*;
import org.edu_sharing.repository.server.tools.cache.RepositoryCache;
import org.edu_sharing.repository.tools.URLHelper;
import org.edu_sharing.restservices.RepositoryDao;
import org.edu_sharing.restservices.UsageDao;
import org.edu_sharing.restservices.node.v1.model.RevokeDetails;
import org.edu_sharing.service.collection.CollectionServiceFactory;
import org.edu_sharing.service.handleservice.FeatureInfoHandleService;
import org.edu_sharing.service.handleservice.HandleService;
import org.edu_sharing.service.handleservice.HandleServiceFactory;
import org.edu_sharing.service.handleservicedoi.DOIService;
import org.edu_sharing.service.handleservicedoi.FeatureInfoDoiService;
import org.edu_sharing.service.nodeservice.model.GetPreviewResult;
import org.edu_sharing.service.permission.HandleMode;
import org.edu_sharing.service.permission.HandleParam;
import org.edu_sharing.service.permission.PermissionService;
import org.edu_sharing.service.permission.PermissionServiceFactory;
import org.edu_sharing.service.permission.annotation.NodePermission;
import org.edu_sharing.service.permission.annotation.Permission;
import org.edu_sharing.service.rendering.RenderingTool;
import org.edu_sharing.service.search.Suggestion;
import org.edu_sharing.service.search.model.SortDefinition;
import org.edu_sharing.service.toolpermission.ToolPermissionHelper;
import org.edu_sharing.service.usage.Usage2Service;
import org.edu_sharing.spring.ApplicationContextFactory;
import org.jetbrains.annotations.NotNull;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.io.Serializable;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class NodeServiceImpl implements org.edu_sharing.service.nodeservice.NodeService {

    //    protected String appId;
    protected final ContentService contentService;
    protected final DictionaryService dictionaryService;
    protected final BehaviourFilter policyBehaviourFilter;
    protected String repositoryId = ApplicationInfoList.getHomeRepository().getAppId();
    @Qualifier("NodeService")
    protected final NodeService nodeService;
    @Qualifier("alfrescoDefaultDbNodeService")
    protected final NodeService nodeServiceAlfresco;
    protected final VersionService versionService;
    protected final HandleServiceFactory handleServiceFactory;
    protected final RepositoryCache repositoryCache;
    protected final LightbendConfigLoader lightbendConfigLoader;
    private final Repository repositoryHelper;
    private final AuthenticationToolAPI authTool;
    // preventing circular dependency
    private final ObjectProvider<PermissionService> eduPermissionService;

    private final org.alfresco.service.cmr.security.PermissionService permissionService;
    private final OwnableService ownableService;
    private final RetryingTransactionHelper retryingTransactionHelper;
    private final CopyService copyService;
    private final NamespaceService namespaceService;


    private MCAlfrescoAPIClient apiClient;

    @PostConstruct
    public void init() {
        Map<String, String> homeAuthInfo = null;
        if (!ApplicationInfoList.getRepositoryInfoById(repositoryId).ishomeNode()) {
            homeAuthInfo = authTool.getAuthentication(Context.getCurrentInstance().getRequest().getSession());
        }
        try {

            apiClient = (MCAlfrescoAPIClient) RepoFactory.getInstance(repositoryId, homeAuthInfo);
        } catch (Throwable e) {
            log.error(e.getMessage(), e);
            throw new RuntimeException(e.getMessage());
        }
    }


    private ApplicationInfo getApplication() {
        return ApplicationInfoContextHolder.getCurrentApplicationInfo();
    }

//    public NodeServiceImpl(String appId) {
//        ApplicationContext applicationContext = AlfAppContextGate.getApplicationContext();
//        serviceRegistry = applicationContext.getBean(ServiceRegistry.SERVICE_REGISTRY, ServiceRegistry.class);
//        nodeService = serviceRegistry.getNodeService();
//        nodeServiceAlfresco = applicationContext.getBean("alfrescoDefaultDbNodeService", NodeService.class);
//        policyBehaviourFilter = applicationContext.getBean("policyBehaviourFilter", BehaviourFilter.class);
//        contentService = serviceRegistry.getContentService();
//        versionService = serviceRegistry.getVersionService();
//        dictionaryService = serviceRegistry.getDictionaryService();
//        repositoryHelper = applicationContext.getBean("repositoryHelper", Repository.class);
//        repositoryCache = applicationContext.getBean(RepositoryCache.class);
//        lightbendConfigLoader = applicationContext.getBean(LightbendConfigLoader.class);
//
//        this.appId = appId;
//        Map<String, String> homeAuthInfo = null;
//        if (!ApplicationInfoList.getRepositoryInfoById(repositoryId).ishomeNode()) {
//            homeAuthInfo = new AuthenticationToolAPI().getAuthentication(Context.getCurrentInstance().getRequest().getSession());
//        }
//        try {
//            apiClient = (MCAlfrescoAPIClient) RepoFactory.getInstance(repositoryId, homeAuthInfo);
//        } catch (Throwable e) {
//            logger.error(e.getMessage(), e);
//            throw new RuntimeException(e.getMessage());
//        }
//
//    }

    public void updateNode(String nodeId, Map<String, String[]> props, boolean obeyMds) throws Throwable {
        String nodeType = getType(nodeId);
        String[] aspects = getAspects(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), nodeId);
        String parentId = nodeService.getPrimaryParent(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId)).getParentRef().getId();
        Map<String, Object> toSafeProps = getToSafeProps(props, obeyMds, nodeType, aspects, nodeId, parentId, null);
        updateNodeNative(nodeId, toSafeProps);
    }

    @Override
    public void createAssoc(String parentId, String childId, String assocName) {
        nodeService.createAssociation(
                new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, parentId),
                new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, childId),
                QName.createQName(assocName)
        );
    }

    public NodeRef copyNode(String nodeId, String toNodeId, boolean copyChildren) throws Throwable {
        // copy and rename has a weird naming scheme
        return copyNode(nodeId, toNodeId, CCConstants.CM_ASSOC_FOLDER_CONTAINS, copyChildren, null);
    }

    @Override
    public NodeRef copyNode(String nodeId, String toNodeId, String assocType, boolean copyChildren, String nameOfCopy) {
        return retryingTransactionHelper.doInTransaction(() -> {
            NodeRef nodeRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
            throwIfRestrictedAccessPresent(nodeRef);

            // copy and rename has a weird naming scheme
            String originalName = (String) nodeService.getProperty(nodeRef, ContentModel.PROP_NAME);

            String finalName = nameOfCopy;
            if(StringUtils.isEmpty(nameOfCopy)){
                finalName = originalName;
            }
            NodeRef parentRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, toNodeId);
            QName assocTypeQName = QName.createQName(assocType);
            NodeRef copyNodeRef = copyService.copyAndRename(nodeRef,
                    parentRef,
                    assocTypeQName,
                    QName.createQName(finalName), copyChildren);


            int renameCounter = 1;
            while (true) {
                String name = finalName;
                if (renameCounter > 1) {
                    name = NodeServiceHelper.renameNode(finalName, renameCounter);
                }
                // skip names already taken in the target folder
                NodeRef existing = nodeServiceAlfresco.getChildByName(parentRef, assocTypeQName, name);
                if (existing != null && !existing.equals(copyNodeRef)) {
                    renameCounter++;
                    continue;
                }
                nodeServiceAlfresco.setProperty(copyNodeRef, QName.createQName(CCConstants.CM_NAME), name);
                break;
            }
            resetVersion(copyNodeRef);
            return copyNodeRef;
        });
    }

    private void throwIfRestrictedAccessPresent(NodeRef nodeRef) {
        Boolean restrictedAccess = (Boolean) NodeServiceHelper.getPropertyNative(nodeRef, CCConstants.CCM_PROP_RESTRICTED_ACCESS);
        if (restrictedAccess != null && restrictedAccess) {
            if (!permissionService.hasPermission(nodeRef, CCConstants.PERMISSION_CHANGEPERMISSIONS).equals(AccessStatus.ALLOWED)) {
                throw new SecurityException("Node has restricted access and no permission " + CCConstants.PERMISSION_CHANGEPERMISSIONS + " available");
            }
        }
    }

    private void resetVersion(NodeRef nodeRef) {
        if (CCConstants.CCM_TYPE_IO.equals(getType(nodeRef.getId()))) {
            Map<String, Object> props = new HashMap<>();
            props.put(CCConstants.LOM_PROP_LIFECYCLE_VERSION, "1.0");
            updateNodeNative(nodeRef.getId(), props);
        }
    }

    public String createNode(String parentId, String nodeType, Map<String, String[]> props) throws Throwable {
        Map<String, Object> toSafeProps = getToSafeProps(props, true, nodeType, null, null, parentId, null);
        return createNodeBasic(parentId, nodeType, toSafeProps);
    }

    @Override
    public String createNode(String parentId, String nodeType, Map<String, String[]> props, String childAssociation, boolean obeyMds, String[] aspects)
            throws Throwable {
        Map<String, Object> toSafeProps;
        if (obeyMds) {
            toSafeProps = getToSafeProps(props, obeyMds, nodeType, aspects, null, parentId, null);
        } else {
            toSafeProps = props.entrySet().stream()
                    .map(entry -> new AbstractMap.SimpleEntry<>(entry.getKey(), validatePropertyByDefinition(QName.createQName(entry.getKey()), entry.getValue())))
                    .filter(x -> x.getValue() != null)
                    .collect(Collectors.toMap(AbstractMap.SimpleEntry::getKey, AbstractMap.SimpleEntry::getValue));
        }
        return this.createNodeBasic(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, parentId, nodeType, childAssociation, toSafeProps);
    }

    @Override
    public String createNodeBasic(String parentID, String nodeTypeString, Map<String, ?> _props) {
        return this.createNodeBasic(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, parentID, nodeTypeString, CCConstants.CM_ASSOC_FOLDER_CONTAINS, _props);
    }

    @Override
    public String createNodeBasic(StoreRef store, String parentID, String nodeTypeString, String childAssociation, Map<String, ?> _props) {
        childAssociation = (childAssociation == null) ? CCConstants.CM_ASSOC_FOLDER_CONTAINS : childAssociation;

        NodeRef parentNodeRef = new NodeRef(store, parentID);
        QName nodeType = QName.createQName(nodeTypeString);

        String assocName = (String) _props.get(CCConstants.CM_NAME);
        if (assocName == null) {
            assocName = "defaultAssociationName";
        } else {

            // assco name must have be smaller than a maxlength
            // https://issues.alfresco.com/jira/browse/MNT-2417
            assocName = QName.createValidLocalName(assocName);
        }
        assocName = "{" + CCConstants.NAMESPACE_CCM + "}" + assocName;
        Map<String, Object> propsConverted = new HashMap<>(_props);
        PropertiesGetInterceptor.PropertiesContext context = PropertiesInterceptorFactory.getPropertiesContext(
                null,
                propsConverted,
                Collections.emptyList(), null, null,
                PropertiesSetInterceptor.ContextStage.BeforeAlfrescoInterceptors
        );

        propsConverted = runSetInterceptors(
                null,
                propsConverted,
                PropertiesInterceptorFactory.getPropertiesSetInterceptors()
                        .stream()
                        .filter(i -> Arrays.asList(PropertiesSetInterceptor.SetInterceptorTiming.BeforeAlfrescoInterceptors, PropertiesSetInterceptor.SetInterceptorTiming.All).contains(i.getInterceptorTiming()))
                        .collect(Collectors.toList()),
                context);
        Map<QName, Serializable> properties = transformPropMap(propsConverted);


        ChildAssociationRef childRef = nodeService.createNode(parentNodeRef, QName.createQName(childAssociation), QName.createQName(assocName), nodeType,
                properties);
        runNodePropertiesAfterInterceptors(childRef.getChildRef(), context);

        if (childAssociation.equals(CCConstants.CCM_ASSOC_CHILDIO)) {
            repositoryCache.remove(parentID);
        }
        return childRef.getChildRef().getId();
    }

    private void runNodePropertiesAfterInterceptors(NodeRef nodeRef, PropertiesGetInterceptor.PropertiesContext context) {
        try {
            List<? extends PropertiesSetInterceptor> afterInterceptors = PropertiesInterceptorFactory.getPropertiesSetInterceptors().stream().filter(i -> Arrays.asList(PropertiesSetInterceptor.SetInterceptorTiming.AfterAlfrescoInterceptors, PropertiesSetInterceptor.SetInterceptorTiming.All).contains(i.getInterceptorTiming())).collect(Collectors.toList());
            if (!afterInterceptors.isEmpty()) {
                Map<String, Object> storedProperties = nodeService.getProperties(nodeRef).entrySet().stream()
                        .collect(HashMap::new, (m, v) -> m.put(v.getKey().toString(), v.getValue()), HashMap::putAll);
                context.setStage(PropertiesSetInterceptor.ContextStage.AfterAlfrescoInterceptors);
                storedProperties = runSetInterceptors(nodeRef, storedProperties, afterInterceptors, context);
                nodeService.setProperties(nodeRef, convertToFinalProperties(nodeRef, storedProperties));
            }

            // possible interceptors that do handling after the properties have been set
            List<? extends PropertiesSetInterceptor> afterPropsSetInterceptors = PropertiesInterceptorFactory.getPropertiesSetInterceptors().stream().filter(i -> Arrays.asList(PropertiesSetInterceptor.SetInterceptorTiming.AfterPropertiesSet, PropertiesSetInterceptor.SetInterceptorTiming.All).contains(i.getInterceptorTiming())).collect(Collectors.toList());
            if (!afterPropsSetInterceptors.isEmpty()) {
                Map<String, Object> storedProperties = nodeService.getProperties(nodeRef).entrySet().stream()
                        .collect(HashMap::new, (m, v) -> m.put(v.getKey().toString(), v.getValue()), HashMap::putAll);
                context.setStage(PropertiesSetInterceptor.ContextStage.AfterPropertiesSet);
                runSetInterceptors(nodeRef, storedProperties, afterInterceptors, context);
            }
        } catch (Throwable e) {
            log.warn("Could not run after interceptors", e);
        }
    }

    @Override
    public String getPrimaryParent(String nodeId) {
        return nodeService.getPrimaryParent(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId)).getParentRef().getId();
    }

    @Override
    public String getCompanyHome() {
        return repositoryHelper.getCompanyHome().getId();
    }

    private Map<String, Object> getToSafeProps(Map<String, String[]> props, boolean obeyMds, String nodeType, String[] aspects, String nodeId, String parentId, String templateName) throws Throwable {
        if (!obeyMds) {
            return validatePropertiesByDefinition(props);
        }

        Map<String, String[]> propsCopy = new HashMap<>(props);
        String[] metadataSetIdArr = propsCopy.get(CCConstants.CM_PROP_METADATASET_EDU_METADATASET);

        String metadataSetId = (metadataSetIdArr != null && metadataSetIdArr.length > 0) ? metadataSetIdArr[0] : null;
        if (metadataSetId == null && nodeId != null) {
            // check if the node already as a metadata set id -> in this case, skip overwriting
            metadataSetId = (String) getPropertyNative(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), nodeId, CCConstants.CM_PROP_METADATASET_EDU_METADATASET);
            if ("default".equals(metadataSetId)) {
                metadataSetId = null;
            }
        }

        if (metadataSetId == null) {
            // allow to run as admin since user might don't have access to the parent ref
            metadataSetId = AuthenticationUtil.runAsSystem(() -> {
                Boolean forceMds = false;
                NodeRef parentRef = new NodeRef(MCAlfrescoAPIClient.storeRef, parentId);
                if (nodeService.exists(parentRef)) {
                    try {
                        forceMds = (Boolean) nodeService.getProperty(parentRef, QName.createQName(CCConstants.CM_PROP_METADATASET_EDU_FORCEMETADATASET));
                        if (forceMds == null) forceMds = false;
                    } catch (Throwable ignored) {
                    }
                }
                if (Boolean.TRUE.equals(forceMds)) {
                    return (String) nodeService.getProperty(parentRef, QName.createQName(CCConstants.CM_PROP_METADATASET_EDU_METADATASET));
                } else {
                    String mdsId;
                    if (HttpContext.getCurrentMetadataSet() != null && !HttpContext.getCurrentMetadataSet().trim().isEmpty()) {
                        mdsId = HttpContext.getCurrentMetadataSet();
                    } else {
                        mdsId = CCConstants.metadatasetdefault_id;
                    }
                    propsCopy.put(CCConstants.CM_PROP_METADATASET_EDU_METADATASET, new String[]{mdsId});
                    return mdsId;
                }
            });
        }

        MetadataSet mds = MetadataHelper.getMetadataset(getApplication(), metadataSetId);
        Map<String, Object> toSafe = new HashMap<>();
        for (MetadataWidget widget : (templateName == null ?
                mds.getWidgetsByNode(nodeType, Arrays.asList(ArrayUtils.nullToEmpty(aspects)), false) :
                mds.getWidgetsByTemplate(templateName))) {
            String id = widget.getId();
            if (!MetadataHelper.checkConditionTrue(widget.getCondition())) {
                log.info("widget {} skipped because condition failed", id);
                log.info("condition that should match: {} {} {}", widget.getCondition().getType(), widget.getCondition().isNegate() ? "!=" : "=", widget.getCondition().getValue());
                continue;
            }
            id = CCConstants.getValidGlobalName(id);
            String[] propsValue = propsCopy.get(id);
            List<Serializable> values = propsValue != null ? Arrays.asList((Serializable[]) propsValue) : null;
            if ("range".equals(widget.getType())) {
                String[] valuesFrom = propsCopy.get(id + "_from");
                String[] valuesTo = propsCopy.get(id + "_to");
                if (valuesFrom == null || valuesTo == null)
                    continue;
                toSafe.put(id + "_from", valuesFrom[0]);
                toSafe.put(id + "_to", valuesTo[0]);
            } else if ("defaultvalue".equals(widget.getType())) {
                log.info("will save property {} with predefined defaultvalue {}", widget.getId(), widget.getDefaultvalue());
                toSafe.put(id, widget.getDefaultvalue());
                continue;
            } else if ("date".equals(widget.getType()) && props.containsKey(id)) {
                try {
                    SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd");
                    values = Arrays.stream(propsCopy.get(id)).map((p) -> {
                        try {
                            return sdf.parse(p);
                        } catch (ParseException e) {
                            long l = Long.parseLong(p);
                            if (l > 0) {
                                return new Date(l);
                            }
                            throw new RuntimeException(e);
                        }
                    }).collect(Collectors.toList());

                } catch (Throwable t) {
                    log.info("Could not parse date for widget id {}: {}", widget.getId(), t.getMessage());
                    values = new ArrayList<>();
                }
            } else if ("datetime".equals(widget.getType()) && props.containsKey(id)) {
                try {
                    SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX");
                    values = Arrays.stream(props.get(id)).map((p) -> {
                        try {
                            return sdf.parse(p);
                        } catch (ParseException e) {
                            long l = Long.parseLong(p);
                            if (l > 0) {
                                return new Date(l);
                            }
                            throw new RuntimeException(e);
                        }
                    }).collect(Collectors.toList());

                } catch (Throwable t) {
                    log.info("Could not parse date for widget id {}: {}", widget.getId(), t.getMessage());
                    values = new ArrayList<>();
                }
            }
            // changed: otherwise reset values for multivalue fields is not possible
            // if(values==null || values.length==0)
            if (values == null)
                continue;
            if (!widget.isMultivalue() && values.size() > 1)
                throw new IllegalArgumentException("Multiple values given for a non-multivalue widget: ID " + id + ", widget type " + widget.getType());
            if (widget.isMultivalue()) {
                if(values.size() <= 1) {
                    toSafe.put(id, values.isEmpty() ? null : values.get(0));
                } else {
                    toSafe.put(id, new ArrayList<>(values));
                }
            } else {
                toSafe.put(id, values.isEmpty() ? null : values.get(0));
            }

            if (widget.getSuggestDisplayProperty() != null) {
                String[] keys = propsCopy.get(id);
                if (keys != null) {
                    Set<String> displayStrings = new HashSet<>();
                    for (String key : keys) {
                        List<? extends Suggestion> suggestions = MetadataSearchHelper.getSuggestions(getApplication().getAppId(), mds, "ngsearch", widget.getId(), key, null);
                        displayStrings.add(suggestions.get(0).getDisplayString());
                    }
                    toSafe.put(CCConstants.getValidGlobalName(widget.getSuggestDisplayProperty()), displayStrings.isEmpty() ? null : new ArrayList<>(displayStrings));
                }
            }
        }

        for (String property : getAllSafeProps()) {
            if (!propsCopy.containsKey(property)) continue;

            NodeServiceHelper.convertMutlivaluePropToGeneric(propsCopy.get(property), toSafe, property);
        }
        // removed in 5.1
		/*
		if (isSubOf(nodeType, CCConstants.CM_TYPE_OBJECT)) {
			// only when there is an title
			String[] cmNameReadableNameArr = (String[])props.get(CCConstants.CM_NAME);
			String cmNameReadableName = (cmNameReadableNameArr != null && cmNameReadableNameArr.length > 0)  ? cmNameReadableNameArr[0] : null;
			String titleProp = null;
			if(cmNameReadableName == null){
				String[] lomTitleArr =  (String[]) props.get(CCConstants.LOM_PROP_GENERAL_TITLE);
				cmNameReadableName = (lomTitleArr != null && lomTitleArr.length > 0) ? lomTitleArr[0] : null;
				titleProp = CCConstants.LOM_PROP_GENERAL_TITLE;
				if (cmNameReadableName == null) {
					String[] cmTitleArr = (String[]) props.get(CCConstants.CM_PROP_C_TITLE);
					cmNameReadableName = (cmTitleArr != null && cmTitleArr.length > 0) ? cmTitleArr[0] : null;
					titleProp = CCConstants.CM_PROP_C_TITLE;
				}
			}
			if (cmNameReadableName != null) {

				// replace ie fakepath like C:\fakepath\test.png
				String replaceFakePathPrefixRegEx = "^[A-Za-z]:\\\\fakepath\\\\";
				String fakePaceCleanedString = cmNameReadableName.replaceFirst(replaceFakePathPrefixRegEx, "");
				if (fakePaceCleanedString.length() > 0) {
					cmNameReadableName = fakePaceCleanedString;
				}

				cmNameReadableName = NodeServiceHelper.cleanupCmName(cmNameReadableName);

				toSafe.put(CCConstants.CM_NAME, cmNameReadableName);
			}
		}
		*/
        return toSafe;

    }

    private Map<String, Object> validatePropertiesByDefinition(Map<String, String[]> props) {
        Map<String, Object> converted = new HashMap<>();
        for (Map.Entry<String, String[]> e : props.entrySet()) {
            PropertyDefinition propertyDefinition = dictionaryService.getProperty(QName.createQName(e.getKey()));
            if (propertyDefinition == null) {
                throw new IllegalArgumentException("property " + e.getKey() + " is not defined in content model");
            }
            NodeServiceHelper.convertMutlivaluePropToGeneric(e.getValue(), converted, e.getKey());
        }
        return converted;
    }

//transient Logger logger = Logger.getLogger(MetadataWidget.class);

    private static Iterable<String> getAllSafeProps() {
        List<String> safe = new ArrayList<>();
        safe.addAll(Arrays.asList(NodeCustomizationPolicies.SAFE_PROPS));
        safe.addAll(Arrays.asList(NodeCustomizationPolicies.LICENSE_PROPS));
        safe.addAll(CCConstants.getLifecycleContributerPropsMap().values());
        safe.addAll(CCConstants.getMetadataContributerPropsMap().values());
        return safe;
    }

    @Override
    public Map<String, String[]> getNameProperty(String name) {
        Map<String, String[]> map = new HashMap<>();
        map.put(CCConstants.CM_NAME, new String[]{name});
        return map;
    }

    /**
     * returns the child with the given name, or null if no child matched
     */
    @Override
    public String findNodeByName(String parentId, String name) {
        List<ChildAssociationRef> children = this.getChildAssocs(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, parentId));
        for (ChildAssociationRef child : children) {
            String childName = (String) nodeService.getProperty(child.getChildRef(), QName.createQName(CCConstants.CM_NAME));
            if (childName.equals(name))
                return child.getChildRef().getId();
        }
        return null;
    }

    private List<ChildAssociationRef> getChildrenAssocsByType(StoreRef store, String nodeId, String type) {
        return this.getChildAssocs(new NodeRef(store, nodeId), Collections.singleton(QName.createQName(type)));
    }

    @Override
    public Map<String, Map<String, Object>> getChildrenPropsByType(StoreRef store, String nodeId, String type) {
        Map<String, Map<String, Object>> result = new HashMap<>();
        List<ChildAssociationRef> childAssocList = getChildrenAssocsByType(store, nodeId, type);
        for (ChildAssociationRef child : childAssocList) {
            Map<String, Object> resultProps = getPropertiesWithoutChildren(child.getChildRef());
            String childNodeId = child.getChildRef().getId();
            result.put(childNodeId, resultProps);
        }
        return result;
    }

    @Override
    public List<NodeRef> getChildrenRecursive(StoreRef store, String nodeId, List<String> types, RecurseMode recurseMode) {
        // this method uses nodeServiceAlfresco instead of nodeService
        // to prevent that recursive fetch data of user homes will fetch (and also produce duplicates) of the shared org folders

        List<NodeRef> result = new ArrayList<>();
        try {
            NodeRef nodeRef = new NodeRef(store, nodeId);
            //logger.info("nodeRef:"+ nodeRef +"path: " + nodeServiceAlfresco.getPath(nodeRef).toDisplayPath(serviceRegistry.getNodeService(),serviceRegistry.getPermissionService()));
            if (log.isDebugEnabled()) {
                log.debug("nodeRef:{}path: {}", nodeRef, nodeServiceAlfresco.getPath(nodeRef).toPrefixString(namespaceService));
            }
            List<ChildAssociationRef> assocs;
            if (types == null) {
                assocs = nodeServiceAlfresco.getChildAssocs(nodeRef);
            } else {
                Set<QName> typesConverted = types.stream().map(QName::createQName).collect(Collectors.toSet());
                assocs = nodeServiceAlfresco.getChildAssocs(nodeRef, typesConverted);
            }

            for (ChildAssociationRef assoc : assocs) {
                if (assoc.isPrimary()) {
                    result.add(assoc.getChildRef());
                } else {
                    log.warn("ignoring non primary association parent:" + assoc.getParentRef() + " child:" + assoc.getChildRef());
                }
            }
            List<ChildAssociationRef> maps;
            if (recurseMode.equals(RecurseMode.Folders)) {
                maps = nodeServiceAlfresco.getChildAssocs(nodeRef, new HashSet<>(Arrays.asList(QName.createQName(CCConstants.CCM_TYPE_MAP), QName.createQName(CCConstants.CM_TYPE_FOLDER))));
            } else if (recurseMode.equals(RecurseMode.All)) {
                // in theory, every object may have children, so we need to access all of them
                maps = nodeServiceAlfresco.getChildAssocs(nodeRef);
            } else {
                throw new IllegalArgumentException("invalid RecurseMode");
            }
            String user = AuthenticationUtil.getFullyAuthenticatedUser();
            maps.forEach((map) -> {
                if (map.isPrimary()) {
                    AuthenticationUtil.runAs(() -> result.addAll(getChildrenRecursive(store, map.getChildRef().getId(), types, recurseMode))
                            , user);
                } else {
                    log.warn("ignoring non primary association for recursive traversing parent:" + map.getParentRef() + " child:" + map.getChildRef());
                }
            });


            log.info("Get children recursive finished with " + result.size() + " nodes");
            return result;
        } catch (Exception e) {
            log.error(e.getMessage(), e);
            return result;
        }
    }

    @Override
    public NodeRef getChild(StoreRef store, String parentId, String type, String property, Serializable value) {
        List<ChildAssociationRef> children = this.getChildrenAssocsByType(store, parentId, type);
        for (ChildAssociationRef child : children) {
            Serializable propValue = nodeService.getProperty(child.getChildRef(), QName.createQName(property));
            if (propValue != null && propValue.equals(value))
                return child.getChildRef();
        }
        return null;
    }


    private Map<String, Object> getPropertiesWithoutChildren(NodeRef nodeRef) {
        Map<QName, Serializable> childPropMap = nodeService.getProperties(nodeRef);
        Map<String, Object> resultProps = new HashMap<>();

        String nodeType = nodeService.getType(nodeRef).toString();

        for (QName qname : childPropMap.keySet()) {

            Serializable object = childPropMap.get(qname);

            String metadataSetId = (String) childPropMap.get(QName.createQName(CCConstants.CM_PROP_METADATASET_EDU_METADATASET));

            String value = formatData(nodeType, qname.toString(), object, metadataSetId);
            resultProps.put(qname.toString(), value);

            // VCard
            String type = nodeService.getType(nodeRef).toString();
            Map<String, Object> vcard = VCardConverter.getVCardMap(type, qname.toString(), value);
            if (vcard != null && vcard.isEmpty())
                resultProps.putAll(vcard);

        }

        resultProps.put(CCConstants.REPOSITORY_ID, repositoryId);
        resultProps.put(CCConstants.REPOSITORY_CAPTION, ApplicationInfoList.getHomeRepository().getAppCaption());

        return resultProps;
    }

    public String formatData(String type, String key, Object value, String metadataSetId) {
        String returnValue = null;
        if (key != null && value != null) {

            // value is date than put a String with a long value so that it can
            // be formated with userInfo later
            if (value instanceof Date) {

                Date date = (Date) value;

                returnValue = Long.toString(date.getTime());

            } else {
                returnValue = getValue(type, key, value, metadataSetId);
            }

            // like de_DE=null in gui
            if (returnValue == null && !(value instanceof MLText || value instanceof List)) {
                returnValue = value.toString();
            }
        }
        return returnValue;
    }

    protected String getValue(String type, String prop, Object _value, String metadataSetId) {

        //MetadataSetModelProperty mdsmProp = getMetadataSetModelProperty(metadataSetId, type, prop);

        if (_value instanceof List && !((List<?>) _value).isEmpty()) {
            StringBuilder result = null;
            for (Object value : (List<?>) _value) {
                if (result != null)
                    result.append(CCConstants.MULTIVALUE_SEPARATOR);
                if (value != null) {
                    if (value instanceof MLText) {
                        String tmpStr = getMLTextString(value);
                        if (result != null)
                            result.append(tmpStr);
                        else
                            result = new StringBuilder(tmpStr);
                    } else {
                        if (result != null)
                            result.append(value);
                        else
                            result = new StringBuilder(value.toString());
                    }
                }
            }

            if (result == null) {
                return "";
            }

            return result.toString();
        } else if (_value instanceof List) {
            // cause empty list toString returns "[]"
            return "";
        } else if (_value instanceof String) {
            return (String) _value;
        } else if (_value instanceof Number) {
            return _value.toString();
        } else if (_value instanceof MLText) {
            return getMLTextString(_value);
        } else {
            return _value.toString();
        }

    }

    protected String getMLTextString(Object _mlText) {

        if (_mlText instanceof MLText) {

            MLText mlText = (MLText) _mlText;

            if (true /*mdsmp == null || (mdsmp != null && !mdsmp.getMultilang())*/) {
                return mlText.getDefaultValue();
            }

            StringBuilder mlValueString = null;

            for (Locale locale : mlText.getLocales()) {
                String mlValue = mlText.getValue(locale);

                String localeStr = (locale.toString().equals(".default")) ? CCConstants.defaultLocale : locale.toString();

                if (mlValueString == null) {
                    // for props that are declared multilang in alfresco model
                    // but not in cc metadataset then props are saved as default.
                    if (mlText.getLocales().size() == 1 && localeStr.equals(CCConstants.defaultLocale)) {
                        mlValueString = new StringBuilder(mlValue);
                    } else {
                        mlValueString = new StringBuilder(localeStr + "=" + mlValue);
                    }
                } else {
                    mlValueString.append("[,]").append(localeStr).append("=").append(mlValue);
                }
            }
            if (StringUtils.isBlank(mlValueString.toString()) && !mlValueString.toString().contains(CCConstants.defaultLocale)) {
                mlValueString.append("[,]default=").append(mlText.getDefaultValue());
            }

            return mlValueString.toString();
        } else {
            return _mlText.toString();
        }
    }

    @Override
    public void updateNodeNative(String nodeId, Map<String, ?> _props) {
        this.updateNodeNative(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId, _props);
    }

    public void updateNodeNative(StoreRef store, String nodeId, Map<String, ?> _props) {
        if (AlfrescoTransactionSupport.getTransactionReadState() != AlfrescoTransactionSupport.TxnReadState.TXN_NONE) {
            // a transaction is already running: the caller owns it, so only the caller can retry
            // (the RetryingTransactionHelper would repeat the callback inside the very transaction
            // that is already doomed - and its retries would multiply with the outer ones)
            updateNodeNativeImpl(store, nodeId, _props);
            return;
        }
        // retry the whole read-modify-write if a concurrent writer (e.g. the async preview/rendition
        // generation) let the optimistic node update fail
        retryingTransactionHelper.doInTransaction(() -> {
            updateNodeNativeImpl(store, nodeId, _props);
            return null;
        });
    }

    private void updateNodeNativeImpl(StoreRef store, String nodeId, Map<String, ?> _props) {

        try {
            NodeRef nodeRef = new NodeRef(store, nodeId);
            Map<QName, Serializable> props = transformPropMap(_props);
            Map<String, Object> propsConverted = new HashMap<>();
            Set<QName> propsNull = new HashSet<>();

            // do in transaction to disable behaviour
            // otherwise interceptors might be called multiple times -> the final update props is enough!
            for (Map.Entry<QName, Serializable> prop : props.entrySet()) {
                // instead of storing props as null (which can cause solr erros), remove them completely from the node!
                if (prop.getValue() == null) {
                    propsNull.add(prop.getKey());
                }
                propsConverted.put(prop.getKey().toString(), prop.getValue());
            }

            // don't do this cause it's slow:
            /*
             * for (Map.Entry<QName, Serializable> entry : props.entrySet()) {
             * nodeService.setProperty(nodeRef, entry.getKey(),
             * entry.getValue()); }
             */

            // prevent overwriting of properties that don't come with param _props
            Set<String> changedProps = propsConverted.keySet();
            Map<QName, Serializable> currentProps = nodeService.getProperties(nodeRef);
            for (Map.Entry<QName, Serializable> entry : currentProps.entrySet()) {
                if (!changedProps.contains(entry.getKey().toString())) {
                    propsConverted.put(entry.getKey().toString(), entry.getValue());
                }
            }

            Map<String, Object> propsFinal = propsConverted;
            PropertiesGetInterceptor.PropertiesContext context = PropertiesInterceptorFactory.getPropertiesContext(
                    nodeRef,
                    propsFinal,
                    Arrays.asList(getAspects(nodeRef.getStoreRef().getProtocol(), nodeRef.getStoreRef().getIdentifier(), nodeRef.getId()))
                    , null, null,
                    PropertiesSetInterceptor.ContextStage.BeforeAlfrescoInterceptors
            );
            propsFinal = runSetInterceptors(nodeRef, propsFinal, PropertiesInterceptorFactory.getPropertiesSetInterceptors().stream().filter(
                    i -> Arrays.asList(PropertiesSetInterceptor.SetInterceptorTiming.BeforeAlfrescoInterceptors, PropertiesSetInterceptor.SetInterceptorTiming.All).contains(i.getInterceptorTiming())
            ).collect(Collectors.toList()), context);
            HashMap<QName, Serializable> propsStore = convertToFinalProperties(nodeRef, propsFinal);
            // check that no interceptor has set a previously null variable
            propsNull.removeIf(prop -> propsStore.get(prop) != null);

            nodeService.setProperties(nodeRef, propsStore);
            runNodePropertiesAfterInterceptors(nodeRef, context);
            // do in transaction to disable behaviour
            // otherwise interceptors might be called multiple times -> the final update props is enough!
            // do it AFTER set properties so the values can be sent as NULL-Values into setProperties to be read by interceptors

            // doesn't seem to be necessary; No interecptors are called anyway, and Alfresco cleans the db internally
            /*retryingTransactionHelper.doInTransaction(() -> {
                policyBehaviourFilter.disableBehaviour(nodeRef);
                for (QName prop : propsNull) {
                    // use alfresco service to prevent overhead
                    nodeServiceAlfresco.removeProperty(nodeRef, prop);
                }
                policyBehaviourFilter.enableBehaviour(nodeRef);
                return null;
            });
             */
        } catch (DuplicateChildNodeNameException e) {
            throw e;
        } catch (Exception e) {
            // concurrent writers on the same node (e.g. the async preview/rendition generation touching
            // cm:lastThumbnailModification) let alfresco fail the optimistic node update.
            // this must not be swallowed: the transaction is doomed anyway and only a propagated exception
            // allows the surrounding RetryingTransactionHelper to retry the whole update
            if (RetryingTransactionHelper.extractRetryCause(e) != null) {
                throw e;
            }
            // this occurs sometimes in workspace
            // it seems it is an alfresco bug:
            // https://issues.alfresco.com/jira/browse/ETHREEOH-2461
            log.error("Thats maybe an alfreco bug: https://issues.alfresco.com/jira/browse/ETHREEOH-2461", e);
        }

    }

    private Map<String, Object> runSetInterceptors(NodeRef nodeRef, Map<String, Object> propsFinal, List<? extends PropertiesSetInterceptor> interceptors, PropertiesGetInterceptor.PropertiesContext context) {
        for (PropertiesSetInterceptor i : interceptors) {
            try {
                context.setProperties(propsFinal);
                propsFinal = i.beforeSetProperties(context);
            } catch (Throwable e) {
                log.warn("Error while calling interceptor {}: {}", i.getClass().getName(), e.toString());
            }
        }
        return propsFinal;
    }

    public static HashMap<QName, Serializable> convertToFinalProperties(NodeRef nodeRef, Map<String, Object> propsFinal) {
        return propsFinal.entrySet().stream().
                filter(e -> e.getValue() != null).
                collect(
                        HashMap::new,
                        (m, entry) -> m.put(QName.createQName(entry.getKey()), (Serializable) entry.getValue()),
                        HashMap::putAll
                );
    }

    Map<QName, Serializable> transformPropMap(Map<String, ?> map) {
        Map<QName, Serializable> result = new HashMap<>();
        for (Map.Entry<String, ?> entry : map.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();

            try {
                if (value instanceof Map) {
                    value = getMLText((Map<String, String>) value);
                } else if (value instanceof List) {
                    List<Object> transformedList = new ArrayList<>();
                    for (Object valCol : (List<?>) value) {
                        if (valCol instanceof Map) {
                            transformedList.add(getMLText((Map<String, String>) valCol));
                        } else {
                            transformedList.add(valCol);
                        }
                    }
                    value = transformedList;
                }
                result.put(QName.createQName(key), (Serializable) value);
            } catch (ClassCastException e) {
                log.error("this prop has a wrong value:{} val:{}", key, value);
                log.error(e.getMessage(), e);
            }
        }
        return result;
    }

    private MLText getMLText(Map<String, String> i18nMap) {
        MLText mlText = new MLText();
        for (String locale : i18nMap.keySet()) {
            mlText.addValue(new Locale(locale), i18nMap.get(locale));
        }
        return mlText;
    }

    @Override
    public String getType(String storeProtocol, String storeId, String nodeId) {
        return nodeService.getType(new NodeRef(new StoreRef(storeProtocol, storeId), nodeId)).toString();
    }

    public ChildAssociationRef getParent(NodeRef nodeRef) {
        return nodeService.getPrimaryParent(nodeRef);
    }

    public boolean isSubOf(String type, String parentType) throws Throwable {
        return dictionaryService.isSubClass(QName.createQName(type), QName.createQName(parentType));
    }

    public void setOwner(String nodeId, String username) {
        ownableService.setOwner(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId), username);
    }


    /**
     * set's permission for one authority, leaves permissions already set for the authority
     * <p>
     * check ToolPermissions in the callers
     */
    public void setPermissions(String nodeId, String authority, String[] permissions, Boolean inheritPermission) throws Exception {

        NodeRef nodeRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
        if (inheritPermission != null) {
            log.info("setInheritParentPermissions " + inheritPermission);
            permissionService.setInheritParentPermissions(nodeRef, inheritPermission);
        }

        if (permissions != null) {
            for (String permission : permissions) {
                permissionService.setPermission(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId), authority, permission, true);
            }
        }

    }

    @Override
    public String getUserInbox(boolean createIfNotExists) {
        NodeRef userhome = repositoryHelper.getUserHome(repositoryHelper.getPerson());
        List<ChildAssociationRef> inbox = nodeService.getChildAssocsByPropertyValue(userhome, QName.createQName(CCConstants.CCM_PROP_MAP_TYPE), CCConstants.CCM_VALUE_MAP_TYPE_USERINBOX);
        if (inbox != null && !inbox.isEmpty())
            return inbox.get(0).getChildRef().getId();
        if (createIfNotExists) {
            return retryingTransactionHelper.doInTransaction(() -> {
                policyBehaviourFilter.disableBehaviour();
                try {
                    Map<String, Object> properties = new HashMap<>();
                    properties.put(CCConstants.CM_NAME, "Inbox");
                    properties.put(CCConstants.CCM_PROP_MAP_TYPE, CCConstants.CCM_VALUE_MAP_TYPE_USERINBOX);
                    return createNodeBasic(userhome.getId(), CCConstants.CCM_TYPE_MAP, properties);
                } finally {
                    policyBehaviourFilter.enableBehaviour();
                }
            });
        }
        return null;
    }

    @Override
    public String getUserSavedSearch(boolean createIfNotExists) {
        NodeRef userhome = repositoryHelper.getUserHome(repositoryHelper.getPerson());
        List<ChildAssociationRef> savedSearch = nodeService.getChildAssocsByPropertyValue(userhome, QName.createQName(CCConstants.CCM_PROP_MAP_TYPE), CCConstants.CCM_VALUE_MAP_TYPE_USERSAVEDSEARCH);
        if (savedSearch != null && !savedSearch.isEmpty())
            return savedSearch.get(0).getChildRef().getId();
        if (createIfNotExists) {
            return retryingTransactionHelper.doInTransaction(() -> {
                policyBehaviourFilter.disableBehaviour();
                try {
                    Map<String, Object> properties = new HashMap<>();
                    properties.put(CCConstants.CM_NAME, "SavedSearch");
                    properties.put(CCConstants.CCM_PROP_MAP_TYPE, CCConstants.CCM_VALUE_MAP_TYPE_USERSAVEDSEARCH);
                    return createNodeBasic(userhome.getId(), CCConstants.CCM_TYPE_MAP, properties);
                } finally {
                    policyBehaviourFilter.enableBehaviour();
                }
            });
        }
        return null;
    }

    /**
     * Supported values for filter:
     * special: show all files which are usually not displayed anyway (usage, share, thumbnail)
     * files: return only files
     */
    @Override
    public <T> List<T> sortNodeRefList(List<T> list, List<String> filter, SortDefinition sortDefinition) {
        // filtering and sorting read type, aspects and properties of every node several times (see inTransaction)
        return inTransaction(() -> {
            // new list, so the given list is not modified and we have a modifiable list object
            List<T> filtered = new ArrayList<>();
            for (T obj : list) {
                if (!EduSharingNodeHelper.shouldFilter(getAsNode(obj), filter)) {
                    filtered.add(obj);
                }
            }

            Map<String, Object> cache = new HashMap<>();
            filtered.sort((o1, o2) -> sortNodes(cache, getAsNode(o1), getAsNode(o2), sortDefinition));
            return filtered;
        });
    }

    /**
     * Runs the work in one transaction.
     * <p>
     * nodeServiceAlfresco (alfrescoDefaultDbNodeService) has no transaction interceptor. Without a surrounding
     * transaction every node lookup (getType, hasAspect, getProperty, ...) goes to the shared node cache, which is
     * a remote call to another cluster member for fully-distributed caches. Inside a transaction the node is held in
     * the transactional cache after the first lookup.
     * <p>
     * An already running transaction is used as is (no nested retry handling).
     */
    private <R> R inTransaction(RetryingTransactionHelper.RetryingTransactionCallback<R> work) {
        if (AlfrescoTransactionSupport.getTransactionReadState() != AlfrescoTransactionSupport.TxnReadState.TXN_NONE) {
            try {
                return work.execute();
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return retryingTransactionHelper.doInTransaction(work, false);
    }

    private <T> NodeRef getAsNode(T obj) {
        NodeRef node;
        if (obj instanceof ChildAssociationRef) {
            node = ((ChildAssociationRef) obj).getChildRef();
        } else if (obj instanceof AssociationRef) {
            node = ((AssociationRef) obj).getTargetRef();
        } else if (obj instanceof NodeRef) {
            node = (NodeRef) obj;
        } else {
            throw new IllegalArgumentException("Given type not supported");
        }
        return node;
    }

    private int sortNodes(Map<String, Object> cache, NodeRef n1, NodeRef n2, SortDefinition sortDefinition) {
        String keyType1 = n1.toString() + "_TYPE";
        String keyType2 = n2.toString() + "_TYPE";

        String type1, type2;
        if (cache.containsKey(keyType1)) {
            type1 = (String) cache.get(keyType1);
        } else {
            type1 = nodeServiceAlfresco.getType(n1).toString();
            cache.put(keyType1, type1);
        }
        if (cache.containsKey(keyType2)) {
            type2 = (String) cache.get(keyType2);
        } else {
            type2 = nodeServiceAlfresco.getType(n2).toString();
            cache.put(keyType2, type2);
        }
        if (EduSharingNodeHelper.typeIsDirectory(type1) != EduSharingNodeHelper.typeIsDirectory(type2)) {
            return EduSharingNodeHelper.typeIsDirectory(type1) ? -1 : 1;
        }
        if (!sortDefinition.hasContent())
            return 0;
        for (SortDefinition.SortDefinitionEntry entry : sortDefinition.getSortDefinitionEntries()) {
            QName prop = QName.createQName(CCConstants.getValidGlobalName(entry.getProperty()));
            Object prop1, prop2;
            String key1 = n1.toString() + prop;
            String key2 = n2.toString() + prop;
            if (cache.containsKey(key1)) {
                prop1 = cache.get(key1);
            } else {
                prop1 = getSortPropertyValue(n1, prop);
                cache.put(key1, prop1);
            }
            if (cache.containsKey(key2)) {
                prop2 = cache.get(key2);
            } else {
                prop2 = getSortPropertyValue(n2, prop);
                cache.put(key2, prop2);
            }
            int compare = 0;
            if (prop1 == null && prop2 != null) {
                try {
                    prop1 = prop2.getClass().getConstructor().newInstance();
                } catch (Throwable ignored) {
                }

            } else if (prop1 != null && prop2 == null) {
                try {
                    prop2 = prop1.getClass().getConstructor().newInstance();
                } catch (Throwable ignored) {
                }
            }
            if (prop1 == null && prop2 == null) {
                continue;
            } else {
                // some int fields are parsed as string. make sure to compare them correctly
                // e.g. for collection sorting

                String fieldType = dictionaryService.getProperty(prop).getDataType().getJavaClassName();
                if (
                    // dirty hack: unfortunately the model for cclom:size is of type d:text
                        CCConstants.LOM_PROP_TECHNICAL_SIZE.equals(prop.toString()) ||
                                fieldType.equals(Integer.class.getName())
                ) {
                    if (prop1 instanceof String && prop2 instanceof String) {
                        int int1 = 0;
                        int int2 = 0;
                        if (StringUtils.isNotEmpty((String) prop1)) {
                            int1 = Integer.parseInt((String) prop1);
                        }
                        if (StringUtils.isNotEmpty((String) prop2)) {
                            int2 = Integer.parseInt((String) prop2);
                        }
                        compare = Integer.compare(int1, int2);
                    }
                }

                if (compare == 0) {
                    // cast ml text to string
                    if (prop1 instanceof MLText) {
                        prop1 = ((MLText) prop1).getDefaultValue();
                    }
                    if (prop2 instanceof MLText) {
                        prop2 = ((MLText) prop2).getDefaultValue();
                    }
                    if (prop1 instanceof String && prop2 instanceof String) {
                        // normalize umlauts
                        prop1 = StringUtils.stripAccents((String) prop1);
                        prop2 = StringUtils.stripAccents((String) prop2);
                        compare = ((String) prop1).compareToIgnoreCase((String) prop2);
                    } else if (prop1 instanceof Date && prop2 instanceof Date) {
                        compare = ((Date) prop1).compareTo((Date) prop2);
                    } else if (prop1 instanceof Comparable && prop2 instanceof Comparable) {
                        compare = ((Comparable) prop1).compareTo(prop2);
                    }
                }
            }
            if (!entry.isAscending())
                compare *= -1;
            if (compare != 0)
                return compare;
        }
        return 0;
    }

    private Serializable getSortPropertyValue(NodeRef ref, QName prop) {
        Serializable value = nodeServiceAlfresco.getProperty(ref, prop);
        //dbnodeservice returns mltext
        if (value instanceof MLText) {
            value = ((MLText) value).getDefaultValue();
        }

        if (prop.toString().equals(CCConstants.LOM_PROP_GENERAL_TITLE) && StringUtils.isBlank((String) value)) {
            return nodeServiceAlfresco.getProperty(ref, ContentModel.PROP_NAME);
        }
        return value;
    }

    /**
     * Lists, filters and sorts the children in one transaction (see {@link #inTransaction}).
     * getChildAssocs preloads the child nodes into the transactional cache, so the per child lookups of filtering
     * and sorting don't hit the (cluster) shared caches again.
     */
    @Override
    public List<ChildAssociationRef> getChildrenChildAssociationRefAssoc(String parentID, String assocName, List<String> filter, SortDefinition sortDefinition) {
        return inTransaction(() -> getChildrenChildAssociationRefAssocImpl(parentID, assocName, filter, sortDefinition));
    }

    private List<ChildAssociationRef> getChildrenChildAssociationRefAssocImpl(String parentID, String assocName, List<String> filter, SortDefinition sortDefinition) {
        NodeRef parentNodeRef = getParentRef(parentID);
        List<ChildAssociationRef> result;
        if (assocName == null || assocName.isEmpty()) {
            result = this.getChildAssocs(parentNodeRef);
        } else {
            // special handling for series objects inside collections
            if (assocName.equals(CCConstants.CCM_ASSOC_CHILDIO)) {
                if (hasAspect(StoreRef.PROTOCOL_WORKSPACE,
                        StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
                        parentID,
                        CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE)
                ) {
                    return AuthenticationUtil.runAsSystem(() -> {
                        try {
                            return sortNodeRefList(
                                    this.getChildAssocs(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE,
                                                    (String) getPropertyNative(StoreRef.PROTOCOL_WORKSPACE,
                                                            StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
                                                            parentID,
                                                            CCConstants.CCM_PROP_IO_ORIGINAL
                                                    )),
                                            QName.createQName(assocName), RegexQNamePattern.MATCH_ALL),
                                    filter,
                                    sortDefinition
                            );
                        } catch (Throwable ignored) {
                            // original might be deleted!
                        }
                        return Collections.emptyList();
                    });
                }
            }
            result = this.getChildAssocs(parentNodeRef, QName.createQName(assocName), RegexQNamePattern.MATCH_ALL);
        }
        result = sortNodeRefList(result, filter, sortDefinition);
        return result;
    }


    private NodeRef getParentRef(String parentID) {
        if (parentID == null) {

            String startParentId = apiClient.getRootNodeId();
            if (StringUtils.isBlank(startParentId)) {
                parentID = nodeService.getRootNode(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE).getId();
            } else {
                parentID = startParentId;
            }
        }

        return new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, parentID);
    }

    /**
     * get assocs based on a particular child type
     *
     * @param parentID  Parent node
     * @param childType child type (Note: THis is the type of the child and NOT the assoc type!)
     * @return Lists with ChildAssociationRef
     */
    @Override
    public List<ChildAssociationRef> getChildrenChildAssociationRefType(String parentID, String childType) {
        NodeRef parentNodeRef = getParentRef(parentID);
        if (childType == null) {
            return this.getChildAssocs(parentNodeRef);
        } else {
            return this.getChildAssocs(parentNodeRef, new HashSet<>(List.of(QName.createQName(childType))));
        }

    }

    private List<ChildAssociationRef> getChildAssocs(NodeRef parentNodeRef, QName qName, QNamePattern matchAll) {
        return nodeService.getChildAssocs(parentNodeRef, qName, matchAll);
    }

    private List<ChildAssociationRef> getChildAssocs(NodeRef parentNodeRef) {
        return nodeService.getChildAssocs(mapParentNodeLink(parentNodeRef));
    }

    private List<ChildAssociationRef> getChildAssocs(NodeRef parentNodeRef, Set<QName> qNames) {
        return nodeService.getChildAssocs(mapParentNodeLink(parentNodeRef), qNames);
    }

    private NodeRef mapParentNodeLink(NodeRef parentNodeRef) {
        if (parentNodeRef != null && nodeService.hasAspect(parentNodeRef, QName.createQName(CCConstants.CCM_ASPECT_MAP_REF))) {
            parentNodeRef = (NodeRef) nodeService.getProperty(parentNodeRef, QName.createQName(CCConstants.CCM_PROP_MAP_REF_TARGET));
        }
        return parentNodeRef;
    }

    public String createVersion(String nodeId) throws Exception {
        return apiClient.createVersion(nodeId).getVersionLabel();
    }

    @Override
    public void deleteVersionHistory(String nodeId) throws Exception {
        versionService.deleteVersionHistory(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId));
    }

    @Override
    public void writeContent(StoreRef store, String nodeID, InputStream content, String mimetype, String _encoding,
                             final String property) throws Exception {
        writeContent(store, nodeID, content, mimetype, _encoding, property, (IfMatch) null);
    }

    @Override
    public void writeContent(StoreRef store, String nodeID, InputStream content, String mimetype, String _encoding,
                             final String property, final IfMatch ifMatch) throws Exception {
        // if trying to write to an io ref -> switch to original (this can cause permission denied!)
        if (hasAspect(store.getProtocol(), store.getIdentifier(), nodeID, CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE)) {
            nodeID = getProperty(store.getProtocol(), store.getIdentifier(), nodeID, CCConstants.CCM_PROP_IO_ORIGINAL);
        }
        String finalNodeID = nodeID;
        apiClient.writeContent(store, nodeID, content, mimetype, _encoding, property, ifMatch, () -> {
            if (property == null || property.equals(ContentModel.PROP_CONTENT.toString())) {
                RenderingTool.buildRenderingCache(finalNodeID);
            }
        });
    }

    @Override
    public void writeContent(StoreRef store, String nodeID, java.io.File content, String mimetype, String _encoding,
                             final String property) throws Exception {
        // if trying to write to an io ref -> switch to original (this can cause permission denied!)
        if (hasAspect(store.getProtocol(), store.getIdentifier(), nodeID, CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE)) {
            nodeID = getProperty(store.getProtocol(), store.getIdentifier(), nodeID, CCConstants.CCM_PROP_IO_ORIGINAL);
        }
        String finalNodeID = nodeID;
        apiClient.writeContent(store, nodeID, content, mimetype, _encoding, property, () -> {
            if (property == null || property.equals(ContentModel.PROP_CONTENT.toString())) {
                RenderingTool.buildRenderingCache(finalNodeID);
            }
        });
    }

    @Override
    public void removeNode(String nodeID, String fromID) {
        this.removeNode(nodeID, fromID, true);
    }

    @Override
    public void removeNode(String nodeId, String parentId, boolean recycle) {
        List<ChildAssociationRef> assocs = nodeService.getParentAssocs(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId));
        for (ChildAssociationRef assoc : assocs) {
            if (assoc.getTypeQName().toString().equals(CCConstants.CCM_ASSOC_CHILDIO)) {
                repositoryCache.remove(assoc.getParentRef().getId());
            }
        }
        apiClient.removeNode(nodeId, parentId, recycle);
    }

    @Override
    public void removeNodeForce(String storeProtocol, String storeId, String nodeId, boolean recycle) {
        NodeRef nodeRef = new NodeRef(new StoreRef(storeProtocol, storeId), nodeId);
        // force a fresh writable transaction: a plain doInTransaction(...) joins the ambient transaction,
        // which is a no-op fix when that transaction is already read-only (see MBeanSupport.doTxReadOnlyWork)
        boolean requiresNew = AlfrescoTransactionSupport.getTransactionReadState() == AlfrescoTransactionSupport.TxnReadState.TXN_READ_ONLY;
        retryingTransactionHelper.doInTransaction(() -> {
            if (!recycle) {
                nodeServiceAlfresco.addAspect(nodeRef, ContentModel.ASPECT_TEMPORARY, null);
            }
            try {
                Method method = nodeServiceAlfresco.getClass().getDeclaredMethod("deleteNode", NodeRef.class, boolean.class);
                method.setAccessible(true);
                method.invoke(nodeServiceAlfresco, nodeRef, false);
            } catch (NoSuchMethodException | InvocationTargetException | IllegalAccessException e) {
                log.error(e.getMessage(), e);
            }
            return null;
        }, false, requiresNew);
    }

    @Override
    public Map<String, Object> getProperties(String storeProtocol, String storeId, String nodeId) throws Throwable {
        return apiClient.getProperties(storeProtocol, storeId, nodeId);
    }

    @Override
    public Map<String, Object> getPropertiesDynamic(String storeProtocol, String storeId, String nodeId) {
        throw new NotImplementedException("getPropertiesDynamic may not be called for the local repository (was the remote repo removed?)");
    }

    @Override
    public Map<String, Object> getPropertiesPersisting(String storeProtocol, String storeId, String nodeId) {
        throw new NotImplementedException("getPropertiesPersisting may not be called for the local repository (was the remote repo removed or is it missing the remote_provider setting?)");
    }

    @Override
    public String getProperty(String storeProtocol, String storeId, String nodeId, String property) {
        return apiClient.getProperty(new StoreRef(storeProtocol, storeId), nodeId, property);
    }

    @Override
    public Serializable getPropertyNative(String storeProtocol, String storeId, String nodeId, String property) {
        return nodeService.getProperty(new NodeRef(new StoreRef(storeProtocol, storeId), nodeId), QName.createQName(property));
    }

    @Override
    public void keepModifiedDate(String storeProtocol, String storeId, String nodeId, Runnable task) {
        retryingTransactionHelper.doInTransaction(() -> {
            NodeRef nodeRef = new NodeRef(new StoreRef(storeProtocol, storeId), nodeId);
            // disable behaviour so no version data is altered externally
            policyBehaviourFilter.disableBehaviour(nodeRef, ContentModel.ASPECT_AUDITABLE);
            task.run();
            policyBehaviourFilter.enableBehaviour(nodeRef, ContentModel.ASPECT_AUDITABLE);
            return null;
        });
    }

    @Permission(requiresUser = true)
    public void revokeNode(String storeProtocol, String storeId, @NodePermission(CCConstants.PERMISSION_COORDINATOR) String nodeId, RevokeDetails details) throws Throwable {
        if (!getType(storeProtocol, storeId, nodeId).equals(CCConstants.CCM_TYPE_IO)) {
            throw new IllegalArgumentException("Only allowed for elements of type " + CCConstants.CCM_TYPE_IO);
        }
        if (hasAspect(storeProtocol, storeId, nodeId, CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE)) {
            nodeId = getProperty(storeProtocol, storeId, nodeId, CCConstants.CCM_PROP_IO_ORIGINAL);
        }
        if (!hasAspect(storeProtocol, storeId, nodeId, CCConstants.CCM_ASPECT_PUBLISHED) && details.isRemoveContent()) {
            throw new IllegalArgumentException("Only allowed for elements with aspect " + CCConstants.CCM_ASPECT_PUBLISHED + " if removeContent is set true");
        }
        String finalNodeId = nodeId;
        retryingTransactionHelper.doInTransaction(() -> {
            NodeRef ref = new NodeRef(new StoreRef(storeProtocol, storeId), finalNodeId);
            if (details.isRemoveContent()) {
                removeContent(ref, CCConstants.CM_PROP_CONTENT);
                removeContent(ref, CCConstants.CCM_PROP_IO_USERDEFINED_PREVIEW);
                // remove childs like childobjects or preview images, but keep usages
                for (ChildAssociationRef child : getChildAssocs(new NodeRef(new StoreRef(storeProtocol, storeId), finalNodeId))) {
                    if (QName.createQName(CCConstants.CCM_TYPE_USAGE).equals(nodeServiceAlfresco.getType(child.getChildRef()))) {
                        continue;
                    }
                    removeNode(child.getChildRef().getId(), finalNodeId, false);
                }
            }
            if (details.isUnpublish()) {
                permissionService.clearPermission(ref, CCConstants.AUTHORITY_GROUP_EVERYONE);
            }
            if (details.isCleanupCollections()) {
                AuthenticationUtil.runAsSystem(() -> {
                    cleanupAllCollections(ref);
                    return null;
                });
            }
            if (details.isCleanupUsages()) {
                AuthenticationUtil.runAsSystem(() -> new Usage2Service().deleteUsages(ref.getId()));
            }
            Map<String, Serializable> props = new HashMap<>();
            props.put(CCConstants.CCM_PROP_IO_CREATE_VERSION, false);
            if (getProperty(storeProtocol, storeId, finalNodeId, CCConstants.CCM_PROP_IO_REVOKED_DATE) == null) {
                props.put(CCConstants.CCM_PROP_IO_REVOKED_DATE, new Date());
            }
            props.put(CCConstants.CCM_PROP_IO_REVOKED_REASON, details.getReason());
            updateNodeNative(finalNodeId, props);
            return null;
        });
        try {
            ApplicationContext eduAppContext = ApplicationContextFactory.getApplicationContext();
            eduAppContext.getBean(FeatureInfoDoiService.class);
            handleServiceFactory.instance(HandleServiceFactory.IMPLEMENTATION.doi).updateState(nodeId, "hide");
        } catch (NoSuchBeanDefinitionException e) {
            log.info("doi service not enabled");
        }
    }

    @Override
    @PreAuthorize("hasPermission(#nodeId, T(org.edu_sharing.repository.client.tools.CCConstants).PERMISSION_COORDINATOR)")
    public void touch(String nodeId, boolean silentUpdate) {
        // must run in a transaction else disableBehaviour/enableBehaviour does not work cause disabled status is remembered in transactional scope
        if (AlfrescoTransactionSupport.getTransactionId() != null) {
            touchInternal(nodeId, silentUpdate);
        }else{
            retryingTransactionHelper.doInTransaction(() -> {
                touchInternal(nodeId, silentUpdate);
                return null;
            },false,true);
        }
    }

    /**
     * silentUpdate = true requires transaction
     * @param nodeId
     * @param silentUpdate
     */
    private void touchInternal(String nodeId, boolean silentUpdate) {
        if (silentUpdate) {
            policyBehaviourFilter.disableBehaviour(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId), ContentModel.ASPECT_AUDITABLE);
        }
        try {
            nodeService.setProperty(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId), QName.createQName(CCConstants.CCM_PROP_TOUCH_TIMESTAMP), new Date());
        } finally {
            if (silentUpdate) {
                policyBehaviourFilter.enableBehaviour(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId), ContentModel.ASPECT_AUDITABLE);
            }
        }
    }


    private void cleanupAllCollections(NodeRef ref) {
        new UsageDao(RepositoryDao.getRepository(RepositoryDao.HOME)).getUsagesByNodeCollection(ref.getId()).forEach(
                u -> CollectionServiceFactory.getInstance().getLocalService().removeFromCollection(u.getCollection().getRef().getId(), u.getResourceId())
        );
    }

    private void removeContent(NodeRef nodeRef, String contentProperty) {
        retryingTransactionHelper.doInTransaction(() -> {
            ContentWriter writer = contentService.getWriter(nodeRef, QName.createQName(contentProperty), true);
            writer.putContent("");
            // writer.setMimetype(null);
            return null;
        });
    }

    @Override
    public void syncPublished(String nodeId, HandleParam handleParam) throws Throwable {
        checkPublishPermission(nodeId);
        if (handleParam != null) {
            ApplicationContext eduAppContext = ApplicationContextFactory.getApplicationContext();
            NodeRef toSync = getPublishedCopy(nodeId);
            if (handleParam.handleService != null) {
                try {
                    eduAppContext.getBean(FeatureInfoHandleService.class);
                    createHandle(toSync, null,
                            handleServiceFactory.instance(HandleServiceFactory.IMPLEMENTATION.handle),
                            handleParam.handleService);
                } catch (NoSuchBeanDefinitionException e) {
                    log.error("handle service not enabled", e);
                }
            }
            if (handleParam.doiService != null) {
                try {
                    eduAppContext.getBean(FeatureInfoDoiService.class);
                    createHandle(toSync, null,
                            handleServiceFactory.instance(HandleServiceFactory.IMPLEMENTATION.doi),
                            handleParam.doiService);
                } catch (NoSuchBeanDefinitionException e) {
                    log.error("doi service not enabled", e);
                }
            }
        }
    }

    @Override
    public NodeRef getPublishedCopy(String nodeId) {
        List<String> currentCopies = getPublishedCopies(nodeId);
        Optional<String> rs = currentCopies.stream()
                .filter(c -> getProperty(
                        StoreRef.PROTOCOL_WORKSPACE,
                        StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
                        c,
                        CCConstants.CCM_PROP_IO_REVOKED_DATE) == null).reduce((first, second) -> second);

        return rs.map(s -> new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, s)).orElse(null);
    }


    @Override
    public String publishCopy(String nodeId, HandleParam handleParam) throws Throwable {
        checkPublishPermission(nodeId);
        String parent, pattern, owner;
        try {
            Config config = lightbendConfigLoader.getConfig();
            parent = config.getString("publish.node");
            pattern = config.getString("publish.nodePattern");
            owner = config.getString("publish.owner");
        } catch (Throwable t) {
            throw new RuntimeException("Invalid configuration for publishing. Please check the repository config", t);
        }
        return retryingTransactionHelper.doInTransaction(() -> {
            // permissions are checked beforehand,
            return AuthenticationUtil.runAsSystem(() -> {
                String currentVersion = getProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), nodeId, CCConstants.LOM_PROP_LIFECYCLE_VERSION);
                List<String> currentCopies = getPublishedCopies(nodeId);
                if (currentCopies.stream()
                        .filter(c -> getProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), c, CCConstants.CCM_PROP_IO_REVOKED_DATE) == null)
                        .anyMatch((c) -> currentVersion.equals(getProperty(
                                StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), c, CCConstants.LOM_PROP_LIFECYCLE_VERSION
                        )))) {
                    throw new IllegalArgumentException("The version " + currentVersion + " is already published!");
                }
                String container = NodeServiceHelper.getContainerId(parent, pattern);
                NodeRef oldNodeRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
                NodeRef newNode;
                try {
                    newNode = copyNode(nodeId, container, true);
                    OnCopyIOPolicy.removeCopiedUsages(nodeService, newNode);
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
                return retryingTransactionHelper.doInTransaction(() -> {
                    // disable behaviour so no version data is altered externally
                    policyBehaviourFilter.disableBehaviour(newNode);
                    // replace owner, creator & modifier
                    setPublishedCopyProperties(oldNodeRef, newNode, owner);
                    setProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), oldNodeRef.getId(), CCConstants.CCM_PROP_IO_PUBLISHED_MODE, "copy", false);
                    setProperty(newNode.getStoreRef().getProtocol(), newNode.getStoreRef().getIdentifier(), newNode.getId(), CCConstants.CCM_PROP_IO_PUBLISHED_DATE, new Date(), false);
                    setProperty(newNode.getStoreRef().getProtocol(), newNode.getStoreRef().getIdentifier(), newNode.getId(), CCConstants.CCM_PROP_IO_PUBLISHED_ORIGINAL,
                            oldNodeRef, false);
                    NodeServiceHelper.copyProperty(oldNodeRef, newNode, CCConstants.LOM_PROP_LIFECYCLE_VERSION);
                    NodeServiceHelper.copyProperty(oldNodeRef, newNode, CCConstants.CCM_PROP_IO_VERSION_COMMENT);
                    //deleteVersionHistory(newNode.getId());
                    //createVersion(newNode.getId());
                    for (ChildAssociationRef child : this.getChildAssocs(newNode)) {
                        policyBehaviourFilter.disableBehaviour(child.getChildRef());
                        setPublishedCopyProperties(oldNodeRef, child.getChildRef(), owner);
                        policyBehaviourFilter.enableBehaviour(child.getChildRef());
                    }
                    permissionService.deletePermissions(newNode);
                    setPermissions(newNode.getId(), CCConstants.AUTHORITY_GROUP_EVERYONE,
                            new String[]{CCConstants.PERMISSION_CONSUMER, CCConstants.PERMISSION_CC_PUBLISH},
                            true);
                    if (handleParam != null) {
                        ApplicationContext eduAppContext = ApplicationContextFactory.getApplicationContext();
                        if (handleParam.handleService != null) {
                            try {
                                eduAppContext.getBean(FeatureInfoHandleService.class);
                                createHandle(newNode, currentCopies,
                                        handleServiceFactory.instance(HandleServiceFactory.IMPLEMENTATION.handle),
                                        handleParam.handleService);
                            } catch (NoSuchBeanDefinitionException e) {
                                log.error("handle service not enabled");
                            }
                        }
                        if (handleParam.doiService != null) {
                            try {
                                eduAppContext.getBean(FeatureInfoDoiService.class);
                                createHandle(newNode, currentCopies,
                                        handleServiceFactory.instance(HandleServiceFactory.IMPLEMENTATION.doi),
                                        handleParam.doiService);
                            } catch (NoSuchBeanDefinitionException e) {
                                log.error("doi service not enabled", e);
                            }
                        }
                    }

                    policyBehaviourFilter.enableBehaviour(newNode);
                    // we need to clear cache since MODIFIED_DATE has not changed!
                    repositoryCache.remove(newNode.getId());
                    return newNode.getId();
                });
            });
        });

    }

    private static void checkPublishPermission(String nodeId) {
        ToolPermissionHelper.throwIfToolpermissionMissing(CCConstants.CCM_VALUE_TOOLPERMISSION_PUBLISH_COPY);
        if (PermissionServiceFactory.getInstance().getLocalService().hasAllPermissions(StoreRef.PROTOCOL_WORKSPACE,
                        StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
                        nodeId,
                        new String[]{CCConstants.PERMISSION_READ, CCConstants.PERMISSION_CHANGEPERMISSIONS}).
                values().stream().anyMatch((v) -> !v)) {
            throw new SecurityException("No " + CCConstants.PERMISSION_CHANGEPERMISSIONS + " on node " + nodeId);
        }
    }


    @Override
    public void createHandle(NodeRef nodeRef, List<String> publishedCopies, HandleService
            handleService, HandleMode handleMode) throws Exception {
        ToolPermissionHelper.throwIfToolpermissionMissing(CCConstants.CCM_VALUE_TOOLPERMISSION_HANDLESERVICE);
        try {
            /*
             * test handleservice to prevent property handleid isset but can not be pushed to handleservice cause of configration problems
             */
            if (!handleService.available()) throw new Exception("handleservice unavailable");
        } catch (Exception e) {
            // DEBUG ONLY
            //handle = "test/" + Math.random();
            throw new RuntimeException("Handle service throwed an error: " + e.getMessage(), e);
        }
        String currentHandle = null;
        // fetch the last given handle from the currently existing copies
        if (handleMode.equals(HandleMode.update) && !publishedCopies.isEmpty()) {
            Set<String> handles = publishedCopies.stream().filter((c) ->
                    getProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), c, handleService.getHandleIdProperty()) != null
            ).map((c) ->
                    getProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), c, handleService.getHandleIdProperty())
            ).distinct().collect(Collectors.toSet());
            if (handles.size() != 1) {
                throw new IllegalStateException("Multiple handles found but handleMode " + handleMode + " was requested");
            }
            currentHandle = handles.iterator().next();
        } else if (handleMode.equals(HandleMode.sync)) {
            currentHandle = getProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), nodeRef.getId(), handleService.getHandleIdProperty());
        }

        String generated = null;
        String handle;

        Map<QName, Serializable> publishedProps = new HashMap<>();

        try {
            if (handleMode.equals(HandleMode.distinct)) {
                try {
                    generated = handleService.generateId();
                    handle = generated;

                } catch (Exception e) {
                    log.error("Internal error while creating handle id", e);
                    // DEBUG ONLY
                    //handle = "test/" + Math.random();
                    throw new RuntimeException("Handle generation throwed an error: " + e.getMessage(), e);
                }
            } else {
                if (currentHandle == null) {
                    throw new IllegalArgumentException("Handle Mode " + handleMode + " requested but no handle assigned yet");
                }
                handle = currentHandle;
            }


            publishedProps.put(QName.createQName(CCConstants.CCM_PROP_PUBLISHED_DATE), new Date());

            if (handle != null) {
                publishedProps.put(QName.createQName(handleService.getHandleIdProperty()), handle);
            }

            if (!nodeService.hasAspect(nodeRef, QName.createQName(CCConstants.CCM_ASPECT_PUBLISHED))) {
                nodeService.addAspect(nodeRef, QName.createQName(CCConstants.CCM_ASPECT_PUBLISHED), publishedProps);
            } else {
                for (Map.Entry<QName, Serializable> entry : publishedProps.entrySet()) {
                    nodeService.setProperty(nodeRef, entry.getKey(), entry.getValue());
                }
            }

            /*
             * create version for the published node
             * NO: NOT NEEDED ANYMORE!
             * The version is implicitly correct because a copied node has exact ONE version!
             *
             */
				/*
				Map<QName, Serializable> props = nodeService.getProperties(nodeRef);
				props.put(QName.createQName(CCConstants.CCM_PROP_IO_VERSION_COMMENT), NODE_PUBLISHED);
				try {
					new MCAlfrescoAPIClient().createVersion(_nodeId);
				} catch (Exception e1) {
					// TODO Auto-generated catch block
					logger.error(e1.getMessage(), e1);
				}*/
            if (handle != null) {
                String contentLink = URLHelper.getNgRenderNodeUrl(nodeRef.getId(), null, false);
                Map<QName, Serializable> properties = nodeService.getProperties(nodeRef);
                if (handleMode.equals(HandleMode.distinct)) {
                    log.info("Create handle " + handle + ", " + contentLink);
                    handle = handleService.create(handle, nodeRef.getId(), properties);
                    if (handleService instanceof DOIService) {
                        properties.put(QName.createQName(CCConstants.CCM_PROP_PUBLISHED_DOI_ID), handle);
                    } else {
                        properties.put(QName.createQName(CCConstants.CCM_PROP_PUBLISHED_HANDLE_ID), handle);
                    }
                } else if (handleMode.equals(HandleMode.sync)) {
                    log.info("Sync handle " + handle + ", " + contentLink);
                    handleService.sync(handle, nodeRef.getId(), properties);
                } else {
                    log.info("Update handle " + handle + ", " + contentLink);
                    handleService.update(handle, nodeRef.getId(), properties);
                }
            }
        } catch (Exception e) {
            //cleanup draft
            if (generated != null) {
                handleService.delete(generated, nodeRef.getId());
            }
            throw e;
        }

    }

    private void setPublishedCopyProperties(NodeRef oldNodeRef, NodeRef newNode, String owner) {
        setOwner(newNode.getId(), owner);
        NodeServiceHelper.copyProperty(oldNodeRef, newNode, CCConstants.CM_PROP_C_CREATOR);
        NodeServiceHelper.copyProperty(oldNodeRef, newNode, CCConstants.CM_PROP_C_MODIFIER);
    }

    @Override
    public List<String> getPublishedCopies(String nodeId) {
        nodeId = this.getOriginalNode(nodeId).getId();
        Map<String, Object> filters = new HashMap<>();
        filters.put(CCConstants.CCM_PROP_IO_PUBLISHED_ORIGINAL, new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId));
        List<NodeRef> nodes = CMISSearchHelper.fetchNodesByTypeAndFilters(CCConstants.CCM_TYPE_IO, filters);
        return nodes.stream().
                // filter any collection ref to prevent duplicated published versions
                        filter(n -> !NodeServiceHelper.hasAspect(n, CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE)).
                map(NodeRef::getId).collect(Collectors.toList());
    }

    @Override
    public String getPreviewUrl(String storeProtocol, String storeId, String nodeId, String version) {
        String previewURL = URLHelper.getBaseUrl(true);
        previewURL += "/preview?nodeId=" + nodeId + "&storeProtocol=" + storeProtocol + "&storeId=" + storeId + "&dontcache=" + System.currentTimeMillis();
        if (version != null) {
            previewURL += "&version=" + version;
        }
        previewURL = URLTool.addOAuthAccessToken(previewURL);
        return previewURL;
    }

    @Override
    public String getTemplateNode(String nodeId, boolean create) throws Throwable {
        if (!getType(nodeId).equals(CCConstants.CCM_TYPE_MAP) && !getType(nodeId).equals(CCConstants.CM_TYPE_FOLDER)) {
            throw new IllegalArgumentException("Setting templates for nodes is only supported for type " + CCConstants.CCM_TYPE_MAP);
        }

        QName assocQName = QName.createQName(CCConstants.CCM_ASSOC_METADATA_PRESETTING_TEMPLATE);
        //List<AssociationRef> result = nodeService.getTargetAssocs(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId),qname);
        NodeRef result = nodeService.getChildByName(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId), ContentModel.ASSOC_CONTAINS, CCConstants.TEMPLATE_NODE_NAME);

        if (result != null)
            return result.getId();
        if (!create)
            return null;

        addAspect(nodeId, CCConstants.CCM_ASPECT_METADATA_PRESETTING);
        Map<String, String[]> props = new HashMap<>();
        props.put(CCConstants.CM_NAME, new String[]{CCConstants.TEMPLATE_NODE_NAME});
        String id = createNode(nodeId, CCConstants.CCM_TYPE_IO, props);
        nodeService.createAssociation(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId),
                new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, id),
                assocQName);
        addAspect(id, CCConstants.CCM_ASPECT_METADATA_PRESETTING_TEMPLATE);
        return id;
    }

    @Override
    public void setTemplateProperties(String nodeId, Map<String, String[]> props) throws Throwable {
        //updateNode(getOrCreateTemplateNode(nodeId),props);
        String template = getTemplateNode(nodeId, true);
        String nodeType = getType(template);
        Map<String, Object> toSafeProps = getToSafeProps(props, true, nodeType, null, template, nodeId, "io_template");
        updateNodeNative(template, toSafeProps);
    }

    @Override
    public void setTemplateStatus(String nodeId, Boolean enable) throws Throwable {
        addAspect(nodeId, CCConstants.CCM_ASPECT_METADATA_PRESETTING);
        nodeService.setProperty(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId),
                QName.createQName(CCConstants.CCM_PROP_METADATA_PRESETTING_STATUS),
                enable);

    }

    @Override
    public Long getContentLength(String storeProtocol, String storeId, String nodeId, String version, String
            contentProp) throws Throwable {
        ContentReader reader = getContentReader(storeProtocol, storeId, nodeId, version, contentProp);
        if (reader != null && reader.getContentData() != null) {
            return reader.getContentData().getSize();
        }
        return null;
    }

    @Override
    public ContentReader getContentReader(String storeProtocol, String storeId, String nodeId, String
            version, String contentProp) {
        NodeRef nodeRef = new NodeRef(new StoreRef(storeProtocol, storeId), nodeId);
        if (version == null) {
            ContentReader cr = contentService.getReader(nodeRef, QName.createQName(contentProp));
            if (cr != null) {
                return cr.getReader();
            } else return null;
        } else {
            VersionHistory versionHistory = versionService.getVersionHistory(nodeRef);
            Version versionObj = versionHistory.getVersion(version);
            ContentReader cr = contentService.getReader(versionObj.getFrozenStateNodeRef(), QName.createQName(contentProp)).getReader();
            if (cr != null) {
                return cr.getReader();
            } else return null;
        }
    }

    @Override
    public Serializable getVersionProperty(String protocol, String storeId, String nodeId, String property, String version){
        VersionHistory versionHistory = versionService.getVersionHistory(new NodeRef(new StoreRef(protocol, storeId), nodeId));
        if(versionHistory == null) return null;
        Version versionObj;
        try {
            versionObj = versionHistory.getVersion(version);
        } catch (VersionDoesNotExistException e) {
            return null;
        }
        return nodeService.getProperty(versionObj.getFrozenStateNodeRef(),QName.createQName(property));
    }

    @Override
    public InputStream getContent(String storeProtocol, String storeId, String nodeId, String version, String
            contentProp) throws Throwable {
        ContentReader cr = getContentReader(storeProtocol, storeId, nodeId, version, contentProp);
        if (cr != null) {
            return cr.getContentInputStream();
        } else return null;
    }

    @Override
    public String getContentHash(String storeProtocol, String storeId, String nodeId, String version, String
            contentProp) {
        try {

            return "" + getContentReader(storeProtocol, storeId, nodeId, version, contentProp).getContentData().hashCode();
        } catch (AccessDeniedException e) {
            // explicitly throw so the @NodeServiceInterceptor can check
            throw e;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void addAspect(String nodeId, String aspect) {
        apiClient.addAspect(nodeId, aspect);
    }

    @Override
    public void removeAspect(String nodeId, String aspect) {
        apiClient.removeAspect(nodeId, aspect);
    }

    @Override
    public void removeProperty(String storeProtocol, String storeId, String nodeId, String property) {
        // when interceptors are active, use set instead to trigger interceptors
        // some sync remove of properties for others
        if (!PropertiesInterceptorFactory.getPropertiesSetInterceptors().isEmpty()) {
            setProperty(storeProtocol, storeId, nodeId, property, null, true);
        } else {
            nodeService.removeProperty(new NodeRef(new StoreRef(storeProtocol, storeId), nodeId), QName.createQName(property));
        }
    }

    @Override
    public String[] getAspects(String storeProtocol, String storeId, String nodeId) {
        return apiClient.getAspects(new NodeRef(new StoreRef(storeProtocol, storeId), nodeId));
    }

    @Override
    public void moveNode(String newParentId, String childAssocType, String nodeId) {
        try {
            apiClient.moveNode(newParentId, childAssocType, nodeId);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void revertVersion(String nodeId, String verLbl) throws Exception {
        try {
            apiClient.revertVersion(nodeId, verLbl);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * same as regular revert version, but no custom transaction and no rollback
     */
    @Override
    public void revertVersionNoRollback(String nodeId, String verLbl, Collection<QName> propertiesToKeep) throws Exception {
        VersionHistory versionHistory = versionService.getVersionHistory(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId));
        if (versionHistory != null && versionHistory.getAllVersions() != null && !versionHistory.getAllVersions().isEmpty()) {
            NodeRef ioNodeRef = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
            Version version = versionHistory.getVersion(verLbl);
            // the public VersionService bean is a jdk proxy on the VersionService interface, so the
            // properties to keep can not be passed as a parameter and are handed over thread bound
            EduVersion2ServiceImpl.keepProperties(propertiesToKeep, () -> {
                versionService.revert(ioNodeRef, version, true);
                return null;
            });
        } else {
            throw new IllegalArgumentException("The node " + nodeId + "as no version history");
        }
    }

    @Override
    public Map<String, Map<String, Object>> getVersionHistory(String nodeId) throws Throwable {
        return apiClient.getVersionHistory(nodeId);
    }

    @NotNull
    @Override
    public List<String> getVersionLabelsHistory(String nodeId) {
        return Optional.of(versionService)
                .map(x -> x.getVersionHistory(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId)))
                .map(VersionHistory::getAllVersions)
                .map(x -> x.stream()
                        .map(Version::getVersionLabel)
                        .collect(Collectors.toList()))
                .orElse(new ArrayList<>());
    }

    @Override
    public String importNode(String nodeId, String localParent) throws Throwable {
        throw new Exception("Not supported for local repository");
    }

    @Override
    public User getOwner(String storeId, String storeProtocol, String nodeId) {
        return apiClient.getOwner(storeId, storeProtocol, nodeId);
    }

    @Override
    public void removeNode(String protocol, String store, String nodeId) {
        apiClient.removeNode(new StoreRef(protocol, store), nodeId);
    }

    @Override
    public boolean exists(String protocol, String store, String nodeId) {
        return nodeService.exists(new NodeRef(new StoreRef(protocol, store), nodeId));
    }

    @Override
    public String getContentMimetype(String protocol, String storeId, String nodeId) {
        if (eduPermissionService.getObject().hasPermission(protocol, storeId, nodeId, CCConstants.PERMISSION_READ))
            return new MCAlfrescoAPIClient().getAlfrescoMimetype(new NodeRef(protocol, storeId, nodeId));
        else
            throw new AccessDeniedException("No " + CCConstants.PERMISSION_READ + " permission on node " + nodeId);
    }

    @Override
    public List<AssociationRef> getNodesByAssoc(String nodeId, AssocInfo assoc) {
        NodeRef ref = new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
        if (assoc.getDirection().equals(AssocInfo.Direction.SOURCE)) {
            return nodeService.getSourceAssocs(ref, QName.createQName(assoc.getAssocName()));
        } else {
            return nodeService.getTargetAssocs(ref, QName.createQName(assoc.getAssocName()));
        }
    }

    private Serializable validatePropertyByDefinition(QName prop, Serializable value) {
        PropertyDefinition propertyDefinition = dictionaryService.getProperty(prop);
        if (propertyDefinition == null) {
            throw new IllegalArgumentException("property " + prop + " is not defined in content model");
        }

        if (!propertyDefinition.isMultiValued()) {
            if (value instanceof Iterable) {
                Iterator<?> iterator = ((Iterable<?>) value).iterator();
                if (iterator.hasNext()) {
                    return (Serializable) iterator.next();
                }

            } else if (value.getClass().isArray() && Array.getLength(value) > 0) {
                return (Serializable) Array.get(value, 0);
            }
            return value;
        } else if(value.getClass().isArray()) {
            return new ArrayList<>(List.of((Serializable[]) value));
        }
        return value;
    }

    public void setProperty(String protocol, String storeId, String nodeId, String property, Serializable value,
                            boolean skipDefinitionChecks) {
        NodeRef nodeRef = new NodeRef(new StoreRef(protocol, storeId), nodeId);
        property = NameSpaceTool.transformToLongQName(property);
        QName prop = QName.createQName(property);
        if (!skipDefinitionChecks) {
            try {
                value = validatePropertyByDefinition(prop, value);
            } catch (IllegalArgumentException ex) {
                log.error("property " + property + " is not defined in content model");
                return;
            }
        }
        Map<String, Object> properties = null;
        if (!PropertiesInterceptorFactory.getPropertiesSetInterceptors().isEmpty()) {
            try {
                properties = nodeService.getProperties(nodeRef).entrySet().stream().collect(
                        HashMap::new,
                        (m, entry) -> m.put(entry.getKey().toString(), entry.getValue()),
                        HashMap::putAll
                );
                properties.put(property, value);
                for (PropertiesSetInterceptor i : PropertiesInterceptorFactory.getPropertiesSetInterceptors()) {
                    try {
                        properties = i.beforeSetProperties(PropertiesInterceptorFactory.getPropertiesContext(
                                nodeRef,
                                properties,
                                Arrays.asList(getAspects(protocol, storeId, nodeId)), null, null, null)
                        );
                    } catch (Throwable e) {
                        log.warn("Error while calling interceptors " + i.getClass().getName() + ": " + e);
                    }
                }
            } catch (Throwable e) {
                log.warn("Error while handling set interceptors: " + e);
            }
        }
        if (properties != null) {
            updateNodeNative(nodeRef.getStoreRef(), nodeRef.getId(), properties);
            // @TODO check if second properties update still necessary
            nodeService.setProperties(nodeRef, convertToFinalProperties(nodeRef,properties));
        } else {
            nodeService.setProperty(nodeRef, prop, value);
        }
    }

    @Override
    public GetPreviewResult getPreview(String storeProtocol, String storeIdentifier, String
            nodeId, Map<String, Object> nodeProps, String version) {
        boolean isIcon;
        if (nodeProps == null) {
            NodeRef nodeRef = new NodeRef(new StoreRef(storeProtocol, storeIdentifier), nodeId);
            isIcon = NodeServiceHelper.getProperty(nodeRef, CCConstants.CCM_PROP_MAP_ICON) != null && NodeServiceHelper.getProperty(nodeRef, CCConstants.CM_ASSOC_THUMBNAILS) != null;
        } else {
            isIcon = nodeProps.get(CCConstants.CCM_PROP_MAP_ICON) != null && nodeProps.get(CCConstants.CM_ASSOC_THUMBNAILS) != null;
        }
        return new GetPreviewResult(getPreviewUrl(storeProtocol, storeIdentifier, nodeId, version), isIcon);
    }

    @Override
    public String getPrimaryParent(String protocol, String store, String nodeId) {
        return nodeService.getPrimaryParent(new NodeRef(new StoreRef(protocol, store), nodeId)).getParentRef().getId();
    }

    @Override
    public Collection<org.edu_sharing.service.model.NodeRef> getFrontpageNodes() throws Throwable {
        return new NodeFrontpage().getNodesForCurrentUserAndConfig();
    }


    /**
     * maps to the original node id for:
     * collection refs
     * published copies
     *
     * @param nodeId the source node to map
     * @return the mapped node ref
     */
    @Override
    public NodeRef getOriginalNode(String nodeId) {
        NodeRef refResolved = getReferenceOriginalNode(nodeId);
        nodeId = refResolved.getId();
        if (!nodeService.exists(refResolved)) {
            return refResolved;
        }
        // handle copied nodes
        NodeRef original = ((NodeRef) nodeServiceAlfresco.getProperty(refResolved, QName.createQName(CCConstants.CCM_PROP_IO_PUBLISHED_ORIGINAL)));
        if (original != null) {
            nodeId = original.getId();
        }
        return new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
    }

    /**
     * Resolves collection references (ccm:collection_io_reference to ccm:original) only.
     * Published copies are not followed.
     *
     * @param nodeId the source node to map
     * @return the mapped node ref
     */
    @Override
    public NodeRef getReferenceOriginalNode(String nodeId) {
        if (!nodeService.exists(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId))) {
            return new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
        }
        // use the nodeServiceAlfresco since the nodeRef might be null if original was deleted
        if (hasAspect(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), nodeId, CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE)) {
            nodeId = (String) nodeServiceAlfresco.getProperty(new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId), QName.createQName(CCConstants.CCM_PROP_IO_ORIGINAL));
        }
        return new NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
    }
}
