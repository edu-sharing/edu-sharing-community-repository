package org.edu_sharing.restservices;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.QueryBuilders;
import jakarta.servlet.http.HttpSession;
import org.alfresco.repo.security.authentication.AuthenticationException;
import org.alfresco.model.ContentModel;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.repo.security.authentication.AuthenticationUtil.RunAsWork;
import org.alfresco.repo.security.permissions.AccessDeniedException;
import org.alfresco.service.ServiceRegistry;
import org.alfresco.service.cmr.repository.ChildAssociationRef;
import org.alfresco.service.cmr.repository.InvalidNodeRefException;
import org.alfresco.service.cmr.repository.StoreRef;
import org.alfresco.service.cmr.security.NoSuchPersonException;
import org.alfresco.service.cmr.security.PermissionService;
import org.alfresco.service.namespace.QName;
import org.apache.commons.lang3.NotImplementedException;
import org.apache.log4j.Logger;
import org.edu_sharing.alfresco.lightbend.LightbendConfigCache;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.alfresco.repository.server.authentication.Context;
import org.edu_sharing.alfresco.workspace_administration.NodeServiceInterceptor;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.repository.client.rpc.EduGroup;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.server.MCAlfrescoAPIClient;
import org.edu_sharing.repository.server.MCAlfrescoBaseClient;
import org.edu_sharing.repository.server.SearchResultNodeRef;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.repository.server.tools.EduSharingLockHelper;
import org.edu_sharing.repository.server.tools.ImageTool;
import org.edu_sharing.repository.server.tools.cache.PersonCache;
import org.edu_sharing.restservices.iam.v1.model.DashboardShortcutEntry;
import org.edu_sharing.restservices.iam.v1.model.GroupEntries;
import org.edu_sharing.restservices.iam.v1.model.ProfileSettings;
import org.edu_sharing.restservices.shared.*;
import org.edu_sharing.service.NotAnAdminException;
import org.edu_sharing.service.authority.AuthorityService;
import org.edu_sharing.service.authority.AuthorityServiceFactory;
import org.edu_sharing.service.authority.AuthorityServiceHelper;
import org.edu_sharing.service.authority.QRCode2Fa;
import org.edu_sharing.service.dashboard.DashboardConfigService;
import org.edu_sharing.service.dashboard.DashboardConfigServiceFactory;
import org.edu_sharing.service.dashboard.models.DashboardShortcut;
import org.edu_sharing.service.dataprotection.DataProtectionService;
import org.edu_sharing.service.dataprotection.FeatureInfoDataProtectionService;
import org.edu_sharing.service.ldap.LDAPService;
import org.edu_sharing.service.lifecycle.PersonLifecycleService;
import org.edu_sharing.service.nodeservice.NodeService;
import org.edu_sharing.service.nodeservice.NodeServiceFactory;
import org.edu_sharing.service.nodeservice.NodeServiceHelper;
import org.edu_sharing.service.notification.NotificationServiceFactory;
import org.edu_sharing.service.search.SearchService;
import org.edu_sharing.service.search.SearchServiceFactory;
import org.edu_sharing.service.quota.NodeCountQuotaHelper;
import org.edu_sharing.service.quota.NodeCountQuotaType;
import org.edu_sharing.service.search.model.SearchResult;
import org.edu_sharing.service.search.model.SearchToken;
import org.edu_sharing.service.search.model.SortDefinition;
import org.edu_sharing.spring.ApplicationContextFactory;
import org.edu_sharing.util.CheckedCast;
import org.jetbrains.annotations.NotNull;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DuplicateKeyException;


import java.io.InputStream;
import java.io.Serializable;
import java.util.*;

public class PersonDao {

    Logger logger = Logger.getLogger(PersonDao.class);
    public static final String ME = "-me-";

    public static PersonDao getPerson(RepositoryDao repoDao, String userName) throws DAOException {

        try {
            String currentUser = AuthenticationUtil.getFullyAuthenticatedUser();

            if (ME.equals(userName)) {

                userName = currentUser;
            }
	
			/*
			if (   !currentUser.equals(userName)
				&& !repoDao.getBaseClient().isAdmin(currentUser)
				&& !AuthenticationUtil.isRunAsUserTheSystemUser()
					) {
								
				throw new AccessDeniedException(currentUser);
			}
			*/

            return new PersonDao(repoDao, userName);

        } catch (Exception e) {

            throw DAOException.mapping(e);
        }
    }

    public static PersonDao getPersonByUserId(RepositoryDao repoDao, String userId) throws DAOException {

        try {
            String username = NodeServiceFactory.getInstance().getService(repoDao.getId()).getProperty(
                    StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getProtocol(),
                    StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(),
                    userId,
                    CCConstants.PROP_USERNAME);

            return new PersonDao(repoDao, username);

        } catch (Exception e) {

            throw DAOException.mapping(e);
        }
    }

    private boolean isCurrentUserOrAdmin() {
        try {
            String currentUser = AuthenticationUtil.getFullyAuthenticatedUser();
            if (!currentUser.equals(getUserName())
                    && !repoDao.getBaseClient().isAdmin(currentUser)
                    && !AuthenticationUtil.isRunAsUserTheSystemUser()
            ) {

                return false;
            }
        } catch (Exception e) {
            return false;
        }
        return true;
    }

