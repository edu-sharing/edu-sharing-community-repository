export class RestConstants {
    public static USERHOME = '-userhome-';
    public static TOPIC_PAGE_TEMPLATES = '-topic_page_templates-';
    public static DUPLICATE_NODE_RESPONSE = 409;
    public static HTTP_UNAUTHORIZED = 401;
    public static HTTP_FORBIDDEN = 403;
    public static HTTP_NOT_FOUND = 404;
    // use not the maximum int value to prevent overflows in repository
    public static COUNT_UNLIMITED = 1247483647;

    public static DEFAULT_COLLECTION_COLORS: string[] = [
        '#975B5D',
        '#692426',
        '#E6B247',
        '#A89B39',
        '#699761',
        '#32662A',
        '#60998F',
        '#29685C',
        '#759CB7',
        '#537997',
        '#976097',
        '#692869',
    ];
    public static PLUGIN_KAFKA_NOTIFICATION = 'kafka-notification-plugin';
    public static PLUGIN_MONGO = 'mongo-plugin';
    public static PLUGIN_RENDERING_SERVICE_2 = 'rendering-service-2';
    public static METADATASET_DEFAULT_ID = 'default';
    public static SUGGESTION_DESCRIPTION_METHODOLOGY = 'METHODOLOGY';
    public static NODE_COUNT_LIMIT_EXCEEDED_EXCEPTION = 'DAONodeCountLimitExceededException';
    public static COLLECTIONSCOPE_MY = 'MY';
    public static COLLECTIONSCOPE_ORGA = 'EDU_GROUPS';
    public static COLLECTIONSCOPE_ALL = 'EDU_ALL';
    public static COLLECTIONSCOPE_RECENT = 'RECENT';
    public static COLLECTIONSCOPE_CUSTOM = 'CUSTOM';
    public static COLLECTIONSCOPE_CUSTOM_PUBLIC = 'CUSTOM_PUBLIC';
    public static COLLECTIONSCOPE_TYPE_EDITORIAL = 'TYPE_EDITORIAL';
    public static COLLECTIONSCOPE_TYPE_MEDIA_CENTER = 'TYPE_MEDIA_CENTER';
    public static COLLECTIONTYPE_DEFAULT = 'default';
    public static COLLECTIONTYPE_EDITORIAL = 'EDITORIAL';
    public static COLLECTIONTYPE_CURRICULUM = 'CURRICULUM';
    public static COLLECTIONTYPE_MEDIA_CENTER = 'MEDIA_CENTER';
    public static ALL = '-all-';
    public static SAFE_SCOPE = 'safe';
    public static CCM_PROP_COLLECTION_SUBCOLLECTION_ORDER_MODE =
        'ccm:collectionsubcollectionordermode';
    /** compendial text of a collection (markdown, single value) */
    public static CCM_PROP_COLLECTION_COMPENDIUM_TEXT = 'ccm:collection_compendium_text';
    public static CCM_PROP_COLLECTION_SPEAKING = 'ccm:collection_speaking';
    public static CCM_PROP_EDUCATIONALCONTEXT = 'ccm:educationalcontext';
    public static CCM_PROP_TAXONID = 'ccm:taxonid';
    public static LICENSE_URLS = {
        CC_BY_ABOUT: 'https://creativecommons.org/licenses/?lang=de',
        CC_BY: 'https://creativecommons.org/licenses/by/#version/legalcode.de',
        CC_BY_ND: 'https://creativecommons.org/licenses/by-nd/#version/legalcode.de',
        CC_BY_SA: 'https://creativecommons.org/licenses/by-sa/#version/legalcode.de',
        CC_BY_NC: 'https://creativecommons.org/licenses/by-nc/#version/legalcode.de',
        CC_BY_NC_ND: 'https://creativecommons.org/licenses/by-nc-nd/#version/legalcode.de',
        CC_BY_NC_SA: 'https://creativecommons.org/licenses/by-nc-sa/#version/legalcode.de',
        CC_0: 'https://creativecommons.org/publicdomain/zero/1.0/legalcode',
        PDM: 'https://creativecommons.org/choose/mark/',
    };
    public static CCM_ASPECT_COLLECTION = 'ccm:collection';
    public static CCM_ASPECT_IO_REFERENCE = 'ccm:collection_io_reference';
    public static CCM_ASPECT_PUBLISHED = 'ccm:published';
    public static CCM_ASPECT_REVOKED = 'ccm:revoked';
    public static CCM_ASPECT_TOOL_DEFINITION = 'ccm:tool_definition';
    public static CCM_ASPECT_TOOL_OBJECT = 'ccm:tool_object';
    public static CCM_ASPECT_TOOL_INSTANCE_LINK = 'ccm:tool_instance_link';
    public static CCM_ASPECT_METADATA_PRESETTING = 'ccm:metadataPresetting';
    public static CCM_ASPECT_MAP_REF = 'ccm:map_ref';
    public static CCM_ASPECT_LOMREPLICATION = 'ccm:lomreplication';
    public static CCM_ASPECT_CCLOM_GENERAL = 'cclom:general';
    public static CCM_ASPECT_IO_CHILDOBJECT = 'ccm:io_childobject';
    public static CCM_ASPECT_REMOTEREPOSITORY = 'ccm:remoterepository';
    public static CCM_ASPECT_LTITOOL_NODE = 'ccm:ltitool_node';
    public static CCM_ASSOC_CHILDIO = 'ccm:childio';

    public static CCM_TYPE_TOOLPERMISSION = 'ccm:toolpermission';
    public static CCM_TYPE_REMOTEOBJECT = 'ccm:remoteobject';
    public static CCM_TYPE_TOOL_INSTANCE = 'ccm:tool_instance';
    public static CCM_TYPE_SAVED_SEARCH = 'ccm:saved_search';

    public static PERMISSION_OWNER = 'Owner';
    public static PERMISSION_COLLABORATOR = 'Collaborator';
    public static PERMISSION_DOWNLOAD_CONTENT = 'DownloadContent';
    public static PERMISSION_COORDINATOR = 'Coordinator';
    public static PERMISSION_ALL = 'All';
    public static PERMISSION_WRITE = 'Write';
    public static PERMISSION_DELETE = 'Delete';
    public static PERMISSION_FEEDBACK = 'Feedback'; // Giving feedback for collections
    public static PERMISSION_RATE = 'Rate';

    public static CONTENT_QUOTA_EXCEPTION = 'DAOQuotaException';
    public static NODE_COUNT_QUOTA_EXCEPTION = 'DAONodeCountQuotaException';
    public static CONTENT_VIRUS_SCAN_FAILED_EXCEPTION = 'DAOVirusScanFailedException';
    public static CONTENT_VIRUS_EXCEPTION = 'DAOVirusDetectedException';
    public static CONTENT_MIMETYPE_VERIFICATION_EXCEPTION = 'DAOMimetypeVerificationException';
    public static CONTENT_NODE_FILE_SIZE_EXCEEDED_EXCEPTION = 'DAONodeFileSizeExceededException';
    public static CONTENT_FILE_EXTENSION_VERIFICATION_EXCEPTION =
        'DAOFileExtensionVerificationException';
    public static CONTENT_ACTIVE_CONTENT_VERIFICATION_EXCEPTION =
        'DAOActiveContentVerificationException';

    public static TOOLPERMISSION_INVITE = 'TOOLPERMISSION_INVITE';
    public static TOOLPERMISSION_INVITE_TIMEBASED = 'TOOLPERMISSION_INVITE_TIMEBASED';
    public static TOOLPERMISSION_INVITE_STREAM = 'TOOLPERMISSION_INVITE_STREAM';
    public static TOOLPERMISSION_INVITE_LINK = 'TOOLPERMISSION_INVITE_LINK';
    public static TOOLPERMISSION_INVITE_SHARE = 'TOOLPERMISSION_INVITE_SHARE';
    public static TOOLPERMISSION_INVITE_HISTORY = 'TOOLPERMISSION_INVITE_HISTORY';
    public static TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH = 'TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH';
    public static TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SHARE =
        'TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SHARE';
    public static TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_FUZZY =
        'TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_FUZZY';
    public static TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SAFE =
        'TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SAFE';
    public static TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SHARE_SAFE =
        'TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SHARE_SAFE';
    public static TOOLPERMISSION_CONFIDENTAL = 'TOOLPERMISSION_CONFIDENTAL';
    public static TOOLPERMISSION_INVITE_SAFE = 'TOOLPERMISSION_INVITE_SAFE';
    public static TOOLPERMISSION_INVITE_SHARE_SAFE = 'TOOLPERMISSION_INVITE_SHARE_SAFE';
    public static TOOLPERMISSION_INVITE_ALLAUTHORITIES = 'TOOLPERMISSION_INVITE_ALLAUTHORITIES';
    public static TOOLPERMISSION_COMMENT_WRITE = 'TOOLPERMISSION_COMMENT_WRITE';
    public static TOOLPERMISSION_LICENSE = 'TOOLPERMISSION_LICENSE';
    public static TOOLPERMISSION_WORKSPACE = 'TOOLPERMISSION_WORKSPACE';
    public static TOOLPERMISSION_CREATE_ELEMENTS_FOLDERS = 'TOOLPERMISSION_CREATE_ELEMENTS_FOLDERS';
    public static TOOLPERMISSION_CREATE_ELEMENTS_ASSIGNMENTS =
        'TOOLPERMISSION_CREATE_ELEMENTS_ASSIGNMENTS';
    public static TOOLPERMISSION_CREATE_ELEMENTS_FILES = 'TOOLPERMISSION_CREATE_ELEMENTS_FILES';
    public static TOOLPERMISSION_CREATE_ELEMENTS_COLLECTIONS =
        'TOOLPERMISSION_CREATE_ELEMENTS_COLLECTIONS';
    public static TOOLPERMISSION_UNCHECKEDCONTENT = 'TOOLPERMISSION_UNCHECKEDCONTENT';
    public static TOOLPERMISSION_COLLECTION_CHANGE_OWNER = 'TOOLPERMISSION_COLLECTION_CHANGE_OWNER';
    public static TOOLPERMISSION_COLLECTION_EDITORIAL = 'TOOLPERMISSION_COLLECTION_EDITORIAL';
    public static TOOLPERMISSION_EDITORIAL_SUGGESTIONS = 'TOOLPERMISSION_EDITORIAL_SUGGESTIONS';
    public static TOOLPERMISSION_COLLECTION_CURRICULUM = 'TOOLPERMISSION_COLLECTION_CURRICULUM';
    public static TOOLPERMISSION_METADATA_METHODOLOGY = 'TOOLPERMISSION_METADATA_METHODOLOGY';
    public static TOOLPERMISSION_COLLECTION_PINNING = 'TOOLPERMISSION_COLLECTION_PINNING';
    public static TOOLPERMISSION_ADD_TO_PUBLIC_COLLECTION =
        'TOOLPERMISSION_ADD_TO_PUBLIC_COLLECTION';
    public static TOOLPERMISSION_COLLECTION_FEEDBACK = 'TOOLPERMISSION_COLLECTION_FEEDBACK';
    public static TOOLPERMISSION_MATERIAL_FEEDBACK = 'TOOLPERMISSION_MATERIAL_FEEDBACK';
    public static TOOLPERMISSION_USAGE_STATISTIC = 'TOOLPERMISSION_USAGE_STATISTIC';
    public static TOOLPERMISSION_MEDIACENTER_MANAGE = 'TOOLPERMISSION_MEDIACENTER_MANAGE';
    public static TOOLPERMISSION_HANDLESERVICE = 'TOOLPERMISSION_HANDLESERVICE';
    public static TOOLPERMISSION_PUBLISH_COPY = 'TOOLPERMISSION_PUBLISH_COPY';
    public static TOOLPERMISSION_CREATE_MAP_LINK = 'TOOLPERMISSION_CREATE_MAP_LINK';
    public static TOOLPERMISSION_GLOBAL_STATISTICS_USER = 'TOOLPERMISSION_GLOBAL_STATISTICS_USER';
    public static TOOLPERMISSION_GLOBAL_STATISTICS_NODES = 'TOOLPERMISSION_GLOBAL_STATISTICS_NODES';
    public static TOOLPERMISSION_SELECTIVE_STATISTICS_NODES =
        'TOOLPERMISSION_SELECTIVE_STATISTICS_NODES';
    public static TOOLPERMISSION_USER_STATISTICS_NODES = 'TOOLPERMISSION_USER_STATISTICS_NODES';
    public static TOOLPERMISSION_ORGANIZATION_STATISTICS_NODES =
        'TOOLPERMISSION_ORGANIZATION_STATISTICS_NODES';
    public static TOOLPERMISSION_CONNECTOR_PREFIX = 'TOOLPERMISSION_CONNECTOR_';
    public static TOOLPERMISSION_REPOSITORY_PREFIX = 'TOOLPERMISSION_REPOSITORY_';
    public static TOOLPERMISSION_VIDEO_AUDIO_CUT = 'TOOLPERMISSION_VIDEO_AUDIO_CUT';
    public static TOOLPERMISSION_RATE_READ = 'TOOLPERMISSION_RATE_READ';
    public static TOOLPERMISSION_RATE_WRITE = 'TOOLPERMISSION_RATE_WRITE';
    public static TOOLPERMISSION_SUGGESTION_READ = 'TOOLPERMISSION_SUGGESTION_READ';
    public static TOOLPERMISSION_SUGGESTION_WRITE = 'TOOLPERMISSION_SUGGESTION_WRITE';
    public static TOOLPERMISSION_SIGNUP_GROUP = 'TOOLPERMISSION_SIGNUP_GROUP';
    public static TOOLPERMISSION_COLLECTION_PROPOSAL = 'TOOLPERMISSION_COLLECTION_PROPOSAL';
    public static TOOLPERMISSION_MANAGE_RELATIONS = 'TOOLPERMISSION_MANAGE_RELATIONS';
    public static TOOLPERMISSION_BAPI = 'TOOLPERMISSION_BAPI';
    public static TOOLPERMISSION_MCP = 'TOOLPERMISSION_MCP';
    public static TOOLPERMISSION_MCP_WRITE = 'TOOLPERMISSION_MCP_WRITE';
    public static TOOLPERMISSION_MANAGE_QA = 'TOOLPERMISSION_MANAGE_QA';
    public static TOOLPERMISSION_MANAGE_CONTRIBUTORS = 'TOOLPERMISSION_MANAGE_CONTRIBUTORS';
    public static TOOLPERMISSION_SCOPE_WRITE = 'TOOLPERMISSION_SCOPE_WRITE';
    public static TOOLPERMISSION_CONTROL_RESTRICTED_ACCESS =
        'TOOLPERMISSION_CONTROL_RESTRICTED_ACCESS';
    public static CCM_PROP_IMPORT_BLOCKED = 'ccm:importblocked';
    public static CCM_PROP_PAGE_CONFIG_REF: string = 'ccm:page_config_ref';
    public static CCM_PROP_PAGE_CONFIG_PROPAGATE_REF: string = 'ccm:page_config_propagate_ref';
    public static CCM_PROP_PAGE_CONFIG_PROPAGATE_STOP: string = 'ccm:page_config_propagate_stop';
    public static CCM_PROP_LICENSE = 'ccm:commonlicense_key';
    public static CCM_PROP_WF_RECEIVER = 'ccm:wf_receiver';
    public static CCM_PROP_WF_STATUS = 'ccm:wf_status';
    public static CCM_PROP_WF_INSTRUCTIONS = 'ccm:wf_instructions';
    public static CCM_PROP_WF_PROTOCOL = 'ccm:wf_protocol';
    public static CCM_PROP_REPLICATIONSOURCE = 'ccm:replicationsource';
    public static CM_PROP_ESSSOTYPE = 'cm:esssotype';
    public static SSO_TYPE_Shibboleth = 'shibboleth';
    public static CCM_PROP_REPLICATIONMODIFIED = 'ccm:replicationmodified';
    public static CCM_PROP_REPLICATIONSOURCETIMESTAMP = 'ccm:replicationsourcetimestamp';
    public static CCM_PROP_EDUSCOPENAME = 'ccm:eduscopename';
    public static CM_MODIFIED_DATE = 'cm:modified';
    public static CCM_PROP_REPLICATIONSOURCEID = 'ccm:replicationsourceid';
    public static STATUS_CODE_OK = 'OK';
    public static STATUS_CODE_PREVIOUS_SESSION_REQUIRED = 'PREVIOUS_SESSION_REQUIRED';
    public static STATUS_CODE_PREVIOUS_USER_WRONG = 'PREVIOUS_USER_WRONG';
    public static STATUS_CODE_PASSWORD_EXPIRED = 'PASSWORD_EXPIRED';
    public static STATUS_CODE_PERSON_BLOCKED = 'PERSON_BLOCKED';
    public static STATUS_CODE_2FA = '2FA';
    public static CM_PROP_METADATASET_EDU_METADATASET = 'cm:edu_metadataset';
    public static CM_ARCHIVED_DATE = 'sys:archivedDate';
    public static CM_PROP_C_CREATED = 'cm:created';
    public static CM_CREATOR = 'cm:creator';
    public static CCM_PROP_IO_ORIGINAL = 'ccm:original';
    public static CCM_PROP_EDUCONTEXT_NAME = 'ccm:educontextname';
    public static EDUCONTEXT_DEFAULT = 'default';
    public static CCM_PROP_EAF_PRODUCTIONYEAR = 'ccm:eaf_productionyear';
    public static EXIF_PROP_DATE_TIME_ORIGINAL = 'exif:dateTimeOriginal';
    public static CCM_TYPE_COLLECTION_PROPOSAL = 'ccm:collection_proposal';
    public static CCM_PROP_COLLECTION_ORDERED_POSITION = 'ccm:collection_ordered_position';
    public static COLLECTION_ORDER_MODE_CUSTOM = 'custom';
    /** default search query of the mds */
    public static DEFAULT_QUERY_NAME = 'ngsearch';
    public static CM_NAME = 'cm:name';
    public static LOM_PROP_TITLE = 'cclom:title';
    public static CM_PROP_TITLE = 'cm:title';
    public static CCM_PROP_WIDTH = 'ccm:width';
    public static CCM_PROP_HEIGHT = 'ccm:height';
    public static CCM_PROP_EDITOR_TYPE = 'ccm:editorType';
    public static CCM_PROP_CCRESSOURCETYPE = 'ccm:ccressourcetype';
    public static CCM_PROP_CCRESSOURCESUBTYPE = 'ccm:ccresourcesubtype';
    public static CCM_PROP_CCRESSOURCEVERSION = 'ccm:ccressourceversion';
    public static CCM_PROP_PUBLISHED_ORIGINAL = 'ccm:published_original';
    public static CCM_PROP_MAPTYPE = 'ccm:maptype';
    public static CCM_PROP_CHILDOBJECT_ORDER = 'ccm:childobject_order';
    public static NODE_VERSION_CURRENT = '-1';
    public static ACCESS_ADD_CHILDREN = 'AddChildren';
    public static ACCESS_WRITE = 'Write';
    public static ACCESS_DELETE = 'Delete';
    public static ACCESS_CHANGE_PERMISSIONS = 'ChangePermissions';
    public static ACCESS_CONSUMER = 'Consumer';
    public static ACCESS_CC_PUBLISH = 'CCPublish';
    public static ACCESS_COMMENT = 'Comment';
    public static IMPLICIT_COLLECTION_PERMISSIONS = [RestConstants.ACCESS_CONSUMER];
    public static CM_PROP_ESUID = 'cm:esuid';
    public static CM_TYPE_CONTENT = 'cm:content';
    public static CM_TYPE_OBJECT = 'cm:cmobject';
    public static CM_TYPE_CONTAINER = 'cm:container';
    public static CM_TYPE_AUTHORITY_CONTAINER = 'cm:authorityContainer';
    public static CCM_TYPE_IO = 'ccm:io';
    public static CCM_TYPE_MAP = 'ccm:map';
    public static CM_TYPE_FOLDER = 'cm:folder';
    public static SYS_TYPE_CONTAINER = 'sys:container';
    public static SYS_NODE_UUID = 'sys:node-uuid';
    public static USER_NAME = 'userName';
    public static AUTHORITY_NAME = 'authorityName';
    public static AUTHORITY_DISPLAYNAME = 'displayName';
    public static AUTHORITY_GROUPTYPE = 'groupType';
    public static AUTHORITY_FIRSTNAME = 'firstName';
    public static AUTHORITY_LASTNAME = 'lastName';
    public static AUTHORITY_EMAIL = 'email';
    public static AUTHORITY_STATUS = 'status';
    public static REPOSITORY_TYPE_ALFRESCO = 'ALFRESCO';
    public static GROUP_ALFRESCO_ADMINISTRATORS = 'GROUP_ALFRESCO_ADMINISTRATORS';

    public static AUTHORITY_ROLE_OWNER = 'ROLE_OWNER';
    public static AUTHORITY_TYPE_USER = 'USER';
    public static AUTHORITY_TYPE_GROUP = 'GROUP';
    public static AUTHORITY_TYPE_OWNER = 'OWNER';
    public static AUTHORITY_TYPE_EVERYONE = 'EVERYONE';
    public static AUTHORITY_TYPE_UNKNOWN = 'UNKNOWN';
    public static AUTHORITY_EVERYONE = 'GROUP_EVERYONE';
    public static GROUP_TYPE_ADMINISTRATORS = 'ORG_ADMINISTRATORS';
    public static GROUP_TYPE_EDITORIAL = 'EDITORIAL';
    public static GROUP_TYPE_TEACHER = 'TEACHER';
    public static GROUP_TYPE_MEDIA_CENTER = 'MEDIA_CENTER';
    public static GROUP_TYPE_MEDIACENTER_PROXY = 'MEDIA_CENTER_PROXY';
    public static GROUP_TYPE_MEDIACENTER_ADMINISTRATORS = 'MEDIACENTER_ADMINISTRATORS';
    public static GROUP_TYPE_CLASS = 'CLASS';
    public static GROUP_TYPE_WORKING_GROUP = 'WORKING_GROUP';
    public static GROUP_TYPE_LESSON = 'LESSON';
    /** scope group (organization), created via the scope management only */
    public static GROUP_TYPE_SCOPE = 'SCOPE';
    /** inventory decision of a scope entry, mandatory field of every scope */
    public static CCM_PROP_EDITORIAL_INVENTORY = 'ccm:editorial_inventory';
    public static GROUP_TYPE_SCHOOL_NATIONAL = 'SCHOOL_NATIONAL';
    public static GROUP_TYPE_SCHOOL_MUNICIPAL = 'SCHOOL_MUNICIPAL';
    public static GROUP_TYPE_SCHOOL_PRIVATE = 'SCHOOL_PRIVATE';
    public static GROUP_TYPE_SCHOOL_NONE = 'SCHOOL_NONE';
    public static VALID_GROUP_TYPES = [
        null,
        RestConstants.GROUP_TYPE_ADMINISTRATORS,
        RestConstants.GROUP_TYPE_MEDIA_CENTER,
        RestConstants.GROUP_TYPE_MEDIACENTER_PROXY,
        RestConstants.GROUP_TYPE_MEDIACENTER_ADMINISTRATORS,
        RestConstants.GROUP_TYPE_EDITORIAL,
        RestConstants.GROUP_TYPE_TEACHER,
        RestConstants.GROUP_TYPE_CLASS,
        RestConstants.GROUP_TYPE_WORKING_GROUP,
        RestConstants.GROUP_TYPE_LESSON,
        RestConstants.GROUP_TYPE_SCHOOL_NONE,
    ];
    public static VALID_PERSON_STATUS_TYPES = ['active', 'blocked', 'todelete'];
    public static VALID_GROUP_TYPES_ORG = [
        null,
        RestConstants.GROUP_TYPE_EDITORIAL,
        RestConstants.GROUP_TYPE_SCHOOL_NATIONAL,
        RestConstants.GROUP_TYPE_SCHOOL_MUNICIPAL,
        RestConstants.GROUP_TYPE_SCHOOL_PRIVATE,
    ];

    public static getAuthorityEveryone() {
        return {
            authorityName: RestConstants.AUTHORITY_EVERYONE,
            authorityType: RestConstants.AUTHORITY_TYPE_EVERYONE,
        };
    }
    public static AUTHORITY_DELETED_USER = 'DELETED_USER';

    public static DATE_FIELDS = [
        RestConstants.CM_ARCHIVED_DATE,
        RestConstants.CM_MODIFIED_DATE,
        RestConstants.CM_PROP_C_CREATED,
        RestConstants.CCM_PROP_EAF_PRODUCTIONYEAR,
        RestConstants.EXIF_PROP_DATE_TIME_ORIGINAL,
        RestConstants.CCM_PROP_REPLICATIONMODIFIED,
    ];
    public static CONTRIBUTOR_ROLES_LIFECYCLE = [
        'author',
        'publisher',
        'unknown',
        'initiator',
        'terminator',
        'validator',
        'editor',
        'graphical_designer',
        'technical_implementer',
        'content_provider',
        'educational_validator',
        'script_writer',
        'instructional_designer',
        'subject_matter_expert',
        'sprecher',
        'darsteller',
    ];
    public static CONTRIBUTOR_ROLES_METADATA = ['creator', 'validator', 'provider'];

    public static CONTRIBUTOR_LIFECYCLE_PREFIX = 'ccm:lifecyclecontributer_';
    public static CONTRIBUTOR_METADATA_PREFIX = 'ccm:metadatacontributer_';
    public static getAllVCardFields() {
        let list = [];
        for (let role of RestConstants.CONTRIBUTOR_ROLES_LIFECYCLE) {
            list.push(RestConstants.CONTRIBUTOR_LIFECYCLE_PREFIX + role);
        }
        for (let role of RestConstants.CONTRIBUTOR_ROLES_METADATA) {
            list.push(RestConstants.CONTRIBUTOR_METADATA_PREFIX + role);
        }
        return list;
    }
}
export enum SearchSortModifiers {
    None = 'None',
    GranularityDate = 'GranularityDate',
}