    public static PersonDao createPerson(RepositoryDao repoDao, String userName, String password, UserProfileEdit profile, boolean returnResult) throws DAOException {

        try {

            try {

                repoDao.getBaseClient().getUserInfo(userName);

				throw new DAODuplicateNodeNameException(new DuplicateKeyException("Username already exists."), userName);

            } catch (NoSuchPersonException e) {

                Map<String, Serializable> userInfo = profileToMap(profile);
                userInfo.put(CCConstants.PROP_USERNAME, userName);

                AuthorityServiceFactory.getInstance().getService(repoDao.getId()).createOrUpdateUser(userInfo);
                if (returnResult) {
                    PersonDao result = new PersonDao(repoDao, userName);
                    if (password != null)
                        result.changePassword(null, password);
                    return result;
                } else return null;

            }

        } catch (Exception e) {

            throw DAOException.mapping(e);
        }
    }

    private final MCAlfrescoBaseClient baseClient;

    private final RepositoryDao repoDao;

    private final Map<String, Serializable> userInfo;
    private String homeFolderId;
    private List<String> sharedFolderIds = null;

    private final NodeService nodeService;
    private final SearchService searchService;

    private final AuthorityService authorityService;
    private final DashboardConfigService dashboardConfigService;

    private DataProtectionService dataProtectionService;

    private LDAPService ldapService;


    public PersonDao(RepositoryDao repoDao, String userName) throws DAOException {

        try {

            this.baseClient = repoDao.getBaseClient();
            this.nodeService = NodeServiceFactory.getInstance().getService(repoDao.getId());
            this.searchService = SearchServiceFactory.getInstance().getService(repoDao.getId());
            this.authorityService = AuthorityServiceFactory.getInstance().getService(repoDao.getId());
            this.dashboardConfigService = DashboardConfigServiceFactory.getInstance().getService(repoDao.getId());

            this.repoDao = repoDao;

            this.userInfo = authorityService.getUserInfo(userName);

            if (this.userInfo == null) {
                throw new DAOMissingException(new Exception("user " + userName + " not found"));
            }

            // may causes performance penalties!
			/* this.parentOrganizations = AuthenticationUtil.runAsSystem(() ->
					authorityService.getEduGroups(userName, NodeServiceInterceptor.getEduSharingScope())
			);*/

            dataProtectionService = ApplicationContextFactory.getApplicationContext().getBean(DataProtectionService.class);

            try {
                ldapService = ApplicationContextFactory.getApplicationContext().getBean(LDAPService.class);
            }catch (NoSuchBeanDefinitionException e){}

        } catch (Throwable t) {
            throw DAOException.mapping(t);
        }
    }

    private void initGroupFolders() {
        if (sharedFolderIds != null) {
            return;
        }
        try {
            sharedFolderIds = new ArrayList<>();
            boolean getGroupFolder = AuthenticationUtil.isRunAsUserTheSystemUser()
                    || AuthenticationUtil.getRunAsUser().equals(ApplicationInfoList.getHomeRepository().getUsername())
                    || AuthenticationUtil.getRunAsUser().equals(getUserName());
            //don't run into access denied wrapped by Transaction commit failed
            if (getGroupFolder && getUserName() != null) {
                String groupFolderId = ((MCAlfrescoAPIClient) baseClient).getGroupFolderId(getUserName());
                if (groupFolderId != null) {

                    Map<String, Map<String, Object>> children = baseClient.getChildren(groupFolderId);

                    for (Object key : children.keySet()) {

                        sharedFolderIds.add(key.toString());
                    }
                }
            }
        } catch (Throwable ignored) {

        }
    }

    public void changeProfile(UserProfileEdit profile) throws DAOException {
        throwIfNotAllowedToModify();
        try {

            Map<String, Serializable> newUserInfo = profileToMap(profile);
            newUserInfo.put(CCConstants.PROP_USERNAME, getUserName());
            authorityService.createOrUpdateUser(newUserInfo);
        } catch (Throwable t) {

            throw DAOException.mapping(t);
        }

    }

    private static Map<String, Serializable> profileToMap(UserProfileEdit profile) {
        Map<String, Serializable> newUserInfo = new HashMap<>();
        newUserInfo.put(CCConstants.PROP_USER_FIRSTNAME, profile.getFirstName());
        newUserInfo.put(CCConstants.PROP_USER_LASTNAME, profile.getLastName());
        newUserInfo.put(CCConstants.PROP_USER_EMAIL, profile.getEmail());
        newUserInfo.put(CCConstants.CM_PROP_PERSON_ABOUT, profile.getAbout());
        newUserInfo.put(CCConstants.CM_PROP_PERSON_SKILLS, profile.getSkills() != null ? new ArrayList<>(Arrays.asList(profile.getSkills())) : null);
        newUserInfo.put(CCConstants.CM_PROP_PERSON_VCARD, profile.getVCard());
        if (AuthorityServiceFactory.getInstance().getLocalService().isGlobalAdmin()) {
            newUserInfo.put(CCConstants.CM_PROP_PERSON_EDU_SCHOOL_PRIMARY_AFFILIATION, profile.getPrimaryAffiliation());
            if (profile.getSizeQuota() > 0) {
                newUserInfo.put(CCConstants.CM_PROP_PERSON_SIZE_QUOTA, "" + profile.getSizeQuota());
            } else {
                newUserInfo.put(CCConstants.CM_PROP_PERSON_SIZE_QUOTA, null);
            }
            putCountQuota(newUserInfo, CCConstants.CM_PROP_PERSON_MATERIAL_COUNT_QUOTA, profile.getMaterialCountQuota());
            putCountQuota(newUserInfo, CCConstants.CM_PROP_PERSON_COLLECTION_COUNT_QUOTA, profile.getCollectionCountQuota());
            putCountQuota(newUserInfo, CCConstants.CM_PROP_PERSON_FOLDER_COUNT_QUOTA, profile.getFolderCountQuota());
        }
        return newUserInfo;
    }

    /**
     * null keeps the current value (e.g. for clients not aware of the count quotas), <= 0 removes the limit
     */
    private static void putCountQuota(Map<String, Serializable> userInfo, String property, Long value) {
        if (value == null) {
            return;
        }
        userInfo.put(property, value > 0 ? "" + value : null);
    }

    public GroupEntries getMemberships(String pattern, int skipCount, int maxItems, SortDefinition sort) throws DAOException {
        if (!AuthenticationUtil.getFullyAuthenticatedUser().equals(getAuthorityName()) && !AuthorityServiceFactory.getInstance().getLocalService().isGlobalAdmin()) {
            throw new NotAnAdminException();
        }
        SearchResult<String> search = SearchServiceFactory.getInstance().getService(repoDao.getId()).searchPersonGroups(
                getAuthorityName(),
                pattern,
                skipCount,
                maxItems,
                sort

        );
        List<Group> result = new ArrayList<>();
        for (String member : search.getData()) {
            result.add(new GroupDao(repoDao, member).asGroup());
        }
        GroupEntries response = new GroupEntries();
        response.setGroups(result);
        response.setPagination(new Pagination(search));
        return response;
    }

    public void throwIfNotAllowedToModify() {
        if(authorityService.isGlobalAdmin()) {
            return;
        }
        String currentUser = AuthenticationUtil.getFullyAuthenticatedUser();
        if (!currentUser.equals(getUserName())) {
            throw new DAOSecurityException(
                    new SecurityException("user can not be modified without admin."));
        }
        if (authorityService.isGuest()) {
            throw new DAOSecurityException(
                    new SecurityException("not allowed for guest"));
        }
    }
    public void changePassword(String oldPassword, String newPassword) throws DAOException {
        throwIfNotAllowedToModify();
        try {
            if (Objects.equals(userInfo.get(CCConstants.PROP_USER_ESSSOTYPE), "shibboleth")) {
                throw new AccessDeniedException("It's not allowed to change password of external managed users. Please contact your system administrator.");
            }

            boolean ldapUser = ldapService != null && ldapService.userExists(getUserName());

            if(ldapUser) {
                if (oldPassword != null) {
                    if(!ldapService.checkCredentials(getUserName(), oldPassword)){
                        throw new AuthenticationException("Invalid old password.");
                    }
                }
                ldapService.setPassword(getUserName(), newPassword);
            }else{
                if (oldPassword == null) {
                    ((MCAlfrescoAPIClient) this.baseClient).setUserPassword(getUserName(), newPassword);
                } else {
                    ((MCAlfrescoAPIClient) this.baseClient).updateUserPassword(getUserName(), oldPassword, newPassword);
                }
            }

        } catch (Throwable t) {

            throw DAOException.mapping(t);
        }

    }

    public void delete(boolean force) throws DAOException {
        try {
            throwIfNotAllowedToModify();
            String currentUser = AuthenticationUtil.getFullyAuthenticatedUser();
            if (currentUser.equals(getUserName())) {
                throw new DAOValidationException(
                        new IllegalArgumentException("Session user can not be deleted."));
            }
            if (!force && !PersonLifecycleService.PersonStatus.todelete.equals(getStatus().getStatus())) {
                throw new IllegalStateException("User status is not yet set " +
                        PersonLifecycleService.PersonStatus.todelete + ", got " + getStatus().getStatus());
            }
            ((MCAlfrescoAPIClient) this.baseClient).deleteUser(getUserName());

        } catch (Exception e) {
            throw DAOException.mapping(e);
        }
    }

    private String getNodeId() {
        return (String) this.userInfo.get(CCConstants.SYS_PROP_NODE_UID);
    }

    public User asPerson() throws DAOException {

        User data = new User();

        data.setAuthorityName(getAuthorityName());
        data.setAuthorityType(Authority.Type.USER);

        data.setUserName(getUserName());

        data.setOrganizations(OrganizationDao.mapOrganizations(getParentOrganizations()));


        data.setProfile(getProfile());
        data.setStatus(getStatus());

        if (isCurrentUserOrAdmin()) {
            data.setProperties(getProperties());

            NodeRef homeDir = new NodeRef();
            homeDir.setRepo(repoDao.getId());
            homeDir.setId(getHomeFolder());
            data.setHomeFolder(homeDir);
            data.setQuota(getQuota());

            initGroupFolders();

            List<NodeRef> sharedFolderRefs = new ArrayList<>();
            for (String sharedFolderId : sharedFolderIds) {

                NodeRef sharedFolderRef = new NodeRef();
                sharedFolderRef.setRepo(repoDao.getId());
                sharedFolderRef.setId(sharedFolderId);

                sharedFolderRefs.add(sharedFolderRef);
            }
            data.setSharedFolders(sharedFolderRefs);
        }
        return data;
    }

    private List<EduGroup> getParentOrganizations() {
        // may causes performance penalties!
        return AuthenticationUtil.runAsSystem(() ->
                authorityService.getEduGroups(this.getUserName(), NodeServiceInterceptor.getEduSharingScope(), true)
        );
    }

    private Map<String, String[]> getProperties() {
        Map<String, Serializable> properties = userInfo;
        if (!(getProfileSettings().isShowEmail() || isCurrentUserOrAdmin())) // email must be showed only if is admin, or if email ragards to user login
            properties.replace(CCConstants.CM_PROP_PERSON_EMAIL, null);

        return NodeServiceHelper.getPropertiesMultivalue(NodeServiceHelper.transformLongToShortProperties(properties));
    }

    private UserQuota getQuota() {
        UserQuota quota = new UserQuota();
        fillCountQuotas(quota);
        Long sizeQuota = (Long) userInfo.get(CCConstants.CM_PROP_PERSON_SIZE_QUOTA);
        if (sizeQuota == null || sizeQuota.equals(-1L)) {
            quota.setEnabled(false);
            return quota;
        }
        Long sizeCurrent = (Long) userInfo.get(CCConstants.CM_PROP_PERSON_SIZE_CURRENT);
        quota.setEnabled(true);
        quota.setSizeQuota(sizeQuota);
        quota.setSizeCurrent(sizeCurrent);
        return quota;
    }

    private void fillCountQuotas(UserQuota quota) {
        for (NodeCountQuotaType type : NodeCountQuotaType.values()) {
            Long limit = NodeCountQuotaHelper.getLimit(userInfo, type);
            if (limit == null) {
                continue;
            }
            Long current = null;
            try {
                current = NodeCountQuotaHelper.countOwnedNodes(getUserName(), type);
            } catch (Throwable t) {
                logger.warn("Could not count the owned nodes of " + getUserName() + " for the count quota " + type + ": " + t.getMessage());
            }
            switch (type) {
                case MATERIAL -> {
                    quota.setMaterialCountQuota(limit);
                    quota.setMaterialCountCurrent(current);
                }
                case COLLECTION -> {
                    quota.setCollectionCountQuota(limit);
                    quota.setCollectionCountCurrent(current);
                }
                case FOLDER -> {
                    quota.setFolderCountQuota(limit);
                    quota.setFolderCountCurrent(current);
                }
            }
        }
    }

    private UserProfile getProfile() {
        UserProfile profile = new UserProfile();
        profile.setFirstName(getFirstName());
        profile.setLastName(getLastName());
        // Admin user can see all email even if they are not showed
        // hide only for non admin user and if showEmail is false
        if (getProfileSettings().isShowEmail() || isCurrentUserOrAdmin()) {
            profile.setEmail(getEmail());
        } else {
            profile.setEmail("");
        }
        profile.setPrimaryAffiliation(getPrimaryAffiliation());
        org.alfresco.service.cmr.repository.NodeRef avatarNode = getAvatarNode();
        String avatar = getAvatar(avatarNode);
        if (avatarNode != null && avatar == null) {
            // cached avatar node no longer exists (deleted without removeAvatar), drop the stale cache entry
            PersonCache.reset(getAuthorityName());
        }
        profile.setAvatar(avatar);
        profile.setAbout(getAbout());
        profile.setSkills(getSkills());
        profile.setVCard(getVCard());
        profile.setTypes(getType());
        return profile;
    }

    private String getVCard() {
        return (String) this.userInfo.get(CCConstants.CM_PROP_PERSON_VCARD);
    }

    private UserStatus getStatus() {
        UserStatus status = new UserStatus();
        if (this.userInfo.get(CCConstants.CM_PROP_PERSON_ESPERSONSTATUS) != null) {
            try {
                status.setStatus(PersonLifecycleService.PersonStatus.valueOf((String) this.userInfo.get(CCConstants.CM_PROP_PERSON_ESPERSONSTATUS)));
            } catch (IllegalArgumentException e) {
                logger.warn("Person " + getAuthorityName() + " has invalid lifecycle status: " + this.userInfo.get(CCConstants.CM_PROP_PERSON_ESPERSONSTATUS));
            }
        }
        // cast to long for rest api
        Date date = (Date) this.userInfo.get(CCConstants.CM_PROP_PERSON_ESPERSONSTATUSDATE);
        if (date != null) {
            status.setDate(date.getTime());
        }
        return status;
    }

    public UserStats getStats() {
        if (!LightbendConfigCache.getBoolean("repository.statistics.byUser")) {
            return null;
        }
        // run as admin so solr counts all materials and collections
        return AuthenticationUtil.runAsSystem(new RunAsWork<UserStats>() {

            @Override
            public UserStats doWork() throws Exception {
                UserStats stats = new UserStats();
                stats.setAllStats(getStatsInternal(false));
                stats.setPublicStats(getStatsInternal(true));
                return stats;
            }
        });
    }

    @NotNull
    private UserStats.UserStatsGroup getStatsInternal(boolean publicStats) {
        UserStats.UserStatsGroup stats = new UserStats.UserStatsGroup();
        BoolQuery.Builder filesQuery = getUserStatsBaseQuery(publicStats);
        filesQuery.must(m -> m.term(t -> t.field("type").value("ccm:io")));
        SearchToken token = new SearchToken();
        token.setMaxResult(0);
        token.setElasticQuery(filesQuery.build());
        SearchResultNodeRef result = searchService.search(token);
        stats.setNodeCount(result.getNodeCount());
        BoolQuery.Builder ccQuery = getUserStatsBaseQuery(publicStats);
        ccQuery.must(m -> m.term(t -> t.field("type").value("ccm:io")));

        ccQuery.must(m -> m.terms(t -> t
                .field("properties.ccm:commonlicense_key.keyword")
                .terms(ts -> ts.value(Arrays.asList(
                        FieldValue.of("CC_0"),
                        FieldValue.of("PDM"),
                        FieldValue.of("CC_BY"),
                        FieldValue.of("CC_BY_SA")
                )))
        ));

        token.setElasticQuery(ccQuery.build());
        result = searchService.search(token);
        stats.setNodeCountOER(result.getNodeCount());
        BoolQuery.Builder colQuery = getUserStatsBaseQuery(publicStats);
        colQuery.must(m -> m.term(t -> t.field("aspects").value("ccm:collection")));
        token.setElasticQuery(colQuery.build());
        result = searchService.search(token);
        stats.setCollectionCount(result.getNodeCount());
        return stats;
    }

    private BoolQuery.Builder getUserStatsBaseQuery(boolean publicStats) {
        BoolQuery.Builder bool = QueryBuilders.bool();
        if(publicStats) {
            bool.must(m -> m.term(t -> t.field("permissions.read").value(CCConstants.AUTHORITY_GROUP_EVERYONE)));
        }
        bool.must(m -> m.term(t -> t.field("properties.cm:creator.keyword").value(getAuthorityName())));
        bool.mustNot(mn -> mn.term(t -> t.field("aspects").value("ccm:collection_io_reference")));
        bool.mustNot(mn -> mn.term(t -> t.field("aspects").value("ccm:io_childobject")));
        return bool;
    }

    private org.alfresco.service.cmr.repository.NodeRef getAvatarNode() {
		Serializable cache = PersonCache.get(getAuthorityName(), PersonCache.AVATAR);
		if(cache == null) {
			List<ChildAssociationRef> refs = this.nodeService.getChildrenChildAssociationRef(getNodeId());
			for (ChildAssociationRef ref : refs) {
				if (ref.getTypeQName().equals(QName.createQName(CCConstants.ASSOC_USER_PREFERENCEIMAGE))) {
					PersonCache.put(getAuthorityName(), PersonCache.AVATAR, ref.getChildRef());
					return ref.getChildRef();
				}
    }
			PersonCache.put(getAuthorityName(), PersonCache.AVATAR, PersonCache.NULL_NODEREF);
			return null;
		} else if(cache.equals(PersonCache.NULL_NODEREF)) {
			return null;
		} else {
			return (org.alfresco.service.cmr.repository.NodeRef) cache;
		}
	}

    public static String getAvatar(org.alfresco.service.cmr.repository.NodeRef avatarNode) {
        if (avatarNode == null || avatarNode.getId() == null) {
            return null;
        }
        try {
            return NodeServiceHelper.getPreview(avatarNode).getUrl();
        } catch (InvalidNodeRefException e) {
            // avatar node was deleted (e.g. via workspace/search) but is still referenced by a person / user cache
            Logger.getLogger(PersonDao.class).info("Avatar node " + avatarNode + " no longer exists");
            return null;
        }
    }

    public void removeAvatar() throws DAOException {
        throwIfNotAllowedToModify();
        try {
            org.alfresco.service.cmr.repository.NodeRef currentAvatar = getAvatarNode();
            if (currentAvatar != null) {
                try {
                    this.nodeService.removeNode(currentAvatar.getId(), getNodeId(), false);
                } catch (InvalidNodeRefException e) {
                    // cached avatar was already deleted elsewhere (e.g. via workspace/search), nothing left to remove
                    logger.info("Avatar node " + currentAvatar + " of " + getAuthorityName() + " no longer exists");
                }
				PersonCache.reset(getAuthorityName());
            }
        } catch (Throwable t) {
            throw DAOException.mapping(t);
        }
    }

    public void changeAvatar(InputStream is) throws DAOException {
        throwIfNotAllowedToModify();
        try {
            org.alfresco.service.cmr.repository.NodeRef currentAvatar = getAvatarNode();
            ImageTool.VerifyResult result = ImageTool.verifyAndPreprocessImage(is, ImageTool.MAX_THUMB_SIZE);
            String nodeId = null;
            if (currentAvatar != null) {
                nodeId = currentAvatar.getId();
                try {
                    NodeServiceHelper.setCreateVersion(nodeId, false);
                } catch (InvalidNodeRefException e) {
                    // cached avatar was deleted elsewhere (e.g. via workspace/search) without resetting the PersonCache, create a new one
                    logger.info("Avatar node " + currentAvatar + " of " + getAuthorityName() + " no longer exists, creating a new one");
                    PersonCache.reset(getAuthorityName());
                    nodeId = null;
                }
            }
            if (nodeId == null) {
                nodeId = this.nodeService.createNode(getNodeId(), CCConstants.CCM_TYPE_IO, new HashMap<>(), CCConstants.ASSOC_USER_PREFERENCEIMAGE);
                this.baseClient.createAssociation(getNodeId(), nodeId, CCConstants.ASSOC_USER_AVATAR);
                NodeServiceHelper.setCreateVersion(nodeId, false);
            }
            nodeService.writeContent(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId, result.getInputStream(), result.getMediaType().toString(), null, CCConstants.CM_PROP_CONTENT);
            this.nodeService.setPermissions(nodeId, CCConstants.AUTHORITY_GROUP_EVERYONE, new String[]{CCConstants.PERMISSION_CONSUMER}, true);
		    PersonCache.reset(getAuthorityName());
        } catch (Throwable t) {
            throw DAOException.mapping(t);
        }
    }

    public UserSimple asPersonSimple(boolean resolveOrganizations) {
        return asPersonSimple(resolveOrganizations, true);
    }
    public UserSimple asPersonSimple(boolean resolveOrganizations, boolean resolveHomeFolder) {
        UserSimple data = new UserSimple();
        data.setAuthorityName(getAuthorityName());
        data.setAuthorityType(Authority.Type.USER);
        data.setUserName(getUserName());
        data.setProfile(getProfile());
        data.setStatus(getStatus());
        if (isCurrentUserOrAdmin()) {
            data.setProperties(getProperties());
        }
        if (resolveOrganizations) {
            data.setOrganizations(OrganizationDao.mapOrganizations(getParentOrganizations()));
        }
        if (isCurrentUserOrAdmin() && resolveHomeFolder) {
            NodeRef homeDir = new NodeRef();
            homeDir.setRepo(repoDao.getId());
            homeDir.setId(getHomeFolder());
        }
        return data;
    }

    public UserRender asPersonRender() {
        org.edu_sharing.service.authority.AuthorityService service = AuthorityServiceFactory.getInstance().getService(ApplicationInfoList.getHomeRepository().getAppId());
        UserRender data = new UserRender();
        data.setGuest(authorityService.isGuest());
        data.setAuthorityName(getAuthorityName());
        data.setAuthorityType(Authority.Type.USER);
        data.setUserName(getUserName());
        data.setProfile(getProfile());
        data.setPrimaryAffiliation((String) userInfo.get(CCConstants.CM_PROP_PERSON_EDU_SCHOOL_PRIMARY_AFFILIATION));
        data.setRemoteRoles(CheckedCast.toListOf(userInfo.get(CCConstants.PROP_USER_ESREMOTEROLES), String.class));
        return data;
    }

    public String getId() {
        return getNodeId();
    }

    public String getAuthorityName() {

        return getUserName();
    }

    public String getUserName() {
        return (String) this.userInfo.get(CCConstants.CM_PROP_PERSON_USERNAME);
    }

    public String getFirstName() {

        return (String) this.userInfo.get(CCConstants.CM_PROP_PERSON_FIRSTNAME);
    }

    public String[] getType() {
		if(!LightbendConfigLoader.get().getBoolean("repository.users.inheritTypes")) {
			return new String[0];
		}
		return AuthenticationUtil.runAsSystem(() ->  {
            PersonCache.get(getAuthorityName(), PersonCache.TYPE);
            if (PersonCache.contains(getAuthorityName(), PersonCache.TYPE)) {
                return (String[]) PersonCache.get(getAuthorityName(), PersonCache.TYPE);
            }
            Set<String> types = new HashSet<>();
            Set<String> groups = authorityService.getMemberships(getAuthorityName());
            for(String group : groups) {
                try {
                    org.alfresco.service.cmr.repository.NodeRef groupRef = authorityService.getAuthorityNodeRef(group);
                    if(groupRef != null) {
                        String type = (String) NodeServiceHelper.getPropertyNative(groupRef, CCConstants.CCM_PROP_GROUPEXTENSION_GROUPTYPE);
                        if (type != null) {
                            types.add(type);
                        }
                    }
                }catch(Throwable t) {}
            }
            String[] typesArray = types.toArray(new String[0]);
            PersonCache.put(getAuthorityName(), PersonCache.TYPE, typesArray);
            return typesArray;
        });
    }

    public String getLastName() {

        return (String) this.userInfo.get(CCConstants.CM_PROP_PERSON_LASTNAME);
    }

    public String getEmail() {

        return (String) this.userInfo.get(CCConstants.CM_PROP_PERSON_EMAIL);
    }

    public String getAbout() {
        return (String) this.userInfo.get(CCConstants.CM_PROP_PERSON_ABOUT);
    }

    public String getPrimaryAffiliation() {
        return (String) this.userInfo.get(CCConstants.CM_PROP_PERSON_EDU_SCHOOL_PRIMARY_AFFILIATION);
    }

    public String[] getSkills() {
        List<String> skills = CheckedCast.toListOf(this.userInfo.get(CCConstants.CM_PROP_PERSON_SKILLS), String.class);
        if (skills != null) {
            return skills.toArray(new String[0]);
        }
        return null;
    }

    public String getHomeFolder() {
        if (this.homeFolderId == null) {
            try {
                this.homeFolderId = baseClient.getHomeFolderID(getUserName());
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        return this.homeFolderId;
    }

    public String getPreferences() {
        return (String) this.userInfo.get(CCConstants.CCM_PROP_PERSON_PREFERENCES);
    }

    public void setPreferences(String preferences) throws Exception {
        // validate json
        new JSONObject(preferences);
        Map<String, Object> newUserInfo = new HashMap<>();
        newUserInfo.put(CCConstants.PROP_USERNAME, getUserName());
        newUserInfo.put(CCConstants.CCM_PROP_PERSON_PREFERENCES, preferences);
        ((MCAlfrescoAPIClient) this.baseClient).updateUser(newUserInfo);
    }

    /**
     * retrieve All property for ProfileSetting from alfresco db
     *
     * @return object of ProfileSettings
     */
    public ProfileSettings getProfileSettings() {
        ProfileSettings profileSettings = new ProfileSettings();
        // fallback to true: because otherwise it will break previous behaviour
        profileSettings.setShowEmail(
                (!this.userInfo.containsKey(CCConstants.CCM_PROP_PERSON_SHOW_EMAIL) || (boolean) this.userInfo.get(CCConstants.CCM_PROP_PERSON_SHOW_EMAIL))
        );
        return profileSettings;
    }

    /**
     * set value into alfresco database
     *if(avatar==null)
     * @param profileSettings (Object)
     */
    public void setProfileSettings(ProfileSettings profileSettings) throws Exception {
        Map<String, Object> newUserInfo = new HashMap<>();
        newUserInfo.put(CCConstants.PROP_USERNAME, getUserName());
        newUserInfo.put(CCConstants.CCM_PROP_PERSON_SHOW_EMAIL, profileSettings.isShowEmail());
        ((MCAlfrescoAPIClient) this.baseClient).updateUser(newUserInfo);
    }

    public void addNodeList(String list, String nodeId) throws Exception {
        EduSharingLockHelper.runSingleton(PersonDao.class, this.getAuthorityName() + "_nodeList", () -> {
            // Simply check if node is valid
            NodeDao node = NodeDao.getNode(this.repoDao, nodeId);
            if (node.isDirectory())
                throw new IllegalArgumentException("The node " + nodeId + " is a directory. Only files are allowed for this list");
            String data = getCurrentNodeListJson();
            JSONObject json = new JSONObject();
            if (data != null)
                json = new JSONObject(data);

            JSONArray array = null;
            if (json.has(list))
                array = json.getJSONArray(list);
            List<JSONObject> nodes = new ArrayList<>();
            if (array != null) {
                for (int i = 0; i < array.length(); i++) {
                    if (array.getJSONObject(i).getString("id").equals(nodeId)) {
                        throw new DAODuplicateNodeException(new Exception("Node is already in list"), nodeId);
                    }
                    nodes.add(array.getJSONObject(i));
                }
            }
            JSONObject object = new JSONObject();
            object.put("id", nodeId);
            object.put("dateAdded", System.currentTimeMillis());
            nodes.add(object);
            json.put(list, new JSONArray(nodes));
            updateNodeList(json);
            return null;
        });
    }

    public List<NodeRef> getNodeList(String list) throws Exception {
        String data = getCurrentNodeListJson();
        if (data == null)
            return null;
        JSONObject json = new JSONObject(data);
        if (!json.has(list))
            return null;
        JSONArray array = json.getJSONArray(list);
        List<NodeRef> result = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            String nodeId = array.getJSONObject(i).getString("id");
            try {
                // causes invalid nodes to fire throwable -> delete them
                NodeDao.getNode(this.repoDao, nodeId);
                result.add(new NodeRef(this.repoDao.getId(), nodeId));
            } catch (Throwable t) {
                removeNodeList(list, nodeId);
            }
        }
        return result;
    }

    private String getCurrentNodeListJson() throws Exception {
        org.edu_sharing.service.authority.AuthorityService service = AuthorityServiceFactory.getInstance().getService(ApplicationInfoList.getHomeRepository().getAppId());
        HttpSession session = Context.getCurrentInstance().getRequest().getSession();
        String data;
        if (service.isGuest()) {
            data = (String) session.getAttribute(CCConstants.CCM_PROP_PERSON_NODE_LISTS);
        } else {
            data = (String) AuthorityServiceFactory.getInstance().getLocalService().getAuthorityProperty(this.getUserName(), CCConstants.CCM_PROP_PERSON_NODE_LISTS);
        }
        return data;
    }

    public void removeNodeList(String list, String nodeId) throws Exception {
        EduSharingLockHelper.runSingleton(PersonDao.class, this.getAuthorityName() + "_nodeList", () -> {
            try {
                String data = getCurrentNodeListJson();
                if (data == null)
                    throw new IllegalArgumentException("Node list not found: " + list);
                JSONObject json = new JSONObject(data);
                if (!json.has(list))
                    throw new IllegalArgumentException("Node list not found: " + list);
                JSONArray array = json.getJSONArray(list);
                boolean found = false;
                List<JSONObject> result = new ArrayList<>();
                for (int i = 0; i < array.length(); i++) {
                    if (array.getJSONObject(i).getString("id").equals(nodeId)) {
                        found = true;
                    } else
                        result.add(array.getJSONObject(i));
                }
                if (!found)
                    throw new IllegalArgumentException("Node not found in list: " + nodeId);
                json.put(list, new JSONArray(result));
                updateNodeList(json);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            return null;
        });
    }

    private void updateNodeList(JSONObject json) throws Exception {
        org.edu_sharing.service.authority.AuthorityService service = AuthorityServiceFactory.getInstance().getService(ApplicationInfoList.getHomeRepository().getAppId());
        HttpSession session = Context.getCurrentInstance().getRequest().getSession();
        if (service.isGuest()) {
            session.setAttribute(CCConstants.CCM_PROP_PERSON_NODE_LISTS, json.toString());
        } else {
            AuthorityServiceFactory.getInstance().getLocalService().setAuthorityProperty(this.getUserName(), CCConstants.CCM_PROP_PERSON_NODE_LISTS, json.toString());
        }
    }

    public void setStatus(PersonLifecycleService.PersonStatus status, boolean notifyMail) throws DAOValidationException {
		if (!AuthorityServiceFactory.getInstance().getLocalService().isGlobalAdmin()) {
			throw new NotAnAdminException();
		}
        if (getAuthorityName().equals(ApplicationInfoList.getHomeRepository().getUsername())) {
            throw new DAOValidationException(
                    new Exception("Method not allowed for the primary admin")
            );
        }
        String oldStatus = (String) userInfo.get(CCConstants.CM_PROP_PERSON_ESPERSONSTATUS);
		if(!Objects.equals(status.name(), oldStatus)) {
            NodeServiceFactory.getInstance().getLocalService().setProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), getNodeId(), CCConstants.CM_PROP_PERSON_ESPERSONSTATUS, status.name(), false);
            NodeServiceFactory.getInstance().getLocalService().setProperty(StoreRef.PROTOCOL_WORKSPACE, StoreRef.STORE_REF_WORKSPACE_SPACESSTORE.getIdentifier(), getNodeId(), CCConstants.CM_PROP_PERSON_ESPERSONSTATUSDATE, new Date(), false);
        if (notifyMail) {
            NotificationServiceFactory.getInstance().getLocalService()
                    .notifyPersonStatusChanged(
                            (String) userInfo.get(CCConstants.CM_PROP_PERSON_EMAIL),
                            getFirstName(),
                            getLastName(),
                            oldStatus,
                            status.name());
        }
    }
	}

    public static void setStatus(List<String> persons, PersonLifecycleService.PersonStatus status, boolean notifyMail){
        if(!AuthorityServiceHelper.isAdmin()){
            throw new DAOValidationException(
                    new Exception("admin rights required!")
            );
        }

        ApplicationContext applicationContext = AlfAppContextGate.getApplicationContext();
        org.alfresco.service.cmr.repository.NodeService nodeService = (org.alfresco.service.cmr.repository.NodeService) applicationContext.getBean("alfrescoDefaultDbNodeService");

        Map<org.alfresco.service.cmr.repository.NodeRef,String> oldStatusMap = new MCAlfrescoAPIClient().doInTransaction(() -> {
            Map<org.alfresco.service.cmr.repository.NodeRef,String> currentStatus = new HashMap<>();
            persons.forEach(person -> {
                if(person.equals(ApplicationInfoList.getHomeRepository().getUsername())) {
                    throw new DAOValidationException(
                            new Exception("Method not allowed to change status of the primary admin")
                    );
                }
                org.alfresco.service.cmr.repository.NodeRef authorityNodeRef = AuthorityServiceHelper.getAuthorityNodeRef(person);
                if(notifyMail){
                    currentStatus.put(authorityNodeRef, (String)nodeService.getProperty(authorityNodeRef,QName.createQName(CCConstants.CM_PROP_PERSON_ESPERSONSTATUS)));
                }

                nodeService.setProperty(authorityNodeRef,QName.createQName(CCConstants.CM_PROP_PERSON_ESPERSONSTATUS),status.name());
                nodeService.setProperty(authorityNodeRef,QName.createQName(CCConstants.CM_PROP_PERSON_ESPERSONSTATUSDATE),new Date());
            });
            return currentStatus;
        });

        if(notifyMail){
            oldStatusMap.forEach((nodeRef, oldStatus) -> {
                String email = (String)nodeService.getProperty(nodeRef, ContentModel.PROP_EMAIL);
                String lastName = (String)nodeService.getProperty(nodeRef, ContentModel.PROP_LASTNAME);
                String firstName = (String)nodeService.getProperty(nodeRef, ContentModel.PROP_FIRSTNAME);;
                if(email != null && !email.isEmpty()) {
                    NotificationServiceFactory.getInstance().getLocalService()
                            .notifyPersonStatusChanged(
                                    email,
                                    firstName,
                                    lastName,
                                    oldStatus,
                                    status.name());
                }
            });
        }
    }

    public String generate2FaCode() {
        if (Objects.equals(userInfo.get(CCConstants.PROP_USER_ESSSOTYPE), "shibboleth")) {
            throw new AccessDeniedException("External managed users can't activate 2fa. Please contact your system administrator.");
        }

        return authorityService.generate2FaCode(getUserName());
    }

    public boolean get2FaStatus() {
        return authorityService.is2FaActive(getUserName());
    }

    public void activate2Fa(int code) {
        if (Objects.equals(userInfo.get(CCConstants.PROP_USER_ESSSOTYPE), "shibboleth")) {
            throw new AccessDeniedException("External managed users can't activate 2fa. Please contact your system administrator.");
        }

        authorityService.activate2Fa(getUserName(), code);
    }

    public void deactivate2Fa() {
        if (Objects.equals(userInfo.get(CCConstants.PROP_USER_ESSSOTYPE), "shibboleth")) {
            throw new AccessDeniedException("External managed users can't deactivate 2fa. Please contact your system administrator.");
        }

        authorityService.deactivate2Fa(getUserName());
    }

    public QRCode2Fa getQRCode() {
        if (Objects.equals(userInfo.get(CCConstants.PROP_USER_ESSSOTYPE), "shibboleth")) {
            throw new AccessDeniedException("External managed users can't get a QR code. Please contact your system administrator.");
        }

        return authorityService.generate2FaQRCode(getUserName());
    }

    public void requestDataProtectionExport(){
        assertDataProtectionEnabled();
        dataProtectionService.requestDataProtectionExport(getUserName());
    }

    public String getDataProtectionNode(){
        assertDataProtectionEnabled();
        return dataProtectionService.getDataProtectionNode(getUserName());
    }

    private static void assertDataProtectionEnabled() {
        if (ApplicationContextFactory.getApplicationContext()
                .getBeanProvider(FeatureInfoDataProtectionService.class).getIfAvailable() == null) {
            throw new UnsupportedOperationException("dataprotection feature is not enabled");
        }
    }

    public DashboardShortcutEntry[] getDashboardShortcuts() throws Exception {
        return dashboardConfigService.getDashboardShortcuts(getUserName())
                .stream()
                .map(x -> {
                    if (x instanceof DashboardShortcut.DefaultDashboardShortcut) {
                        DashboardShortcut.DefaultDashboardShortcut defaultDashboardShortcut = (DashboardShortcut.DefaultDashboardShortcut) x;
                        return new DashboardShortcutEntry.DefaultDashboardShortcutEntry(
                                defaultDashboardShortcut.getId(),
                                x.getTitle());
                    } else if (x instanceof DashboardShortcut.RefDashboardShortcut) {
                        DashboardShortcut.RefDashboardShortcut refDashboardShortcut = (DashboardShortcut.RefDashboardShortcut) x;
                        return new DashboardShortcutEntry.RefDashboardShortcutEntry(
                                refDashboardShortcut.getTitle(),
                                NodeDao.getAsNodeSimple(new org.alfresco.service.cmr.repository.NodeRef(refDashboardShortcut.getRef()))
                        );
                    } else {
                        throw new NotImplementedException("Unknown dashboard shortcut type: " + x.getClass().getName());
                    }
                })
                .toArray(DashboardShortcutEntry[]::new);


    }


    public void setDashboardShortcuts(List<DashboardShortcut> shortcuts) {
        dashboardConfigService.setDashboardShortcuts(getUserName(), shortcuts);
    }

    public void deleteDashboardShortcuts() {
        dashboardConfigService.setDashboardShortcuts(getUserName(), null);
    }

    @NotNull
    public static Authority getDummyAuthority(String authorityName) {
        if (authorityName.startsWith(PermissionService.GROUP_PREFIX)) {
            Group groupObj = new Group();
            groupObj.setAuthorityName(authorityName);
            groupObj.setAuthorityType(Authority.Type.GROUP);
            return groupObj;
        } else {
            User userObj = new User();
            userObj.setAuthorityName(authorityName);
            userObj.setAuthorityType(Authority.Type.USER);
            return userObj;
        }
    }
}
