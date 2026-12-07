package org.edu_sharing.service.search;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.*;
import co.elastic.clients.elasticsearch._types.aggregations.*;
import co.elastic.clients.elasticsearch._types.query_dsl.*;
import co.elastic.clients.elasticsearch.core.*;
import co.elastic.clients.elasticsearch.core.search.*;
import co.elastic.clients.json.JsonData;
import co.elastic.clients.json.JsonpUtils;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.util.NamedValue;
import co.elastic.clients.transport.ElasticsearchTransport;
import co.elastic.clients.transport.TransportOptions;
import co.elastic.clients.transport.rest_client.RestClientOptions;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.sourceforge.cardme.engine.VCardEngine;
import net.sourceforge.cardme.vcard.VCard;
import net.sourceforge.cardme.vcard.types.ExtendedType;
import org.alfresco.model.ContentModel;
import org.alfresco.repo.model.Repository;
import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.alfresco.repo.security.permissions.PermissionReference;
import org.alfresco.repo.security.permissions.impl.model.PermissionModel;
import org.alfresco.repo.transaction.RetryingTransactionHelper;
import org.alfresco.service.ServiceRegistry;
import org.alfresco.service.cmr.repository.NodeService;
import org.alfresco.service.cmr.repository.StoreRef;
import org.alfresco.service.cmr.security.AuthenticationService;
import org.alfresco.service.cmr.security.AuthorityService;
import org.alfresco.service.cmr.security.AuthorityType;
import org.alfresco.service.namespace.QName;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.Header;
import org.apache.http.HttpHost;
import org.apache.http.util.EntityUtils;
import org.edu_sharing.alfresco.lightbend.LightbendConfigLoader;
import org.edu_sharing.alfresco.repository.server.authentication.Context;
import org.edu_sharing.alfresco.service.guest.GuestConfig;
import org.edu_sharing.alfresco.service.guest.GuestService;
import org.edu_sharing.alfresco.workspace_administration.NodeServiceInterceptor;
import org.edu_sharing.alfrescocontext.gate.AlfAppContextGate;
import org.edu_sharing.generated.repository.backend.services.rest.client.model.ShareInfo;
import org.edu_sharing.metadataset.v2.*;
import org.edu_sharing.metadataset.v2.tools.MetadataElasticSearchHelper;
import org.edu_sharing.service.scope.ActiveScope;
import org.edu_sharing.service.scope.ScopeBaseQuery;
import org.edu_sharing.service.scope.ScopeContextResolver;
import org.edu_sharing.service.scope.ScopeRole;
import org.edu_sharing.service.scope.ScopeRelevance;
import org.edu_sharing.service.scope.ScopeSearchFilter;
import org.edu_sharing.service.scope.ScopeFacets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.edu_sharing.metadataset.v2.tools.MetadataHelper;
import org.edu_sharing.metadataset.v2.tools.MetadataSearchHelper;
import org.edu_sharing.repository.client.rpc.ACE;
import org.edu_sharing.repository.client.rpc.ACL;
import org.edu_sharing.repository.client.rpc.EduGroup;
import org.edu_sharing.repository.client.rpc.User;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.repository.client.tools.metadata.ValueTool;
import org.edu_sharing.repository.server.AuthenticationToolAPI;
import org.edu_sharing.repository.server.SearchResultNodeRef;
import org.edu_sharing.repository.server.appcontext.AppContextScope;
import org.edu_sharing.repository.server.tools.ApplicationInfoList;
import org.edu_sharing.repository.server.tools.LogTime;
import org.edu_sharing.repository.server.tools.StringTool;
import org.edu_sharing.repository.server.tools.URLTool;
import org.edu_sharing.repository.server.tools.cache.UserCache;
import org.edu_sharing.repository.tools.URLHelper;
import org.edu_sharing.restservices.search.v1.model.SearchFacet;
import org.edu_sharing.restservices.shared.Contributor;
import org.edu_sharing.restservices.shared.MdsQueryCriteria;
import org.edu_sharing.restservices.shared.NodeSearch;
import org.edu_sharing.service.InsufficientPermissionException;
import org.edu_sharing.service.admin.SystemFolder;
import org.edu_sharing.service.authority.AuthorityServiceHelper;
import org.edu_sharing.service.mime.MimeTypesV2;
import org.edu_sharing.service.model.CollectionRef;
import org.edu_sharing.service.model.CollectionRefImpl;
import org.edu_sharing.service.model.NodeRef;
import org.edu_sharing.service.model.NodeRefImpl;
import org.edu_sharing.service.nodeservice.NodeServiceHelper;
import org.edu_sharing.service.nodeservice.PropertiesGetInterceptor;
import org.edu_sharing.service.nodeservice.PropertiesInterceptorFactory;
import org.edu_sharing.service.permission.PermissionService;
import org.edu_sharing.service.permission.PermissionServiceHelper;
import org.edu_sharing.service.search.model.*;
import org.edu_sharing.service.toolpermission.ToolPermissionService;
import org.edu_sharing.service.tracking.ActivityOnNodeEventType;
import org.edu_sharing.util.CheckedFunction;
import org.elasticsearch.client.HttpAsyncResponseConsumerFactory;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.RequestOptions;
import org.elasticsearch.client.RestClient;
import org.jetbrains.annotations.NotNull;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.InvocationTargetException;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@Primary
@Service
@RequiredArgsConstructor
public class SearchServiceElastic implements SearchService {
    public static final String WORKSPACE_INDEX = "workspace_12.0";

    public static String loadScript(String resource) {
        try (java.io.InputStream is = SearchServiceElastic.class.getClassLoader().getResource(resource).openStream()) {
            return org.apache.commons.io.IOUtils.toString(is, java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new RuntimeException("Failed to load Painless script: " + resource, e);
        }
    }
    public static final String AUTHORITIES_INDEX = "authorities_12.0";
    public static int MAX_RESPONSE_ENTITY_SIZE = -1;

    static volatile RestClient restClient;
    static volatile ElasticsearchClient client;
    static String rootHomeId;
    static String sysSystemNodeId;
    static String sysAuthoritiesNodeId;

    private final PermissionModel permissionsModelDAO;
    private final GuestService guestService;
    private final PermissionService eduPermissionService;
    private final org.edu_sharing.service.authority.AuthorityService eduAuthorityService;
    private final org.alfresco.service.cmr.search.SearchService searchService;
    private final RetryingTransactionHelper retryingTransactionHelper;
    private final AuthorityService authorityService;
    private final AuthenticationService authenticationService;
    private final ToolPermissionService toolPermissionService;
    private final NodeService nodeService;
    private final AuthenticationToolAPI authTool;
    private final Repository repositoryHelper;
    private final UserCache userCache;
    // scopes: lazy, the resolver depends on this service via the scope definitions
    @Autowired(required = false)
    private ObjectProvider<ScopeContextResolver> scopeContextResolver;


    @PostConstruct
    public void init() {
        if (SearchServiceElastic.sysSystemNodeId == null || SearchServiceElastic.sysAuthoritiesNodeId == null) {
            org.alfresco.service.cmr.repository.NodeRef rootHome = repositoryHelper.getRootHome();
            rootHomeId = rootHome.getId();

            sysSystemNodeId = nodeService.getChildAssocs(
                    rootHome,
                    ContentModel.ASSOC_CHILDREN,
                    QName.createQName(ContentModel.ASSOC_CHILDREN.getNamespaceURI(), "system")
            ).get(0).getChildRef().getId();

            sysAuthoritiesNodeId = nodeService.getChildAssocs(
                    new org.alfresco.service.cmr.repository.NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, sysSystemNodeId),
                    ContentModel.ASSOC_CHILDREN,
                    QName.createQName(ContentModel.ASSOC_CHILDREN.getNamespaceURI(), "authorities")
            ).get(0).getChildRef().getId();

        }
    }

    public static HttpHost[] getConfiguredHosts() {
        try {
            List<String> servers = LightbendConfigLoader.get().getStringList("elasticsearch.servers");
            List<HttpHost> hosts = new ArrayList<>();
            for (String server : servers) {
                hosts.add(new HttpHost(server.split(":")[0], Integer.parseInt(server.split(":")[1])));
            }
            return hosts.toArray(new HttpHost[0]);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static BoolQuery getFilesSharedToMeQuery(MetadataQueries queries, SharedToMeType type) {
        String username = AuthenticationUtil.getFullyAuthenticatedUser();
        Set<String> memberships = getAllMemberships(username, true);
        String basequery = queries.findQuery("sharedToMe").getPrimaryBasequery();

        BoolQuery.Builder builder = QueryBuilders.bool()
                .must(b -> b.bool(b2 -> b2.mustNot(
                                b3 -> b3.match(m -> m.field("properties.ccm:ph_users.keyword").query(username))
                        ).mustNot(
                                b3 -> b3.match(m -> m.field("properties.cm:creator.keyword").query(username))
                        )
                ));
        if (StringUtils.isNotBlank(basequery)) {
            builder.must(b -> b.wrapper(new ReadableWrapperQueryBuilder(basequery).build()));
        }

        builder.minimumShouldMatch("1");
        if (type.equals(SharedToMeType.All)) {
            memberships.forEach(m ->
                    builder.should(QueryBuilders.match().field("properties.ccm:ph_invited.keyword").query(m).build()._toQuery())
            );
        } else if (type.equals(SharedToMeType.Private)) {
            builder.should(QueryBuilders.match().field("properties.ccm:ph_invited.keyword").query(username).build()._toQuery());
        }
        return builder.build();
    }

    @NotNull
    private static Set<String> getAllMemberships(String username, boolean includeUser) {
        ServiceRegistry serviceRegistry = (ServiceRegistry) AlfAppContextGate.getApplicationContext().getBean(ServiceRegistry.SERVICE_REGISTRY);
        Set<String> memberships = new HashSet<>();
        if(includeUser) {
            memberships.add(username);
        }
        memberships.addAll(serviceRegistry.getAuthorityService().getAuthorities());
        memberships.remove(CCConstants.AUTHORITY_GROUP_EVERYONE);
        return memberships;
    }

    public static BoolQuery getFilesSharedByMeQuery(MetadataQueries queries) {
        String username = AuthenticationUtil.getFullyAuthenticatedUser();
        String basequery = queries.findQuery("sharedByMe").getPrimaryBasequery();
        BoolQuery.Builder builder = QueryBuilders.bool()
                .must(b -> b.bool(b2 -> b2.must(
                        b3 -> b3.match(m -> m.field("properties.ccm:ph_users.keyword").query(username))
                )));
        if (StringUtils.isNotBlank(basequery)) {
            builder.must(b -> b.wrapper(new ReadableWrapperQueryBuilder(basequery).build()));
        }
        return builder.build();
    }

    /**
     * index names, aliases or patterns which are safe to be used as path segment of a raw request
     */
    private static final java.util.regex.Pattern VALID_INDEX_EXPRESSION = java.util.regex.Pattern.compile("^[A-Za-z0-9*][A-Za-z0-9._,*\\-]*$");
    /**
     * symbolic index names, independent of the current index version
     */
    public static final String INDEX_CONSTANT_WORKSPACE = "-workspace-";
    public static final String INDEX_CONSTANT_AUTHORITIES = "-authorities-";

    /**
     * resolves symbolic index names and validates the given index expression
     *
     * @return the index expression, the workspace index if empty
     */
    public static String validateIndexExpression(String index) {
        if (index == null || index.trim().isEmpty()) {
            return WORKSPACE_INDEX;
        }
        index = index.trim();
        if (INDEX_CONSTANT_WORKSPACE.equals(index)) {
            return WORKSPACE_INDEX;
        }
        if (INDEX_CONSTANT_AUTHORITIES.equals(index)) {
            return AUTHORITIES_INDEX;
        }
        if (!VALID_INDEX_EXPRESSION.matcher(index).matches()) {
            throw new IllegalArgumentException("Invalid index name: " + index);
        }
        return index;
    }

    /**
     * Run a raw request against the elastic cluster via the low level client.
     * Only intended for admin tooling (no permission handling is applied to the result)
     *
     * @param endpoint path incl. query string, e.g. "workspace_11.0/_search?scroll=5m"
     * @param jsonBody optional json body
     * @return the response body
     */
    public String performRawRequest(String method, String endpoint, String jsonBody) throws IOException {
        checkClient();
        Request request = new Request(method, endpoint);
        if (jsonBody != null) {
            request.setJsonEntity(jsonBody);
        }
        // same response size limit as the java client (the low level default is a fixed 100mb)
        RequestOptions.Builder options = RequestOptions.DEFAULT.toBuilder();
        options.setHttpAsyncResponseConsumerFactory(new HttpAsyncResponseConsumerFactory.HeapBufferedResponseConsumerFactory(MAX_RESPONSE_ENTITY_SIZE));
        request.setOptions(options);
        return EntityUtils.toString(restClient.performRequest(request).getEntity(), java.nio.charset.StandardCharsets.UTF_8);
    }

    public SearchResultNodeRefElastic searchDSL(String dsl, String index) throws Throwable {
        index = validateIndexExpression(index);
        checkClient();
        Request request = new Request("GET", index + "/_search");
        request.setJsonEntity(dsl);
        JSONObject response = new JSONObject(EntityUtils.toString(restClient.performRequest(request).getEntity()));
        SearchResultNodeRefElastic sr = new SearchResultNodeRefElastic();
        List<NodeRef> data = new ArrayList<>();
        sr.setData(data);
        sr.setElasticResponse(response);
        JSONObject hits = response.getJSONObject("hits");
        int total = hits.getJSONObject("total").getInt("value");
        log.info("result count: {}", total);
        sr.setNodeCount(total);
        JSONArray hitsList = hits.getJSONArray("hits");
        Set<String> authorities = getUserAuthorities();
        boolean isAdmin = AuthorityServiceHelper.isAdmin();
        String user = authenticationService.getCurrentUserName();
        for (int i = 0; i < hitsList.length(); i++) {
            JSONObject source = hitsList.getJSONObject(i).optJSONObject("_source");
            // non-node indices (e.g. app_info, tracker_failures) are only available via the raw response
            if (source == null || !source.has("nodeRef")) {
                continue;
            }
            Map<?, ?> hit = new ObjectMapper().readValue(source.toString(), Map.class);
            data.add(transformSearchHit(isAdmin, authorities, user, hit, false));
        }
        return sr;
    }

    /**
     * counts the nodes (in the workspace store) owned by the given user matching the given content type and the additional filters
     * No permission filtering is applied
     */
    public long countOwnedNodes(String owner, ContentType contentType, List<Query> additionalFilters) throws IOException {
        checkClient();
        BoolQuery.Builder query = new BoolQuery.Builder()
                .must(m -> m.match(t -> t.field("owner").query(owner)))
                .must(m -> m.term(t -> t.field("nodeRef.storeRef.protocol").value(StoreRef.PROTOCOL_WORKSPACE)))
                .must(getContentTypeQuery(contentType));
        if (additionalFilters != null && !additionalFilters.isEmpty()) {
            query.must(additionalFilters);
        }
        BoolQuery boolQuery = query.build();
        return client.withTransportOptions(this::getRequestOptions)
                .count(c -> c.index(WORKSPACE_INDEX).query(q -> q.bool(boolQuery)))
                .count();
    }

    private TransportOptions.Builder getRequestOptions(TransportOptions.Builder bld) {
        // add trace headers to elastic request
        Context context = Context.getCurrentInstance();
        if (context != null) {
            for (Map.Entry<String, String> header : context.getB3().getX3Headers().entrySet()) {
                bld.addHeader(header.getKey(), header.getValue());
            }
        }
        return bld;
    }

    public BoolQuery.Builder getPermissionsQuery(BoolQuery.Builder builder, String field) {
        Set<String> authorities = getUserAuthorities();
        return getPermissionsQuery(builder, field, authorities);
    }

    public BoolQuery.Builder getPermissionsQuery(BoolQuery.Builder audienceQueryBuilder, String field, Set<String> authorities) {
        audienceQueryBuilder.must(m -> m.bool(b -> {
            b.minimumShouldMatch("1");
            authorities.forEach(a -> b.should(s -> s.match(m2 -> m2.field(field).query(a))));
            return b;
        }));
        return audienceQueryBuilder;
    }

    public BoolQuery.Builder getCollectionPermissionsQuery(BoolQuery.Builder builder) {
        if (AuthorityServiceHelper.isAdmin() || AuthenticationUtil.isRunAsUserTheSystemUser()) {
            return builder.must(q -> q.matchAll(all -> all));
        }

        String user = authenticationService.getCurrentUserName();
        CollectionPermissionQueries collectionPermissionQueries = getCollectionPermissionQueries(user);
        return builder.minimumShouldMatch("1")
                .should(q -> q.nested(nested -> nested.path("collections").query(nq -> nq.bool(collectionPermissionQueries.collectionPermissions))))
                .should(q -> q.nested(nested -> nested.path("collections").query(nq -> nq.bool(collectionPermissionQueries.proposalPermissions))));
    }

    public BoolQuery.Builder getPublishedPermissionsQuery(BoolQuery.Builder builder) {
        return builder.must(m -> m.term(t -> t.field("permissions.read").value(CCConstants.AUTHORITY_GROUP_EVERYONE)));
    }

    public BoolQuery.Builder getWritePermissionsQuery(BoolQuery.Builder builder) {
        if (AuthorityServiceHelper.isAdmin() || AuthenticationUtil.isRunAsUserTheSystemUser()) {
            return builder.must(q -> q.matchAll(all -> all));
        }

        String user = authenticationService.getCurrentUserName();
        return builder
                .minimumShouldMatch("1")
                .should(s -> s.bool(b -> getPermissionsQuery(b, "permissions.write")))
                .should(q -> q.match(m -> m.field("owner").query(user)));
    }

    public BoolQuery.Builder getCoordinatorPermissionsQuery(BoolQuery.Builder builder) {
        if (AuthorityServiceHelper.isAdmin() || AuthenticationUtil.isRunAsUserTheSystemUser()) {
            return builder.must(q -> q.matchAll(all -> all));
        }

        String user = authenticationService.getCurrentUserName();
        return builder
                .minimumShouldMatch("1")
                .should(s -> s.bool(b -> getPermissionsQuery(b, "permissions.coordinator")))
                .should(q -> q.match(m -> m.field("owner").query(user)));
    }

    public BoolQuery.Builder getReadPermissionsQuery(BoolQuery.Builder builder) {
        if (AuthorityServiceHelper.isAdmin() || AuthenticationUtil.isRunAsUserTheSystemUser()) {
            return builder.must(q -> q.matchAll(all -> all));
        }

        String user = authenticationService.getCurrentUserName();

        //enhance to collection permissions
        // @TODO: FIX after DESP-840
        CollectionPermissionQueries collectionPermissionQueries = getCollectionPermissionQueries(user);

        return builder
                .minimumShouldMatch("1")
                .should(s -> s.bool(b -> getPermissionsQuery(b, "permissions.read")))
                .should(q -> q.match(m -> m.field("owner").query(user)))
                .should(audienceQueryBuilderCollections -> audienceQueryBuilderCollections
                        .bool(b -> b
                                .minimumShouldMatch("1")
                                .should(bs -> bs.bool(bb -> bb
                                        // restricted access is true -> do not inherit rights
                                        .mustNot(m -> m.term(t -> t.field("properties.ccm:restricted_access.keyword").value(true)))
                                        .must(m -> m.bool(subPermission -> subPermission
                                                .minimumShouldMatch("1")
                                                .should(q -> q.nested(nested -> nested.path("collections").query(nq -> nq.bool(collectionPermissionQueries.collectionPermissions))))
                                                .should(q -> q.nested(nested -> nested.path("collections").query(nq -> nq.bool(collectionPermissionQueries.proposalPermissions))))
                                        )))
                                ).should(bs -> bs.bool(bb -> bb
                                        // restricted access is "true" BUT "ReadAll" is given -> so behave like it would be false
                                        .must(m -> m.term(t -> t.field("properties.ccm:restricted_access.keyword").value(true)))
                                        .must(m -> m.term(t -> t.field("properties.ccm:restricted_access_permissions.keyword").value(CCConstants.PERMISSION_READ_ALL)))
                                        .must(m -> m.bool(subPermission -> subPermission
                                                .minimumShouldMatch("1")
                                                .should(q -> q.nested(nested -> nested.path("collections").query(nq -> nq.bool(collectionPermissionQueries.collectionPermissions))))
                                                .should(q -> q.nested(nested -> nested.path("collections").query(nq -> nq.bool(collectionPermissionQueries.proposalPermissions))))
                                        )))
                                )
                        )
                );
    }

    @NotNull
    private CollectionPermissionQueries getCollectionPermissionQueries(String user) {
        BoolQuery collectionPermissions = getPermissionsQuery(QueryBuilders.bool(), "collections.permissions.read")
                .should(s -> s.match(m -> m.field("collections.owner").query(user)))
                .must(must -> must.match(match -> match.field("collections.relation.type").query("ccm:usage")))
                .build();

        BoolQuery proposalPermissions = getPermissionsQuery(QueryBuilders.bool(), "collections.permissions.Coordinator", getUserAuthorities().stream().filter(a -> !a.equals(CCConstants.AUTHORITY_GROUP_EVERYONE)).collect(Collectors.toSet()))
                .should(s -> s.match(m -> m.field("collections.owner").query(user)))
                .must(must -> must.match(match -> match.field("collections.relation.type").query("ccm:collection_proposal")))
                .build();
        return new CollectionPermissionQueries(collectionPermissions, proposalPermissions);
    }

    private record CollectionPermissionQueries(BoolQuery collectionPermissions, BoolQuery proposalPermissions) {
    }

    public SearchResultNodeRef searchFacets(MetadataSet mds, String query, Map<String, String[]> criterias, SearchToken searchToken) throws Throwable {

        MetadataQuery queryData = mds.findQuery(query, MetadataReader.QUERY_SYNTAX_DSL);
        Query globalConditions = new Query.Builder()
                .bool(getGlobalConditions(searchToken.getAuthorityScope(), searchToken.getPermissions(), queryData, null, true, searchToken.getScopeRole()).build())
                .build();

        Set<MetadataQueryParameter> excludeOwnFacets = MetadataElasticSearchHelper.getExcludeOwnFacets(queryData, new HashMap<>(), searchToken.getFacets());
        SearchRequest.Builder builder = new SearchRequest.Builder().index(WORKSPACE_INDEX)
                .from(0)
                .size(0);
        MetadataElasticSearchHelper.applyAggregations(
                builder,
                mds,
                queryData,
                criterias,
                searchToken.getFacets(),
                excludeOwnFacets,
                globalConditions,
                searchToken);

        SearchResultNodeRef result = parseAggregations(builder, mds, queryData, searchToken);
        result.setFacets(result.getFacets().stream().peek(facet -> facet.setValues(facet.getValues().stream().filter(s -> {
                            // if one document has i.e. multiple keywords, they will be shown in the facet
                            // so, we filter for values which actually contain the given string
                            {
                                try {

                                    MetadataQueryParameter parameter = queryData.findParameterByName(facet.getProperty());
                                    Optional<MetadataQueryParameter.MetadataQueryFacet> metadataQueryFacet = Optional.ofNullable(parameter)
                                            .map(MetadataQueryParameter::getFacet);
                                    if (metadataQueryFacet.isPresent() && metadataQueryFacet.get().getType().equals(MetadataQueryParameter.MetadataQueryFacet.Type.geo_grid)) {
                                        return true;
                                    }
                                    String value = s.getValue();
                                    try {
                                        // map to i18n value if available
                                        value = mds.findWidget(facet.getProperty()).getValuesAsMap().get(value).getCaption();
                                    } catch (Throwable ignored) {
                                    }
                                    return searchToken.getQueryString() != null && value.toLowerCase().contains(searchToken.getQueryString().toLowerCase());
                                } catch (IllegalArgumentException e) {
                                    throw new RuntimeException(e);
                                }
                            }
                        }).distinct()
                        .limit(searchToken.getFacetLimit())
                        .collect(Collectors.toList())))
                .collect(Collectors.toList()));
        return result;
    }

    @NotNull
    private SearchResultNodeRef parseAggregations(SearchRequest.Builder builder, MetadataSet mds, MetadataQuery queryData, SearchToken searchToken) throws Exception {
//        logger.info("query aggs: "+searchSourceBuilderAggs.toString());
        checkClient();
        SearchRequest search = builder.build();
        SearchResponse<Map> resp = LogTime.log("Searching elastic for facets", () -> client.search(search, Map.class));

        List<NodeSearch.Facet> facetsResult = getFacets(mds, queryData, search.aggregations(), resp);

        SearchResultNodeRef searchResultNodeRef = new SearchResultNodeRef();
        searchResultNodeRef.setData(new ArrayList<>());
        searchResultNodeRef.setFacets(facetsResult);
        searchResultNodeRef.setStartIDX(searchToken.getFrom());
        searchResultNodeRef.setNodeCount(0);

        return searchResultNodeRef;
    }

    @NotNull
    private List<NodeSearch.Facet> getFacets(MetadataSet mds, MetadataQuery queryData, Map<String, Aggregation> aggregations, ResponseBody<Map> resp) {
        List<NodeSearch.Facet> facetsResult = new ArrayList<>();
        for (Map.Entry<String, Aggregate> a : resp.aggregations().entrySet()) {
            if (a.getValue().isFilter()) {
                FilterAggregate pf = a.getValue().filter();
                // scopes: facet on scope entries (nested + filter), replacing properties merged with the original values
                StringTermsAggregate scopeTerms = ScopeFacets.getTerms(a.getKey(), pf.aggregations());
                if (scopeTerms != null) {
                    facetsResult.add(getFacet(mds, queryData, a.getKey(), scopeTerms, aggregations.get(a.getKey())));
                    continue;
                }
                for (Map.Entry<String, Aggregate> aggregation : pf.aggregations().entrySet()) {
                    if (isCombinedSuggestionFacet(aggregation.getValue())) {
                        facetsResult.add(getCombinedSuggestionFacet(mds, queryData, aggregation.getKey(), aggregation.getValue().filter()));
                    } else if (aggregation.getValue().isSterms()) {
                        Aggregation definition = aggregations.get(a.getKey());
                        StringTermsAggregate sterms = aggregation.getValue().sterms();
                        facetsResult.add(getFacet(mds, queryData, aggregation.getKey(), sterms, definition));
                    } else if (aggregation.getValue().isNested()) {
                        Aggregation definition = aggregations.get(a.getKey());
                        NestedAggregate nested = aggregation.getValue().nested();
                        StringTermsAggregate sterms = nested.aggregations().values().stream().findFirst().get().sterms();
                        facetsResult.add(getFacet(mds, queryData, aggregation.getKey(), sterms, definition));
                    } else if (aggregation.getValue().isMultiTerms()) {
                        Aggregation definition = aggregations.get(a.getKey());
                        MultiTermsAggregate multiTerm = aggregation.getValue().multiTerms();
                        facetsResult.add(getMultitermFacet(mds, queryData, aggregation.getKey(), multiTerm, definition));
                    } else if (aggregation.getValue().isGeotileGrid()) {
                        Aggregation definition = aggregations.get(a.getKey());
                        GeoTileGridAggregate grid = aggregation.getValue().geotileGrid();
                        facetsResult.add(getFacet(mds, queryData, aggregation.getKey(), grid, definition));
                    }
                }
            } else if (a.getValue().isSterms()) {
                if (a.getValue().isSterms()) {
                    Aggregation definition = aggregations.get(a.getKey());
                    StringTermsAggregate sterms = a.getValue().sterms();
                    facetsResult.add(getFacet(mds, queryData, a.getKey(), sterms, definition));
                }
            } else {
                log.error("non supported aggregation {}", a.getKey());
            }
        }
        return facetsResult;
    }

    private static boolean isCombinedSuggestionFacet(Aggregate aggregate) {
        if (!aggregate.isFilter() || aggregate.filter().meta() == null) {
            return false;
        }
        JsonData kind = aggregate.filter().meta().get(MetadataElasticSearchHelper.COMBINED_SUGGESTION_META_KIND);
        // compare the raw json value to not depend on the mapper the response was deserialized with
        return kind != null && ("\"" + MetadataElasticSearchHelper.COMBINED_SUGGESTION_META_KIND_VALUE + "\"").equals(kind.toJson().toString());
    }

    /**
     * Facet built by {@link MetadataElasticSearchHelper#buildCombinedSuggestionFacetAggregation}: merges the plain
     * (doc_values) branch and the suggestion (script) branch into one facet
     */
    private NodeSearch.Facet getCombinedSuggestionFacet(MetadataSet mds, MetadataQuery queryData, String name, FilterAggregate container) {
        List<Map<String, Long>> branchBuckets = new ArrayList<>();
        List<Long> branchSumOther = new ArrayList<>();
        for (String branch : List.of(MetadataElasticSearchHelper.COMBINED_SUGGESTION_BRANCH_PLAIN,
                MetadataElasticSearchHelper.COMBINED_SUGGESTION_BRANCH_WITH_SUGGESTIONS)) {
            Aggregate branchAggregate = container.aggregations().get(branch);
            if (branchAggregate == null || !branchAggregate.isFilter()) {
                continue;
            }
            Aggregate values = branchAggregate.filter().aggregations().get(MetadataElasticSearchHelper.COMBINED_SUGGESTION_BRANCH_VALUES);
            if (values == null || !values.isSterms()) {
                continue;
            }
            StringTermsAggregate sterms = values.sterms();
            Map<String, Long> buckets = new HashMap<>();
            for (StringTermsBucket b : sterms.buckets().array()) {
                buckets.merge(b.key().stringValue(), b.docCount(), Long::sum);
            }
            branchBuckets.add(buckets);
            branchSumOther.add(sterms.sumOtherDocCount());
        }
        Map<String, JsonData> meta = container.meta();
        int size = Integer.parseInt(meta.get(MetadataElasticSearchHelper.COMBINED_SUGGESTION_META_SIZE).toJson().toString());
        long minDocCount = Long.parseLong(meta.get(MetadataElasticSearchHelper.COMBINED_SUGGESTION_META_MIN_DOC_COUNT).toJson().toString());
        MetadataElasticSearchHelper.MergedFacetBuckets merged =
                MetadataElasticSearchHelper.mergeCombinedSuggestionBuckets(branchBuckets, branchSumOther, size, minDocCount);

        NodeSearch.Facet facet = new NodeSearch.Facet();
        facet.setProperty(name);
        List<NodeSearch.Facet.Value> values = new ArrayList<>();
        for (Map.Entry<String, Long> bucket : merged.buckets()) {
            NodeSearch.Facet.Value value = new NodeSearch.Facet.Value();
            value.setValue(bucket.getKey());
            value.setCount(bucket.getValue());
            values.add(value);
        }
        facet.setValues(values);
        setSumOtherDocCount(queryData, name, merged.sumOtherDocCount(), facet);
        sortFacetValues(mds, queryData, name, values);
        return facet;
    }

    private NodeSearch.Facet getMultitermFacet(MetadataSet mds, MetadataQuery queryData, String name, MultiTermsAggregate mta, Aggregation definition) {
        NodeSearch.Facet facet = new NodeSearch.Facet();
        facet.setProperty(name);
        List<NodeSearch.Facet.Value> values = new ArrayList<>();
        facet.setValues(values);

        for (MultiTermsBucket b : mta.buckets().array()) {
            for (FieldValue fv : b.key()) {
                long count = b.docCount();
                NodeSearch.Facet.Value value = new NodeSearch.Facet.Value();
                // skip duplicate entries
                if (values.stream().anyMatch(v -> v.getValue().equals(fv.stringValue()))) {
                    continue;
                }
                value.setValue(fv.stringValue());
                value.setCount(count);
                values.add(value);
            }
        }

        setSumOtherDocCount(queryData, name, mta, facet);
        sortFacetValues(mds, queryData, name, values);
        return facet;
    }

    private void setSumOtherDocCount(MetadataQuery queryData, String name, TermsAggregateBase<?> buckets, NodeSearch.Facet facet) {
        setSumOtherDocCount(queryData, name, buckets.sumOtherDocCount(), facet);
    }

    private void setSumOtherDocCount(MetadataQuery queryData, String name, Long sumOtherDocCount, NodeSearch.Facet facet) {
        if (queryData == null) return;
        facet.setSumOtherDocCount(sumOtherDocCount);
        MetadataQueryParameter metadataQueryParameter = queryData.findParameterByName(name);
        if (metadataQueryParameter == null) {
            return;
        }

        MetadataQueryParameter.MetadataQueryFacet metadataQueryFacet = metadataQueryParameter.getFacet();
        if (metadataQueryFacet == null) {
            return;
        }

        Integer maxBucketSize = metadataQueryFacet.getMaxBucketSize();
        if (maxBucketSize == null) {
            return;
        }

        facet.setSumOtherDocCount(0L);
    }

    private void sortFacetValues(MetadataSet mds, MetadataQuery queryData, String name, List<NodeSearch.Facet.Value> values) {
        if (mds == null || queryData == null) return;

        MetadataWidget widget = mds.findWidget(name);
        Map<String, MetadataKey> valuesAsMap = widget.getValuesAsMap();
        MetadataQueryParameter metadataQueryParameter = queryData.findParameterByName(name);
        if (metadataQueryParameter == null) {
            return;
        }

        MetadataQueryParameter.MetadataQueryFacet metadataQueryFacet = metadataQueryParameter.getFacet();
        if (metadataQueryFacet == null) {
            return;
        }

        if (metadataQueryFacet.getSortBy() == MetadataQueryParameter.MetadataQueryFacet.SortBy.caption) {
            int order = metadataQueryFacet.getSortOrder() == MetadataQueryParameter.MetadataQueryFacet.SortOrder.asc ? 1 : -1;

            values.sort((lhs, rhs) -> {
                MetadataKey lhsMetadataKey = valuesAsMap.get(lhs.getValue());
                MetadataKey rhsMetadataKey = valuesAsMap.get(rhs.getValue());
                if (lhsMetadataKey == null || rhsMetadataKey == null) {
                    return 0;
                }
                return lhsMetadataKey.getCaption().compareToIgnoreCase(rhsMetadataKey.getCaption()) * order;
            });
        } else if (metadataQueryFacet.getSortOrder() == MetadataQueryParameter.MetadataQueryFacet.SortOrder.asc) {
            values.sort(Comparator.comparing(NodeSearch.Facet.Value::getCount));
        }
    }

    /**
     * fetches all nodes with the given query using the scroll api
     * ignores maxCount & skipCount set!
     * Does not evaluate any suggestions or facets, only returns nodes
     *
     */
    public List<NodeRef> searchAll(MetadataSet mds, String query, Map<String, String[]> criterias,
                                   SearchToken searchToken) throws Throwable {
        checkClient();
        MetadataQuery queryData = mds.findQuery(query, MetadataReader.QUERY_SYNTAX_DSL);

        BoolQuery.Builder metadataQueryBuilderFilter = MetadataElasticSearchHelper.getElasticSearchQuery(searchToken, mds.getQueries(MetadataReader.QUERY_SYNTAX_DSL), queryData, criterias, true);
        BoolQuery.Builder metadataQueryBuilderAsQuery = MetadataElasticSearchHelper.getElasticSearchQuery(searchToken, mds.getQueries(MetadataReader.QUERY_SYNTAX_DSL), queryData, criterias, false);
        BoolQuery.Builder queryBuilderGlobalConditions = getGlobalConditions(searchToken.getAuthorityScope(), searchToken.getPermissions(), queryData, null, true, searchToken.getScopeRole());

        SearchRequest.Builder searchRequest = new SearchRequest.Builder()
                .index(WORKSPACE_INDEX)
                .scroll(Time.of(time -> time.time("60s")))
                .source(src -> src
                        .filter(filter -> filter.excludes(appendDefaultExcludes(searchToken.getExcludes())))
                )
                .size(100)
                .query(q -> q
                        .bool(b -> b
                                .filter(filter -> filter
                                        .bool(fb -> fb
                                                .must(fq -> fq.bool(metadataQueryBuilderFilter.build()))
                                                .must(fq -> fq.bool(queryBuilderGlobalConditions.build()))))
                                .must(must -> must.bool(metadataQueryBuilderAsQuery.build()))));

        if (searchToken.getSortDefinition() != null) {
            searchToken.getSortDefinition().applyToSearchSourceBuilder(searchRequest);
        }

        return fetchAllFromRequest(mds, queryData, searchToken, searchRequest, null).getData();
    }

    private @NotNull SearchResultNodeRef fetchAllFromRequest(MetadataSet mds, MetadataQuery queryData, SearchToken searchToken, SearchRequest.Builder searchRequest, Map<SearchFacet, Aggregation> aggregations) throws IOException {
        SearchResultNodeRef sr = new SearchResultNodeRef();
        List<NodeRef> data = new ArrayList<>();
        sr.setData(data);
        Set<String> authorities = getUserAuthorities();
        String user = authenticationService.getCurrentUserName();
        boolean isAdmin = AuthorityServiceHelper.isAdmin();
        String scrollId = null;
        try {
            while (true) {
                ResponseBody<Map> searchResponse;
                if (scrollId == null) {
                    searchResponse = client
                            .withTransportOptions(this::getRequestOptions)
                            .search(searchRequest.build(), Map.class);
                    if (aggregations != null) {
                        sr.setFacets(getFacets(mds, queryData, convertSearchFacetAggregations(aggregations), searchResponse));
                    }
                } else {
                    final String usedScrollId = scrollId;
                    searchResponse = client
                            .withTransportOptions(this::getRequestOptions)
                            .scroll(scroll -> scroll.scrollId(usedScrollId).scroll(t -> t.time("60s")), Map.class);
                }
                scrollId = searchResponse.scrollId();

                HitsMetadata<Map> hits = searchResponse.hits();
                for (Hit<Map> hit : hits.hits()) {
                    data.add(transformSearchHit(isAdmin, authorities, user, hit.source(), searchToken.isResolveCollections()));
                }
                if (hits.hits().isEmpty()) {
                    break;
                }
            }
        } catch (ElasticsearchException e) {
            log.error("Error running query. The query is logged below for debugging reasons");
            log.error(e.getMessage(), e);
            log.error(searchRequest.toString());
            throw e;
        } finally {
            if (scrollId != null) {
                final String usedScrollId = scrollId;
                try {
                    clearScrollNative(new ClearScrollRequest.Builder().scrollId(usedScrollId).build());
                } catch (Exception e) {
                    log.warn("could not clear scroll context {}: {}", usedScrollId, e.getMessage());
                }
            }
        }
        log.info("result count: " + data.size());
        sr.setStartIDX(0);
        sr.setNodeCount(data.size());
        return sr;
    }

    private List<String> appendDefaultExcludes(List<String> excludes) {
        if (excludes == null) excludes = new ArrayList<>();
        else excludes = new ArrayList<>(excludes);

        if (!excludes.contains("content.fulltext")) {
            excludes.add("content.fulltext");
        }
        return excludes;
    }

    /**
     * The elastic requests which are required to run a search for a mds query
     */
    @Getter
    @AllArgsConstructor
    public static class ElasticSearchRequests {
        /**
         * the main search request (query, sorting, paging and the aggregations which do not exclude their own facet)
         */
        private final SearchRequest searchRequest;
        /**
         * separate request for the facets which exclude their own values (null if not required)
         */
        private final SearchRequest aggregationsRequest;
        /**
         * aggregations which are part of the main search request (null if facets are handled via the aggregationsRequest)
         */
        private final Map<String, Aggregation> aggregations;
        /**
         * aggregations of the aggregationsRequest (null if not required)
         */
        private final Map<String, Aggregation> excludedOwnAggregations;
    }

    /**
     * Builds (but does not execute) the elastic requests for the given mds query and criteria
     *
     * @param includeGlobalConditions include the global conditions (permissions, store, scope and special filters of the query).
     *                                Should only be disabled for debugging purposes
     */
    public ElasticSearchRequests buildSearchRequests(MetadataSet mds, MetadataQuery queryData, Map<String, String[]> criteria, SearchToken searchToken, boolean includeGlobalConditions) {
        BoolQuery metadataQueryBuilderFilter = MetadataElasticSearchHelper.getElasticSearchQuery(searchToken, mds.getQueries(MetadataReader.QUERY_SYNTAX_DSL), queryData, criteria, true).build();
        BoolQuery metadataQueryBuilderAsQuery = MetadataElasticSearchHelper.getElasticSearchQuery(searchToken, mds.getQueries(MetadataReader.QUERY_SYNTAX_DSL), queryData, criteria, false).build();
        StoreRef storeRef = (searchToken.getStoreName() != null && searchToken.getStoreProtocol() != null) ? new StoreRef(searchToken.getStoreProtocol(), searchToken.getStoreName()) : null;
        BoolQuery queryBuilderGlobalConditions = includeGlobalConditions
                ? getGlobalConditions(searchToken.getAuthorityScope(), searchToken.getPermissions(), queryData, storeRef, true, searchToken.getScopeRole()).build()
                : null;

        // add collapse builder
        // CollapseBuilder collapseBuilder = new CollapseBuilder("properties.ccm:original");
        // searchSourceBuilder.collapse(collapseBuilder);
        // cardinality aggregation to get correct total count
        // https://github.com/elastic/elasticsearch/issues/24130
        // CardinalityAggregationBuilder original_count = AggregationBuilders.cardinality("original_count").field("properties.ccm:original");
        // searchSourceBuilder.aggregation(original_count);


        SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder()
                .index(WORKSPACE_INDEX)
                .source(src -> src.filter(filter -> filter.excludes(appendDefaultExcludes(searchToken.getExcludes()))));

        SearchRequest aggregationsRequest = null;
        Map<String, Aggregation> excludedOwnAggregations = null;
        Map<String, Aggregation> aggregations = null;
        if (searchToken.getFacets() != null) {
            Set<MetadataQueryParameter> excludeOwnFacets = MetadataElasticSearchHelper.getExcludeOwnFacets(queryData, criteria, searchToken.getFacets());
            if (!excludeOwnFacets.isEmpty()) {

                SearchRequest.Builder searchSourceAggsBuilder = new SearchRequest.Builder()
                        .index(WORKSPACE_INDEX)
                        .from(0)
                        .size(0);
                excludedOwnAggregations = MetadataElasticSearchHelper.applyAggregations(
                        searchSourceAggsBuilder,
                        mds,
                        queryData,
                        criteria,
                        searchToken.getFacets(),
                        excludeOwnFacets,
                        queryBuilderGlobalConditions == null ? null : queryBuilderGlobalConditions._toQuery(),
                        searchToken);

                // remove duplicate facet entries
                excludedOwnAggregations.entrySet().removeIf(e -> e.getKey().endsWith(MetadataElasticSearchHelper.FACET_SELECTED_POSTFIX));
                searchSourceAggsBuilder.aggregations(excludedOwnAggregations);
                aggregationsRequest = searchSourceAggsBuilder.build();
            } else {
                // globalConditions are passed as null: this request already carries queryBuilderGlobalConditions
                // in its own top level query (see below), so the facet filters must not repeat them
                aggregations = MetadataElasticSearchHelper.applyAggregations(searchRequestBuilder, mds, queryData, searchToken.getParameters(), searchToken.getFacets(), Collections.emptySet(), null, searchToken);
                for (Map.Entry<String, Aggregation> agg : aggregations.entrySet()) {
                    // we use a higher facet limit since the facets will be filtered for the containing string!
                    searchRequestBuilder.aggregations(agg.getKey(), agg.getValue());
                }
            }
        }

        if (searchToken.isReturnSuggestion()) {
            String[] ngsearches = criteria.get("ngsearchword");
            if (ngsearches != null) {
                searchRequestBuilder.suggest(suggest -> suggest
                        .text(ngsearches[0])
                        .suggesters("ngsearchword", s -> s
                                .phrase(p -> p
                                        .field("properties.cclom:title.trigram")
                                        .gramSize(3)
                                        .confidence(0.9)
                                        .highlight(high -> high.preTag("<em>").postTag("</em>"))
                                        .directGenerator(x -> x
                                                .field("properties.cclom:title.trigram")
                                                .suggestMode(SuggestMode.Popular))
                                        .smoothing(smooth -> smooth.laplace(l -> l.alpha(0.5))))));
            }
        }


        searchRequestBuilder.query(q -> {
            BoolQuery boolQuery = BoolQuery.of(b -> b
                    .filter(filter -> filter
                            .bool(bool -> {
                                bool.must(must -> must.bool(metadataQueryBuilderFilter));
                                if (queryBuilderGlobalConditions != null) {
                                    bool.must(must -> must.bool(queryBuilderGlobalConditions));
                                }
                                return bool;
                            }))
                    .must(must -> must.bool(metadataQueryBuilderAsQuery))
                    // scopes: recommended entries of the active scope first (score only, the hits stay the same)
                    .should(ScopeRelevance.boost().map(List::of).orElse(List.of())));
            if (!queryData.getFunctions().isEmpty()) {
                return q.functionScore(f ->
                        f.query(q2 -> q2.bool(boolQuery)).
                                functions(queryData.getFunctions().stream().map(f2 -> FunctionScore.of(
                                        f3 -> f3
                                                .filter(f4 -> f4.wrapper(new ReadableWrapperQueryBuilder(
                                                                QueryUtils.replaceCommonQueryParams(f2.getFilter(), QueryUtils.replacerFromSyntax(MetadataReader.QUERY_SYNTAX_DSL, true))
                                                        ).build()
                                                ))
                                                .weight(f2.getWeight()))
                                ).collect(Collectors.toList()))
                );
            } else {
                return q
                        .bool(boolQuery);
            }
        });
        searchRequestBuilder.from(searchToken.getFrom());
        searchRequestBuilder.size(searchToken.getMaxResult());
        searchRequestBuilder.trackTotalHits(new TrackHits.Builder().enabled(true).build());
        if (searchToken.getSortDefinition() != null) {
            searchToken.getSortDefinition().applyToSearchSourceBuilder(searchRequestBuilder);
        }
        return new ElasticSearchRequests(searchRequestBuilder.build(), aggregationsRequest, aggregations, excludedOwnAggregations);
    }

    @Override
    public SearchResultNodeRef search(MetadataSet mds, String query, Map<String, String[]> criteria,
                                      SearchToken searchToken) throws Throwable {

        checkClient();
        MetadataQuery queryData = mds.findQuery(query, MetadataReader.QUERY_SYNTAX_DSL);

        Set<String> authorities;
        if (searchToken.getAuthorityScope() != null && !searchToken.getAuthorityScope().isEmpty()) {
            log.debug("Searching elastic with authority scope: {}", StringUtils.join(searchToken.getAuthorityScope()));
            authorities = new HashSet<>(searchToken.getAuthorityScope());
        } else {
            authorities = getUserAuthorities();
        }
        String user = authenticationService.getCurrentUserName();


        SearchResultNodeRef sr = new SearchResultNodeRef();
        List<NodeRef> data = new ArrayList<>();
        sr.setData(data);
        try {

            ElasticSearchRequests requests = buildSearchRequests(mds, queryData, criteria, searchToken, true);
            List<NodeSearch.Facet> facetsResult = null;
            Map<String, Aggregation> aggregations = requests.getAggregations();
            if (requests.getAggregationsRequest() != null) {
                SearchRequest searchSourceAggs = requests.getAggregationsRequest();
                log.info("query aggs: " + JsonpUtils.toJsonString(searchSourceAggs, new JacksonJsonpMapper()));
                SearchResponse<Map> searchResponseAggregations = LogTime.log("Searching elastic for facets", () -> client.search(searchSourceAggs, Map.class));
                facetsResult = getFacets(mds, queryData, requests.getExcludedOwnAggregations(), searchResponseAggregations);
            }

            SearchRequest searchRequest = requests.getSearchRequest();
            try {
                log.info("query: {}", JsonpUtils.toJsonString(searchRequest, new JacksonJsonpMapper()));
                SearchResponse<Map> searchResponse = LogTime.log("Searching elastic", () -> client.search(searchRequest, Map.class));

                HitsMetadata<Map> hits = searchResponse.hits();
                log.info("result count: {}", hits.total());

                long millisPerm = System.currentTimeMillis();
                boolean isAdmin = AuthorityServiceHelper.isAdmin();
                for (Hit<Map> hit : hits.hits()) {
                    data.add(transformSearchHit(isAdmin, authorities, user, hit.source(), searchToken.isResolveCollections()));
                }
                log.info("permission stuff took:{}", System.currentTimeMillis() - millisPerm);
                if (searchToken.isResolveParents()) {
                    List<Map<String, Object>> sources = hits.hits().stream().map(h -> (Map<String, Object>) h.source()).toList();
                    LogTime.log("Resolving parents", () -> {
                        resolveParents(data, sources, queryData, searchToken, isAdmin, authorities, user);
                        return null;
                    });
                }


                Long total = null;

                if (!searchResponse.suggest().isEmpty()) {
                    List<co.elastic.clients.elasticsearch.core.search.Suggestion<Map>> phraseSuggestion = searchResponse.suggest().get("ngsearchword");
                    if (!phraseSuggestion.isEmpty()) {
                        List<NodeSearch.Suggest> suggests = phraseSuggestion.stream()
                                .filter(co.elastic.clients.elasticsearch.core.search.Suggestion::isPhrase)
                                .map(co.elastic.clients.elasticsearch.core.search.Suggestion::phrase)
                                .map(PhraseSuggest::options)
                                .filter(Objects::nonNull)
                                .flatMap(Collection::stream)
                                .map(x -> {
                                    NodeSearch.Suggest suggest = new NodeSearch.Suggest();
                                    suggest.setText(x.text());
                                    suggest.setHighlighted(x.highlighted());
                                    suggest.setScore(x.score());
                                    return suggest;
                                })
                                .collect(Collectors.toList());
                        suggests.forEach(x -> log.info("SUGGEST:{} {} {}", x.getText(), x.getScore(), x.getHighlighted()));
                        sr.setSuggests(suggests);
                    }
                }

                total = Optional.of(hits).map(HitsMetadata::total).map(TotalHits::value).orElse(0L);
                if (facetsResult == null) {
                    facetsResult = getFacets(mds, queryData, aggregations, searchResponse);
                }
                sr.setFacets(facetsResult);
                sr.setStartIDX(searchToken.getFrom());
                sr.setNodeCount((int) total.longValue());
                //client.close();
            } catch (ElasticsearchException e) {
                log.error("Error running query. The query is logged below for debugging reasons");
                log.error(e.getMessage(), e);
                log.error(JsonpUtils.toJsonString(searchRequest, new JacksonJsonpMapper()));
                throw e;
            }

        } catch (IOException e) {
            log.error(e.getMessage(), e);
        }


        log.info("returning");
        return sr;
    }

    private NodeSearch.Facet getFacet(MetadataSet mds, MetadataQuery queryData, String name, GeoTileGridAggregate pst, Aggregation builder) {
        NodeSearch.Facet facet = new NodeSearch.Facet();
        facet.setProperty(name);
        facet.setValues(pst.buckets().array().stream().map(
                b -> new NodeSearch.Facet.Value(b.key(), b.docCount())
        ).collect(Collectors.toList()));
        return facet;
    }

    private NodeSearch.Facet getFacet(MetadataSet mds, MetadataQuery queryData, String name, StringTermsAggregate pst, Aggregation builder) {
        NodeSearch.Facet facet = new NodeSearch.Facet();
        facet.setProperty(name);
        List<NodeSearch.Facet.Value> values = new ArrayList<>();
        facet.setValues(values);
//        widget.getValues().stream().filter(x->x.getIdentifiableValue().equals("efwef") )

        for (StringTermsBucket b : pst.buckets().array()) {
            if (builder != null && Aggregation.Kind.MultiTerms == builder._kind()) {
                String[] key = b.key().stringValue().split("\\|");
                for (String k : key) {
                    long count = b.docCount();
                    NodeSearch.Facet.Value value = new NodeSearch.Facet.Value();
                    // skip duplicate entries
                    if (values.stream().anyMatch(v -> v.getValue().equals(k))) {
                        continue;
                    }
                    value.setValue(k);
                    value.setCount(count);
                    values.add(value);
                }
            } else {
                String key = b.key().stringValue();
                long count = b.docCount();
                NodeSearch.Facet.Value value = new NodeSearch.Facet.Value();
                value.setValue(key);
                value.setCount(count);
                values.add(value);
            }
        }
        setSumOtherDocCount(queryData, name, pst, facet);
        sortFacetValues(mds, queryData, name, values);
        return facet;
    }

    // permissions, scope ...
    BoolQuery.Builder getGlobalConditions(List<String> authorityScope, List<String> permissions, MetadataQuery query) {
        return getGlobalConditions(authorityScope, permissions, query, null, true);
    }

    BoolQuery.Builder getGlobalConditions(List<String> authorityScope, List<String> permissions, MetadataQuery query, StoreRef storeRef, boolean scoped) {
        return getGlobalConditions(authorityScope, permissions, query, storeRef, scoped, null);
    }

    /**
     * @param scopeRole role to search the active scope with (SearchToken.scopeRole), null for the own role
     */
    BoolQuery.Builder getGlobalConditions(List<String> authorityScope, List<String> permissions, MetadataQuery query, StoreRef storeRef, boolean scoped,
                                          ScopeRole scopeRole) {

        String storeRefProtocol = (storeRef == null) ? "workspace" : storeRef.getProtocol();
        Function<BoolQuery.Builder, BoolQuery.Builder> queryGlobalConditionsFactory = (builder) ->
                ((authorityScope != null && !authorityScope.isEmpty())
                        ? getPermissionsQuery(builder, "permissions.read", new HashSet<>(authorityScope))
                        : getReadPermissionsQuery(builder))
                        .must(must -> must
                                .match(match -> match
                                        .field("nodeRef.storeRef.protocol")
                                        .query(storeRefProtocol)));


        BoolQuery.Builder queryBuilderGlobalConditions = queryGlobalConditionsFactory.apply(QueryBuilders.bool());
        // an empty list requests no additional permissions (the search page always sends one): same as none
        boolean extraPermissions = permissions != null && !permissions.isEmpty();
        // scopes: mds searches inside an active scope see only this scope, the scope filter replaces the acl filter
        Optional<ActiveScope> currentScope = query != null ? getActiveScope() : Optional.empty();
        Optional<ActiveScope> activeScope = authorityScope == null && !extraPermissions ? currentScope : Optional.empty();
        if (activeScope.isPresent()) {
            ActiveScope scope = activeScope.get();

            ScopeRole role = ScopeSearchFilter.searchRole(scope, scopeRole);
            Supplier<Query> aclFilter = () -> Query.of(q -> q.bool(getReadPermissionsQuery(QueryBuilders.bool()).build()));
            Query scopeFilter = ScopeSearchFilter.build(scope, role, aclFilter,
                    role == ScopeRole.EDITOR ? getScopeBaseQueries(scope) : List.of());
            queryBuilderGlobalConditions = QueryBuilders.bool()
                    .must(must -> must.match(match -> match.field("nodeRef.storeRef.protocol").query(storeRefProtocol)))
                    .filter(ScopeSearchFilter.withCollections(scope, scopeFilter, aclFilter));
        }
        // admins have every permission on every node (same as getWritePermissionsQuery / getCoordinatorPermissionsQuery)
        if (extraPermissions && !AuthorityServiceHelper.isAdmin() && !AuthenticationUtil.isRunAsUserTheSystemUser()) {
            // at least one of the permissions (or ownership) must match, otherwise the should clauses only affect scoring
            BoolQuery.Builder permissionsFilter = QueryBuilders.bool().minimumShouldMatch("1").must(must -> must.bool(queryGlobalConditionsFactory::apply));
            String user = authenticationService.getCurrentUserName();
            permissionsFilter.should(should -> should.match(match -> match.field("owner").query(user)));
            for (String permission : permissions) {
                permissionsFilter.should(s -> s.bool(bool -> getPermissionsQuery(bool, "permissions." + permission)));
            }
            queryBuilderGlobalConditions = permissionsFilter;
        }
        // scopes: collections of a scope are only visible inside it (searches with the scope filter handle this above)
        if (query != null && activeScope.isEmpty() && isScopesAvailable()) {
            queryBuilderGlobalConditions.filter(ScopeSearchFilter.collectionsOfScope(currentScope.map(ActiveScope::getScopeId).orElse(null)));
        }

        if (scoped) {
            if (NodeServiceInterceptor.getEduSharingScope() == null) {
                queryBuilderGlobalConditions.mustNot(mustNot -> mustNot.exists(exist -> exist.field("properties.ccm:eduscopename")));
            } else {
                queryBuilderGlobalConditions.must(must -> must.term(term -> term.field("properties.ccm:eduscopename.keyword").value(NodeServiceInterceptor.getEduSharingScope())));
            }
        }
        // mds specialFilter processing on per-query basis
        if (query != null) {
            processSpecialFilters(query, queryBuilderGlobalConditions);
        }
        return queryBuilderGlobalConditions;
    }

    private boolean isScopesAvailable() {
        return scopeContextResolver != null && scopeContextResolver.getIfAvailable() != null;
    }

    private Optional<ActiveScope> getActiveScope() {
        ScopeContextResolver resolver = scopeContextResolver == null ? null : scopeContextResolver.getIfAvailable();
        return resolver == null ? Optional.empty() : resolver.resolve();
    }

    /**
     * the stored base queries of the scope as elastic queries (OR-combined by the caller). A broken query is skipped
     * and logged instead of breaking every search of the scope
     */
    private List<Query> getScopeBaseQueries(ActiveScope scope) {
        ScopeBaseQuery baseQuery = scope.getDefinition().getBaseQuery();
        if (baseQuery == null || baseQuery.getQueries() == null) {
            return List.of();
        }
        List<Query> result = new ArrayList<>();
        for (ScopeBaseQuery.Query stored : baseQuery.getQueries()) {
            try {
                MetadataSet mds = MetadataHelper.getMetadataset(ApplicationInfoList.getHomeRepository(),
                        StringUtils.defaultIfBlank(stored.getMds(), CCConstants.metadatasetdefault_id));
                MetadataQuery queryData = mds.findQuery(stored.getQuery(), MetadataReader.QUERY_SYNTAX_DSL);
                Map<String, String[]> criteria = new HashMap<>();
                if (stored.getCriteria() != null) {
                    stored.getCriteria().forEach((key, values) -> criteria.put(key, values.toArray(new String[0])));
                }
                result.add(toScopeBaseQuery(mds.getQueries(MetadataReader.QUERY_SYNTAX_DSL), queryData, criteria));
            } catch (Throwable t) {
                log.warn("could not resolve base query {} of scope {}: {}", stored.getQuery(), scope.getScopeId(), t.getMessage());
            }
        }
        return result;
    }

    /**
     * one stored base query of a scope: like the regular search, the parameters (and the mds base query) are split
     * into a filter part (asFilter, the default) and a query part (asFilter="false", e.g. the full text), both apply
     */
    static Query toScopeBaseQuery(MetadataQueries queries, MetadataQuery queryData, Map<String, String[]> criteria) {
        BoolQuery filter = MetadataElasticSearchHelper.getElasticSearchQuery(new SearchToken(), queries, queryData, criteria, true).build();
        BoolQuery query = MetadataElasticSearchHelper.getElasticSearchQuery(new SearchToken(), queries, queryData, criteria, false).build();
        return Query.of(q -> q.bool(b -> b.filter(f -> f.bool(filter)).must(m -> m.bool(query))));
    }

    private static void processSpecialFilters(MetadataQuery query, BoolQuery.Builder queryBuilderGlobalConditions) {
        for (MetadataQuery.SpecialFilter filter : query.getSpecialFilter()) {
            // we use "path" instead of "fullpath" since query performance of wildcard queries is worse
            if (MetadataQuery.SpecialFilter.exclude_system_folder.equals(filter)) {
                queryBuilderGlobalConditions.mustNot(mustNot -> mustNot.match(wild -> wild.field("path").query(SystemFolder.getSystemFolderBase().getId())));
            } else if (MetadataQuery.SpecialFilter.exclude_sites_folder.equals(filter)) {
                queryBuilderGlobalConditions.mustNot(mustNot -> mustNot.match(wild -> wild.field("path").query(SystemFolder.getSitesFolder().getId())));
            } else if (MetadataQuery.SpecialFilter.exclude_people_folder.equals(filter)) {
                org.alfresco.service.cmr.repository.NodeRef personFolder = SystemFolder.getPersonFolder();
                if (personFolder != null) {
                    queryBuilderGlobalConditions.mustNot(mustNot -> mustNot.match(wild -> wild.field("path").query(SystemFolder.getPersonFolder().getId())));
                } else {
                    log.warn("People folder unknown, elastic query is skipping special filter");
                }
            }
        }
    }

    public Set<String> getUserAuthorities() {
        Set<String> authorities = authorityService.getAuthorities();
        authorities.add(CCConstants.AUTHORITY_GROUP_EVERYONE);
        if (!AuthenticationUtil.isRunAsUserTheSystemUser()) {
            authorities.add(AuthenticationUtil.getFullyAuthenticatedUser());
        }
        return authorities;
    }

    public List<String> hasPermissions(String nodeId, List<String> permissions) {
        List<String> result = hasCollectionPermissionsOnNode(nodeId, permissions);
        if (!result.isEmpty()) return result;

//        BoolQueryBuilder checkIsChildObjectQuery = QueryBuilders.boolQuery()
//                .must(QueryBuilders.termQuery("properties.sys:node-uuid", nodeId))
//                .must(QueryBuilders.termQuery("aspects", "ccm:io_childobject"));
//        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder();
//        searchSourceBuilder.query(checkIsChildObjectQuery);
//        SearchRequest request = new SearchRequest("workspace");
//        request.source(searchSourceBuilder);
        try {
            SearchResponse<Map> searchResult = client
                    .withTransportOptions(this::getRequestOptions)
                    .search(req -> req
                            .index(WORKSPACE_INDEX)
                            .trackTotalHits(t -> t.enabled(true))
                            .query(query -> query
                                    .bool(checkIsChildObjectQuery -> checkIsChildObjectQuery
                                            .must(must -> must.term(term -> term.field("properties.sys:node-uuid").value(nodeId)))
                                            .must(must -> must.term(term -> term.field("aspects").value("ccm:io_childobject"))))), Map.class);

            if (searchResult.hits().total() == null || searchResult.hits().total().value() == 0) {
                return Collections.emptyList();
            }

            Map source = searchResult.hits().hits().get(0).source();
            if (source == null) {
                return Collections.emptyList();
            }

            Map parentRef = (Map) source.get("parentRef");
            String parentId = (String) parentRef.get("id");
            return hasCollectionPermissionsOnNode(parentId, permissions);
        } catch (IOException e) {
            log.error(e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    /**
     * returns true if the user has the given permission on the node via indirect access inside a collection
     *
     */
    private List<String> hasCollectionPermissionsOnNode(String nodeId, List<String> permissions) {
        try {
            checkClient();
            // fetch the node
            SearchResponse<Map> searchResult = client
                    .withTransportOptions(this::getRequestOptions)
                    .search(request -> request
                            .index(WORKSPACE_INDEX)
                            .size(1)
                            .trackTotalHits(t -> t.count(2))
                            .query(query -> query
                                    .bool(bool -> bool
                                            .must(must -> must.bool(this::getCollectionPermissionsQuery))
                                            .must(must -> must.term(term -> term.field("properties.sys:node-uuid").value(nodeId))))), Map.class);
            if (searchResult.hits().total() != null && searchResult.hits().total().value() == 1) {
                // check & handle restricted access
                Map data = (Map) searchResult.hits().hits().get(0).source().get("properties");
                String restrictedAccess = (String) data.get(CCConstants.getValidLocalName(CCConstants.CCM_PROP_RESTRICTED_ACCESS));
                List<String> restrictedAccessPermissions = (List<String>) data.get(CCConstants.getValidLocalName(CCConstants.CCM_PROP_RESTRICTED_ACCESS_PERMISSIONS));
                return PermissionServiceHelper.getEffectivePermissions(
                        nodeId,
                        restrictedAccessPermissions,
                        Boolean.parseBoolean(restrictedAccess)
                ).stream().filter(permissions::contains).collect(Collectors.toList());
            } else {
                long hits = searchResult.hits().total() == null ? 0 : searchResult.hits().total().value();
                if(hits == 0) {
                    log.debug("Permission query matched more than no node {}", nodeId);
                } else {
                    log.warn("Permission query matched more than one node {} ({} matches) {}", nodeId, hits, StringUtils.join(permissions));
                }
            }
        } catch (Exception e) {
            log.error(e.getMessage(), e);
        }

        return Collections.emptyList();
    }

    /**
     * resolveParents: sets the parent collections of every result (highest readable collection first, direct parent last).
     * The ancestor ids of all results (from "path", the primary path) are fetched deduplicated with one ids query.
     * It applies the global conditions of the search (permissions, scope, scope role, edu scope, special filters of the query),
     * but neither the base query nor the criteria of the mds query (the parents do not need to match the search).
     * The path ends at the first ancestor which is no collection (e.g. the user home). A collection the user can not read
     * (or which is outside the active scope) is a gap: null in the path, the path continues above it.
     * Only results which are collections themselves get parents, all others get an empty list.
     * Shared parents are the same NodeRef instance in every path.
     *
     * @param data    the transformed results, same order as sources
     * @param sources the elastic sources of the results
     */
    void resolveParents(List<NodeRef> data, List<Map<String, Object>> sources, MetadataQuery queryData, SearchToken searchToken,
                        boolean isAdmin, Set<String> authorities, String user) throws IOException {
        List<List<String>> paths = new ArrayList<>(sources.size());
        Set<String> ids = new LinkedHashSet<>();
        for (int i = 0; i < sources.size(); i++) {
            List<String> path = isCollection(sources.get(i))
                    ? getAncestorIds(sources.get(i), data.get(i).getNodeId())
                    : List.of();
            paths.add(path);
            ids.addAll(path);
        }
        // all collections among the ids, readable ones are transformed, the others are only known as collections (gaps)
        Set<String> collections = new HashSet<>();
        Map<String, NodeRef> readable = new HashMap<>();
        if (!ids.isEmpty()) {
            SearchRequest request = buildParentsRequest(ids, queryData, searchToken);
            log.debug("parents query: {}", JsonpUtils.toJsonString(request, new JacksonJsonpMapper()));
            SearchResponse<Map> response = client.withTransportOptions(this::getRequestOptions).search(request, Map.class);
            for (Hit<Map> hit : response.hits().hits()) {
                collections.add(hit.id());
                if (hit.matchedQueries() != null && hit.matchedQueries().containsKey(PARENTS_READABLE_QUERY)) {
                    readable.put(hit.id(), transformSearchHit(isAdmin, authorities, user, hit.source(), false));
                }
            }
            log.debug("parents: {} ids, {} collections, {} readable", ids.size(), collections.size(), readable.size());
        }
        for (int i = 0; i < data.size(); i++) {
            List<String> path = paths.get(i);
            LinkedList<NodeRef> resolved = new LinkedList<>();
            // from the direct parent upwards, until the first one which is no collection
            for (int j = path.size() - 1; j >= 0 && collections.contains(path.get(j)); j--) {
                // a collection the user can not read stays a gap (null)
                resolved.addFirst(readable.get(path.get(j)));
            }
            data.get(i).setParents(new ArrayList<>(resolved));
        }
    }

    /**
     * is the indexed node a collection (ccm:map with the collection aspect), references and proposals are not
     */
    static boolean isCollection(Map<String, Object> source) {
        return source != null
                && CCConstants.getValidLocalName(CCConstants.CCM_TYPE_MAP).equals(source.get("type"))
                && source.get("aspects") instanceof Collection<?> aspects
                && aspects.contains(CCConstants.getValidLocalName(CCConstants.CCM_ASPECT_COLLECTION));
    }

    /**
     * the ancestor ids of an indexed node (root first), without the node itself
     */
    static List<String> getAncestorIds(Map<String, Object> source, String nodeId) {
        Object path = source == null ? null : source.get("path");
        List<String> result = new ArrayList<>();
        if (path instanceof Collection<?> elements) {
            elements.forEach(e -> result.add(String.valueOf(e)));
        } else if (source != null && source.get("fullpath") instanceof String fullpath && !fullpath.isEmpty()) {
            result.addAll(Arrays.asList(fullpath.split("/")));
        }
        result.removeIf(id -> id.isEmpty() || id.equals(nodeId));
        return result;
    }

    static final String PARENTS_READABLE_QUERY = "readable";

    /**
     * the query for the parents of {@link #resolveParents}: all collections among the given ids. The global conditions of the
     * search (but no additional permissions: reading is enough for a parent) are a named query ({@link #PARENTS_READABLE_QUERY}),
     * so the hits tell if the collection is readable. Hits which do not match it must not be returned to the user
     */
    SearchRequest buildParentsRequest(Set<String> ids, MetadataQuery queryData, SearchToken searchToken) {
        StoreRef storeRef = (searchToken.getStoreName() != null && searchToken.getStoreProtocol() != null) ? new StoreRef(searchToken.getStoreProtocol(), searchToken.getStoreName()) : null;
        BoolQuery globalConditions = getGlobalConditions(searchToken.getAuthorityScope(), null, queryData, storeRef, true, searchToken.getScopeRole()).build();
        return SearchRequest.of(req -> req
                .index(WORKSPACE_INDEX)
                .size(ids.size())
                .source(src -> src.filter(filter -> filter.excludes(appendDefaultExcludes(searchToken.getExcludes()))))
                .query(q -> q.bool(b -> b
                        .filter(f -> f.ids(i -> i.values(new ArrayList<>(ids))))
                        .filter(f -> f.term(t -> t.field("type").value(CCConstants.getValidLocalName(CCConstants.CCM_TYPE_MAP))))
                        .filter(f -> f.term(t -> t.field("aspects").value(CCConstants.getValidLocalName(CCConstants.CCM_ASPECT_COLLECTION))))
                        .should(sh -> sh.bool(bq -> bq.filter(f -> f.bool(globalConditions)).queryName(PARENTS_READABLE_QUERY))))));
    }

    public NodeRef transformSearchHit(boolean isAdmin, Set<String> authorities, String user, Map hit, boolean resolveCollections) {
        try {
            return this.transform(NodeRefImpl.class, isAdmin, authorities, user, hit, resolveCollections);
        } catch (IllegalAccessException | InstantiationException | NoSuchMethodException |
                 InvocationTargetException e) {
            throw new RuntimeException(e);
        }
    }

    private <T extends NodeRefImpl> T transform(Class<T> clazz, boolean isAdmin, Set<String> authorities, String user, Map<String, Object> sourceAsMap, boolean resolveCollections) throws IllegalAccessException, InstantiationException, NoSuchMethodException, InvocationTargetException {
        Map<String, MetadataSet> mdsCache = new HashMap<>();
        String currentLocale = authTool.getCurrentLocale();

        Map<String, Serializable> properties = (Map) sourceAsMap.get("properties");

        Map nodeRef = (Map) sourceAsMap.get("nodeRef");
        String nodeId = (String) nodeRef.get("id");

        Map parentRef = (Map) sourceAsMap.get("parentRef");
        String parentId = (parentRef != null) ? (String) parentRef.get("id") : null;


        Map storeRef = (Map) nodeRef.get("storeRef");
        String protocol = (String) storeRef.get("protocol");
        String identifier = (String) storeRef.get("identifier");

        Map<String, Object> props = new HashMap<>();

        for (Map.Entry<String, Serializable> entry : properties.entrySet()) {

            Serializable value = null;
            // TODO: transform to ValueTool.toMultivalue
            if (entry.getValue() instanceof ArrayList) {
                ArrayList<?> list = (ArrayList<?>) entry.getValue();
                if (list.size() > 1 && list.get(0) instanceof String) {
                    value = ValueTool.toMultivalue(list.toArray(new String[0]));
                } else if (list.size() == 1) {
                    value = (Serializable) ((ArrayList<?>) entry.getValue()).get(0);
                }
            } else {
                value = entry.getValue();
            }
            if (entry.getKey().equals("ccm:mediacenter")) {
                List<Map<String, Object>> mediacenterStatus = (List<Map<String, Object>>) entry.getValue();
                ArrayList<String> result = new ArrayList<>();
                for (Map<String, Object> mcSt : mediacenterStatus) {
                    Gson gson = new Gson();
                    String json = gson.toJson(mcSt);
                    result.add(json);
                }
                value = ValueTool.toMultivalue(result.toArray(new String[0]));
            }
            if (entry.getKey().equals("cm:created") || entry.getKey().equals("cm:modified") && value != null) {
                props.put(CCConstants.getValidGlobalName(entry.getKey()) + CCConstants.LONG_DATE_SUFFIX, ((Long) value).toString());
            }
            props.put(CCConstants.getValidGlobalName(entry.getKey()), value);

            // metadataset translation
            Map<String, Serializable> i18n = (Map<String, Serializable>) sourceAsMap.get("i18n");
            if (i18n != null) {
                Map<String, Serializable> i18nProps = (Map<String, Serializable>) i18n.get(currentLocale);
                if (i18nProps != null) {
                    List<String> displayNames = (List<String>) i18nProps.get(entry.getKey());
                    if (displayNames != null) {
                        props.put(CCConstants.getValidGlobalName(entry.getKey()) + CCConstants.DISPLAYNAME_SUFFIX, String.join(CCConstants.MULTIVALUE_SEPARATOR, displayNames));
                    }
                }
            } else {
                try {
                    String mdsId = (String) properties.getOrDefault(
                            CCConstants.getValidLocalName(CCConstants.CM_PROP_METADATASET_EDU_METADATASET),
                            CCConstants.metadatasetdefault_id);
                    MetadataSet mds = mdsCache.get(mdsId);
                    if (mds == null) {
                        mds = MetadataHelper.getMetadataset(
                                ApplicationInfoList.getHomeRepository(),
                                mdsId
                        );
                        mdsCache.put(mdsId, mds);
                    }

                    MetadataHelper.addVirtualDisplaynameProperties(mds, props);
                } catch (Throwable t) {
                    log.info("Could not resolve displaynames: " + t.getMessage());
                }
            }
        }
        props.put(CCConstants.NODETYPE, sourceAsMap.get("type"));


        // add children as NodeRefs to NodeRef (TODO KEEP ATTENTION TO PERMISSIONS ON CHILDREN! THEY ARE NOT PROVED)
        List<Map<String, Object>> childrenProperties = Optional.ofNullable((List<Map<String, Object>>) sourceAsMap.get("children"))
                .orElse(Collections.emptyList());

        List<NodeRef> children = childrenProperties.stream()
                .map(CheckedFunction.wrap(x -> transform(NodeRefImpl.class, isAdmin, authorities, user, x, false), null))
                .filter(Objects::nonNull)
                .map(NodeRef.class::cast)
                .toList();

        int childIOCount = 0;
        int usageCount = 0;
        int commentCount = 0;
        for (Map<String, Object> child : childrenProperties) {
            String type = (String) child.get("type");
            List<String> aspects = (List<String>) child.get("aspects");
            if (CCConstants.getValidLocalName(CCConstants.CCM_TYPE_IO).equals(type)
                    && aspects.contains(CCConstants.getValidLocalName(CCConstants.CCM_ASPECT_IO_CHILDOBJECT))) {
                childIOCount++;
            }
            if (CCConstants.getValidLocalName(CCConstants.CCM_TYPE_USAGE).equals(type)) {
                usageCount++;
            }
            if (CCConstants.getValidLocalName(CCConstants.CCM_TYPE_COMMENT).equals(type)) {
                commentCount++;
            }
        }
        if (childIOCount > 0) {
            props.put(CCConstants.VIRT_PROP_CHILDOBJECTCOUNT, childIOCount);
        }
        if (usageCount > 0) {
            props.put(CCConstants.VIRT_PROP_USAGECOUNT, usageCount);
        }
        if (commentCount > 0) {
            props.put(CCConstants.VIRT_PROP_COMMENTCOUNT, commentCount);
        }


        org.alfresco.service.cmr.repository.NodeRef alfNodeRef = new org.alfresco.service.cmr.repository.NodeRef(new StoreRef(protocol, identifier), nodeId);
        String contentUrl = URLHelper.getNgRenderNodeUrl(nodeId, null);
        contentUrl = URLTool.addOAuthAccessToken(contentUrl);
        props.put(CCConstants.CONTENTURL, contentUrl);

        if (sourceAsMap.get("content") != null) {
            props.put(CCConstants.DOWNLOADURL, URLTool.getDownloadServletUrl(alfNodeRef.getId(), null, true));
        }

        if (parentId != null) {
            props.put(CCConstants.VIRT_PROP_PRIMARYPARENT_NODEID, parentId);
        }

        T eduNodeRef = clazz.getConstructor().newInstance();
        eduNodeRef.setType(CCConstants.getValidGlobalName((String)sourceAsMap.get("type")));
        eduNodeRef.setOrigin(NodeRef.Origin.Elasticsearch);
        eduNodeRef.setRepositoryId(ApplicationInfoList.getHomeRepository().getAppId());
        eduNodeRef.setStoreProtocol(protocol);
        eduNodeRef.setStoreId(identifier);
        eduNodeRef.setNodeId(nodeId);
        eduNodeRef.setChildren(children);
        eduNodeRef.setAspects(((List<String>) sourceAsMap.get("aspects")).
                stream().map(CCConstants::getValidGlobalName).filter(Objects::nonNull).collect(Collectors.toList()));

        Map<String, Boolean> permissions = new HashMap<>();
        permissions.put(CCConstants.PERMISSION_READ, true);
        GuestConfig guestConfig = guestService.getCurrentGuestConfig();
        long millis = System.currentTimeMillis();
        eduNodeRef.setIsPublic(false);
        Map<String, List<String>> permissionsElastic = (Map) sourceAsMap.get("permissions");
        String owner = (String) sourceAsMap.get("owner");
        eduNodeRef.setSharedWithOthers(permissionsElastic != null && permissionsElastic.values().stream()
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .anyMatch(a -> !a.equals(owner) && !a.equals(CCConstants.AUTHORITY_ROLE_OWNER)));
        if (permissionsElastic != null) {
            for (Map.Entry<String, List<String>> entry : permissionsElastic.entrySet()) {
                if ("read".equals(entry.getKey())) {
                    continue;
                }
                if (!eduNodeRef.getIsPublic() && guestConfig != null && guestConfig.isEnabled() && entry.getValue().contains(CCConstants.AUTHORITY_GROUP_EVERYONE)) {
                    PermissionReference pr = permissionsModelDAO.getPermissionReference(null, entry.getKey());
                    Set<PermissionReference> granteePermissions = permissionsModelDAO.getGranteePermissions(pr);
                    eduNodeRef.setIsPublic(granteePermissions.stream().anyMatch(p -> p.getName().equals(CCConstants.PERMISSION_READ_ALL)));
                }
                if (isAdmin || authorities.stream().anyMatch(s -> entry.getValue().contains(s))
                        || entry.getValue().contains(user)) {
                    //get fine grained permissions
                    PermissionReference pr = permissionsModelDAO.getPermissionReference(null, entry.getKey());
                    Set<PermissionReference> granteePermissions = permissionsModelDAO.getGranteePermissions(pr);
                    for (String perm : PermissionServiceHelper.PERMISSIONS) {
                        for (PermissionReference pRef : granteePermissions) {
                            if (pRef.getName().equals(perm)) {
                                permissions.put(perm, true);
                            }
                        }
                    }
                }
            }
        } else {
            log.warn("permissionsElastic is null for {}", identifier);
        }

        // @TODO: remove all of this from/to multivalue
        ValueTool.getMultivalue(props);
        PropertiesGetInterceptor.PropertiesContext propertiesContext = PropertiesInterceptorFactory.getPropertiesContext(
                alfNodeRef, props, eduNodeRef.getAspects(),
                permissions,
                sourceAsMap,
                null
        );
        for (PropertiesGetInterceptor i : PropertiesInterceptorFactory.getPropertiesGetInterceptors()) {
            props = new HashMap<>(i.beforeDeliverProperties(propertiesContext));
        }
        // TODO: remove all of this from/to multivalue
        ValueTool.toMultivalue(props);
        eduNodeRef.setProperties(props);

        eduNodeRef.setOwner((String) sourceAsMap.get("owner"));

        Map preview = (Map) sourceAsMap.get("preview");
        if (preview != null && preview.get("small") != null) {
            eduNodeRef.setPreview(
                    new NodeRefImpl.PreviewImpl(
                            (String) preview.get("mimetype"),
                            Base64.getDecoder().decode((String) preview.get("small")),
                            (String) preview.get("type"),
                            (Boolean) preview.get("icon")
                    )
            );
        }

        List<Contributor> contributorsResult = new ArrayList<>();
        List contributors = (List) sourceAsMap.get("contributor");
        if (contributors != null) {
            for (Object contributor : contributors) {
                Map c = (Map) contributor;
                Contributor contributorResult = new Contributor();
                contributorResult.setProperty((String) c.get("property"));
                contributorResult.setEmail((String) c.get("email"));
                contributorResult.setFirstname((String) c.get("firstname"));
                contributorResult.setLastname((String) c.get("lastname"));
                contributorResult.setOrg((String) c.get("org"));
                contributorResult.setVcard((String) c.get("vcard"));
                contributorsResult.add(contributorResult);
            }
        }
        eduNodeRef.setContributors(contributorsResult);


        if (isAdmin || user.equals(owner)) {
            permissions.put(CCConstants.PERMISSION_CC_PUBLISH, true);
            PermissionReference pr = permissionsModelDAO.getPermissionReference(null, "FullControl");
            Set<PermissionReference> granteePermissions = permissionsModelDAO.getGranteePermissions(pr);
            for (String perm : PermissionServiceHelper.PERMISSIONS) {
                for (PermissionReference pRef : granteePermissions) {
                    if (pRef.getName().equals(perm)) {
                        permissions.put(perm, true);
                    }
                }
            }

            //Set<PermissionReference> granteePermissions = permissionModel.getGranteePermissions(pr);
            //Set<PermissionReference> immediateGranteePermissions = permissionModel.getImmediateGranteePermissions(pr);

        }
        // check if user has access via any collection and grant him all usage permissions
        processCollectionUsagePermissions(authorities, user, sourceAsMap, permissions);

        eduNodeRef.setPermissions(permissions);
        boolean isProposal = sourceAsMap.get("type").equals(CCConstants.getValidLocalName(CCConstants.CCM_TYPE_COLLECTION_PROPOSAL));
        if (resolveCollections) {
            List<Map<String, Object>> collections = (List) sourceAsMap.get("collections");
            if (collections != null) {
                for (Map<String, Object> collection : collections) {
                    String colOwner = (String) collection.get("owner");
                    boolean hasPermission = user.equals(colOwner) || isAdmin;
                    if (!hasPermission) {
                        Map<String, List<String>> colPermissionsElastic = (Map) collection.get("permissions");
                        for (Map.Entry<String, List<String>> entry : colPermissionsElastic.entrySet()) {
                            if ("read".equals(entry.getKey())) {
                                hasPermission = entry.getValue().stream().anyMatch(s -> authorities.contains(s) || s.equals(user));
                                break;
                            }
                        }
                    }
                    if (hasPermission) {
                        CollectionRefImpl transform = transform(CollectionRefImpl.class, isAdmin, authorities, user, collection, false);
                        if (isProposal) {
                            transform.setRelationType(CollectionRef.RelationType.Proposal);
                        }
                        eduNodeRef.getUsedInCollections().add(transform);
                    }
                }
            }
        }
        if (isProposal && sourceAsMap.containsKey("original")) {
            eduNodeRef.getRelations().put(
                    NodeRefImpl.Relation.Original,
                    transform(NodeRefImpl.class, isAdmin, authorities, user, (Map) sourceAsMap.get("original"), false)
            );
        }
        if (eduNodeRef instanceof CollectionRefImpl) {
            CollectionRefImpl collectionRef = (CollectionRefImpl) eduNodeRef;
            Map<String, Object> relation = (Map) sourceAsMap.get("relation");
            if (relation != null) {
                // @TODO: transform relation type
                Map<String, Object> relationProps = (Map) relation.get("properties");
                if (relationProps.containsKey(CCConstants.getValidLocalName(CCConstants.CCM_PROP_COLLECTION_PROPOSAL_STATUS))) {
                    collectionRef.setRelationType(CollectionRef.RelationType.Proposal);
                } else {
                    collectionRef.setRelationType(CollectionRef.RelationType.Usage);
                }
                collectionRef.setRelationNode(transform(NodeRefImpl.class, isAdmin, authorities, user, relation, false));
            }
        }
        long permMillisSingle = (System.currentTimeMillis() - millis);
        return eduNodeRef;
    }

    /**
     * check if the user has permissions on this element via a collection and give him all permissions as it is an usage access
     */
    private static void processCollectionUsagePermissions(Set<String> authorities, String user, Map<String, Object> sourceAsMap, Map<String, Boolean> permissions) {
        if (permissions.size() == 1) {
            List<Map<String, Object>> collections = (List<Map<String, Object>>) sourceAsMap.get("collections");
            for (Map<String, Object> collection : Optional.ofNullable(collections).orElse(Collections.emptyList())) {
                Map<String, List<String>> collectionPermissions = (Map<String, List<String>>) collection.get("permissions");
                if (Optional.ofNullable(collectionPermissions).orElse(Collections.emptyMap()).entrySet().stream().filter(p ->
                        // check the consumer, collaborator or coordinator lists
                        Arrays.asList(CCConstants.PERMISSION_CONSUMER, CCConstants.PERMISSION_COLLABORATOR, CCConstants.PERMISSION_COORDINATOR).contains(p.getKey())
                ).anyMatch(
                        // and if the user has one of this rights
                        (entry) ->
                                authorities.stream().anyMatch(s -> entry.getValue().contains(s))
                                        || entry.getValue().contains(user))) {
                    permissions.putAll(
                            CCConstants.getUsagePermissions().stream().collect(
                                    Collectors.toMap(o -> o, (o) -> true)
                            ));
                    break;
                }
            }
        }
    }

    enum CONTRIBUTOR_PROP {firstname, lastname, email, url, uid}

    /**
     * @deprecated Replaced by the managed contributor registry
     * ({@link org.edu_sharing.service.contributor.ContributorService#search}). Kept only for backwards
     * compatibility; the contributor autocomplete no longer calls this.
     */
    @Deprecated
    @Override
    public Set<SearchVCard> searchContributors(String suggest, List<String> fields, List<String> contributorProperties, ContributorKind contributorKind) throws IOException {
        checkClient();

        List<String> searchFields = new ArrayList<>();
        if (fields == null || fields.isEmpty()) {
            for (CONTRIBUTOR_PROP att : CONTRIBUTOR_PROP.values()) {
                searchFields.add("contributor." + att.name());
            }
        } else {
            for (String f : fields) {
                if (Stream.of(CONTRIBUTOR_PROP.values()).anyMatch(v -> v.name().equals(f))) {
                    searchFields.add("contributor." + f);
                }
            }
        }
        final BoolQuery.Builder contributorQuery = QueryBuilders.bool();
        for (String searchField : searchFields) {
            final String search = suggest.contains("*") ? suggest : String.format("*%s*", suggest);
            contributorQuery.should(should -> should.wildcard(wc -> wc.field(searchField).value(search)));
        }

        if (!contributorProperties.isEmpty()) {
            contributorQuery.must(must -> must.bool(bool -> bool
                    .minimumShouldMatch("1")
                    .should(should -> {
                        contributorProperties.forEach(prop -> should.term(term -> term.field("contributor.property").value(prop)));
                        return should;
                    })));
        }

        if (contributorKind == ContributorKind.ORGANIZATION) {
            contributorQuery.must(must -> must.bool(bool -> bool
                    .should(should -> should.exists(exists -> exists.field("contributor.X-ROR")))
                    .should(should -> should.exists(exists -> exists.field("contributor.X-Wikidata")))
                    .minimumShouldMatch("1")));
        } else {
            contributorQuery.must(must -> must.bool(bool -> bool
                    .should(should -> should.exists(exists -> exists.field("contributor.X-ORCID")))
                    .should(should -> should.exists(exists -> exists.field("contributor.X-GND-URI")))
                    .minimumShouldMatch("1")));
        }

        SearchRequest searchRequest = SearchRequest.of(req -> req
                .index(WORKSPACE_INDEX)
                .from(0)
                .size(0)
                .trackTotalHits(track -> track.enabled(true))
                .sort(sort -> sort.score(score -> score.order(SortOrder.Desc)))
                .aggregations("contributor", aggr -> aggr
                        .nested(nes -> nes.path("contributor"))
                        .aggregations("vcard", vcardAggr -> vcardAggr
                                .terms(term -> term
                                        .field("contributor.vcard")
                                        .size(100))))
                .query(query -> query
                        .nested(nested -> nested
                                .path("contributor")
                                .query(nq -> nq
                                        .bool(contributorQuery.build())))));

        log.info("Query: {}", searchRequest);
        SearchResponse<Map> searchResponse = client
                .withTransportOptions(this::getRequestOptions)
                .search(searchRequest, Map.class);

        Aggregate aggregation = searchResponse.aggregations()
                .get("contributor")
                .nested()
                .aggregations()
                .get("vcard");

        VCardEngine engine = new VCardEngine();
        return aggregation.sterms().buckets().array().stream().
                map(StringTermsBucket::key)
                // this would be nicer via elastic "include" feature, however, it seems to be a pain with the java library
                .filter(k -> Arrays.stream(suggest.toLowerCase().split(" ")).allMatch(t -> k.stringValue().toLowerCase().contains(t)))
                .filter(k -> {
                    try {
                        VCard vcard = engine.parse(k.stringValue());
                        if (contributorKind == ContributorKind.ORGANIZATION) {
                            return vcard.getExtendedTypes().stream().map(ExtendedType::getExtendedName).anyMatch(
                                    (e) -> e.equals("X-ROR") || e.equals("X-Wikidata")
                            );
                        } else {
                            return vcard.getExtendedTypes().stream().map(ExtendedType::getExtendedName).anyMatch(
                                    (e) -> e.equals("X-ORCID") || e.equals("X-GND-URI")
                            );
                        }
                    } catch (Exception ignored) {
                        return false;
                    }
                })
                .map((k) -> new SearchVCard(k.stringValue())).
                collect(Collectors.toCollection(HashSet::new));
    }

    /**
     * Enumerate ALL distinct contributor vcard strings in the index that carry a persistent X- id
     * (X-ORCID / X-GND-URI / X-ROR / X-Wikidata - same filter the autocomplete uses). A filter
     * sub-aggregation restricts the nested contributor docs to those with an X- id already in ES, so
     * we never page through the (potentially millions of) contributors without one. Fully paginated
     * via the composite after-key - not capped like the terms aggregation used for autocomplete.
     */
    @Override
    public Set<String> getAllContributorVCards() throws IOException {
        checkClient();
        Set<String> result = new HashSet<>();
        Map<String, FieldValue> afterKey = null;
        do {
            final Map<String, FieldValue> after = afterKey;
            SearchRequest searchRequest = SearchRequest.of(req -> req
                    .index(WORKSPACE_INDEX)
                    .size(0)
                    .aggregations("contributor", aggr -> aggr
                            .nested(nes -> nes.path("contributor"))
                            .aggregations("withId", filtered -> filtered
                                    .filter(f -> f.bool(b -> b
                                            .minimumShouldMatch("1")
                                            .should(s -> s.exists(e -> e.field("contributor.X-ORCID")))
                                            .should(s -> s.exists(e -> e.field("contributor.X-GND-URI")))
                                            .should(s -> s.exists(e -> e.field("contributor.X-ROR")))
                                            .should(s -> s.exists(e -> e.field("contributor.X-Wikidata")))))
                                    .aggregations("vcards", vcardAggr -> vcardAggr
                                            .composite(comp -> {
                                                comp.size(1000)
                                                        .sources(NamedValue.of("vcard",
                                                                CompositeAggregationSource.of(src -> src
                                                                        .terms(t -> t.field("contributor.vcard")))));
                                                if (after != null) {
                                                    comp.after(after);
                                                }
                                                return comp;
                                            })))));

            log.info("Query: {}", searchRequest);
            SearchResponse<Map> searchResponse = client
                    .withTransportOptions(this::getRequestOptions)
                    .search(searchRequest, Map.class);

            CompositeAggregate composite = searchResponse.aggregations()
                    .get("contributor").nested()
                    .aggregations().get("withId").filter()
                    .aggregations().get("vcards").composite();

            List<CompositeBucket> buckets = composite.buckets().array();
            if (buckets.isEmpty()) {
                break;
            }
            for (CompositeBucket bucket : buckets) {
                FieldValue value = bucket.key().get("vcard");
                if (value != null && value.isString()) {
                    result.add(value.stringValue());
                }
            }
            afterKey = composite.afterKey();
        } while (afterKey != null && !afterKey.isEmpty());
        return result;
    }

    // TODO should we generalize this? Just a dirty hack
    public void deleteUserActivitiesByUsername(String username) {
        try {
            deleteByQuery(DeleteByQueryRequest.of(x -> x
                    .query(q -> q
                            .bool(b -> b
                                    .should(s -> s.match(m -> m.field("userEvent.initiator").query(username)))
                                    .should(s -> s.match(m -> m.field("userEvent.receiver").query(username)))
                            ))));
        } catch (IOException e) {
            log.error("Could not delete activities for user " + username, e);
            throw new RuntimeException(e);
        }

    }

    public DeleteResponse deleteNative(DeleteRequest deleteRequest) throws IOException {
        checkClient();
        return client.withTransportOptions(this::getRequestOptions).delete(deleteRequest);
    }

    public DeleteByQueryResponse deleteByQuery(DeleteByQueryRequest deleteByQueryRequest) throws IOException {
        checkClient();
        return client.withTransportOptions(this::getRequestOptions).deleteByQuery(deleteByQueryRequest);
    }

    public SearchResponse<Map> searchNative(SearchRequest searchRequest) throws IOException {
        checkClient();
        return client.withTransportOptions(this::getRequestOptions).search(searchRequest, Map.class);
    }

    private static final int SITEMAP_WALK_SIZE = 10000;

    /**
     * @param sourceIncludes the _source fields to load, null to not load the _source at all
     * @param docValueFields fields to read from the doc values (null for none), cheaper than loading the _source.
     *                       Properties are mapped as text, only their sub fields (.number, .date) have doc values.
     */
    private SearchRequest getSitemapRequest(ContentType contentType, Long afterDbid, int size, List<String> sourceIncludes, List<String> docValueFields) {
        BoolQuery.Builder conditions = getGlobalConditions(null, null, null, null, true);
        conditions.must(getContentTypeQuery(contentType));
        if (afterDbid != null) {
            conditions.must(m -> m.range(r -> r.number(n -> n.field("dbid").gt(afterDbid.doubleValue()))));
        }
        // "from" is limited to 10.000 hits by the index, so the sitemap pages by a cursor on the unique dbid
        return SearchRequest.of(req -> {
            req.index(WORKSPACE_INDEX)
                    .size(size)
                    .query(conditions.build()._toQuery())
                    .sort(s -> s.field(f -> f.field("dbid").order(SortOrder.Asc)))
                    .trackTotalHits(t -> t.enabled(false));
            if (sourceIncludes != null) {
                req.source(src -> src.filter(f -> f.includes(sourceIncludes)));
            } else {
                req.source(src -> src.fetch(false));
            }
            if (docValueFields != null) {
                docValueFields.forEach(field -> req.docvalueFields(d -> d.field(field)));
            }
            return req;
        });
    }

    /**
     * Splits all nodes of the given type (visible to the current user) into sitemap pages.
     * Reads only the sort cursor and cm:modified from the doc values, neither the _source nor repository lookups
     * (the _source of a node is large and has to be loaded and parsed for every hit).
     */
    public List<SitemapPage> getSitemapPages(ContentType contentType, int pageSize) throws IOException {
        // the property is indexed as a number or as a date, depending on how the value was detected
        List<String> modifiedFields = List.of(
                "properties." + CCConstants.getValidLocalName(CCConstants.CM_PROP_C_MODIFIED) + ".number",
                "properties." + CCConstants.getValidLocalName(CCConstants.CM_PROP_C_MODIFIED) + ".date");
        List<SitemapPage> pages = new ArrayList<>();
        long count = 0;
        Long lastDbid = null;
        Long pageAfter = null;
        Long pageModified = null;
        while (true) {
            List<Hit<Map>> hits = searchNative(getSitemapRequest(contentType, lastDbid, SITEMAP_WALK_SIZE, null, modifiedFields)).hits().hits();
            for (Hit<Map> hit : hits) {
                if (count > 0 && count % pageSize == 0) {
                    pages.add(new SitemapPage(pageAfter, pageModified));
                    pageAfter = lastDbid;
                    pageModified = null;
                }
                Long modified = getSitemapModifiedFromDocValues(hit, modifiedFields);
                if (modified != null && (pageModified == null || modified > pageModified)) {
                    pageModified = modified;
                }
                lastDbid = hit.sort().get(0).longValue();
                count++;
            }
            if (hits.size() < SITEMAP_WALK_SIZE) {
                break;
            }
        }
        if (count > 0) {
            pages.add(new SitemapPage(pageAfter, pageModified));
        }
        return pages;
    }

    /**
     * One page of sitemap entries, ordered by dbid, starting after the given cursor (null for the first page).
     */
    public List<SitemapEntry> getSitemapEntries(ContentType contentType, Long afterDbid, int size) throws IOException {
        String modifiedKey = CCConstants.getValidLocalName(CCConstants.CM_PROP_C_MODIFIED);
        String nameKey = CCConstants.getValidLocalName(CCConstants.CM_NAME);
        List<String> sourceIncludes = new ArrayList<>(List.of("nodeRef.id", "type", "aspects", "content.mimetype", "properties." + modifiedKey, "properties." + nameKey));
        SITEMAP_MEDIATYPE_PROPERTIES.forEach(property -> sourceIncludes.add("properties." + CCConstants.getValidLocalName(property)));
        List<Hit<Map>> hits = searchNative(getSitemapRequest(contentType, afterDbid, size, sourceIncludes, null)).hits().hits();
        List<SitemapEntry> entries = new ArrayList<>(hits.size());
        for (Hit<Map> hit : hits) {
            Map source = hit.source();
            Object nodeRef = source.get("nodeRef");
            Object content = source.get("content");
            Object aspects = source.get("aspects");
            Object name = getSitemapProperty(source, nameKey);
            entries.add(new SitemapEntry(
                    (String) ((Map) nodeRef).get("id"),
                    hit.sort().get(0).longValue(),
                    getSitemapModified(source),
                    aspects instanceof Collection && ((Collection<?>) aspects).contains(CCConstants.getValidLocalName(CCConstants.CCM_ASPECT_COLLECTION)),
                    getSitemapMediatype(source),
                    content instanceof Map && ((Map) content).get("mimetype") != null,
                    name != null ? name.toString() : null
            ));
        }
        return entries;
    }

    /**
     * the properties MimeTypesV2 uses to decide the media type
     */
    private static final List<String> SITEMAP_MEDIATYPE_PROPERTIES = List.of(
            CCConstants.LOM_PROP_TECHNICAL_FORMAT,
            CCConstants.CM_NAME,
            CCConstants.CCM_PROP_IO_WWWURL,
            CCConstants.CCM_PROP_CCRESSOURCETYPE,
            CCConstants.CCM_PROP_CCRESSOURCESUBTYPE,
            CCConstants.CCM_PROP_IO_REPL_EDUCATIONAL_LEARNINGRESSOURCETYPE,
            CCConstants.CCM_PROP_MAP_COLLECTIONTYPE);

    /**
     * The media type (e.g. file-video) as the ui and the rest api show it, so the sitemap needs no mapping of its own.
     * MimeTypesV2 expects the full qualified names, the index has the short ones.
     */
    static String getSitemapMediatype(Map source) {
        Map<String, Object> properties = new HashMap<>();
        for (String property : SITEMAP_MEDIATYPE_PROPERTIES) {
            Object value = getSitemapProperty(source, CCConstants.getValidLocalName(property));
            if (value != null) {
                properties.put(property, value.toString());
            }
        }
        Object type = source.get("type");
        Object aspects = source.get("aspects");
        List<String> globalAspects = new ArrayList<>();
        if (aspects instanceof Collection) {
            for (Object aspect : (Collection<?>) aspects) {
                String global = CCConstants.getValidGlobalName(aspect.toString());
                if (global != null) {
                    globalAspects.add(global);
                }
            }
        }
        return MimeTypesV2.getNodeType(
                new MimeTypesV2.NodeInfo(type == null ? null : CCConstants.getValidGlobalName(type.toString()), properties, globalAspects),
                MimeTypesV2.Type.Mediatype);
    }

    private static Object getSitemapProperty(Map source, String key) {
        Object properties = source == null ? null : source.get("properties");
        if (!(properties instanceof Map)) {
            return null;
        }
        Object value = ((Map) properties).get(key);
        if (value instanceof Collection) {
            return ((Collection<?>) value).stream().findFirst().orElse(null);
        }
        return value;
    }

    private static Long getSitemapModified(Map source) {
        return toEpochMillis(getSitemapProperty(source, CCConstants.getValidLocalName(CCConstants.CM_PROP_C_MODIFIED)));
    }

    private static Long getSitemapModifiedFromDocValues(Hit<Map> hit, List<String> fields) {
        for (String field : fields) {
            JsonData value = hit.fields() == null ? null : hit.fields().get(field);
            if (value == null) {
                continue;
            }
            List<?> values = value.to(List.class);
            if (values != null && !values.isEmpty()) {
                return toEpochMillis(values.get(0));
            }
        }
        return null;
    }

    /**
     * a number as epoch millis, or a date string (iso or millis)
     */
    private static Long toEpochMillis(Object value) {
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            try {
                return java.time.Instant.parse((String) value).toEpochMilli();
            } catch (java.time.format.DateTimeParseException e) {
                try {
                    return Long.parseLong((String) value);
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    public UpdateResponse<Map> updateNative(UpdateRequest updateRequest) throws IOException {
        checkClient();
        return client.withTransportOptions(this::getRequestOptions).update(updateRequest, Map.class);
    }

    public ScrollResponse<Map> scrollNative(ScrollRequest searchScrollRequest) throws IOException {
        checkClient();
        return client.withTransportOptions(this::getRequestOptions).scroll(searchScrollRequest, Map.class);
    }

    public ClearScrollResponse clearScrollNative(ClearScrollRequest clearScrollRequest) throws IOException {
        checkClient();
        return client.withTransportOptions(this::getRequestOptions).clearScroll(clearScrollRequest);
    }

    public void checkClient() throws IOException {
        if (!isClientRunning()) {
            synchronized (SearchServiceElastic.class) {
                // another thread could have created the client while we were waiting
                if (!isClientRunning()) {
                    if (MAX_RESPONSE_ENTITY_SIZE == -1) {
                        if (LightbendConfigLoader.get().hasPath("elasticsearch.max_response_entity_size")) {
                            MAX_RESPONSE_ENTITY_SIZE = LightbendConfigLoader.get().getInt("elasticsearch.max_response_entity_size");
                        } else {
                            //100 MB
                            MAX_RESPONSE_ENTITY_SIZE = 100 * 1048576;
                        }
                    }

                    // Create the low-level client
                    RestClient newRestClient = RestClient
                            .builder(getConfiguredHosts())
                            .setDefaultHeaders(new Header[]{
                                    // new BasicHeader("Authorization", "ApiKey " + apiKey)
                            })
                            .build();

                    RequestOptions.Builder options = RequestOptions.DEFAULT.toBuilder();
                    options.setHttpAsyncResponseConsumerFactory(
                            new HttpAsyncResponseConsumerFactory.HeapBufferedResponseConsumerFactory(MAX_RESPONSE_ENTITY_SIZE)
                    );
                    ElasticsearchTransport transport = new RestClientTransport(
                            newRestClient, new JacksonJsonpMapper(), new RestClientOptions.Builder(options).build());

                    // only publish the new client once it is fully built, then close the previous one
                    RestClient previousRestClient = restClient;
                    restClient = newRestClient;
                    client = new ElasticsearchClient(transport);
                    if (previousRestClient != null) {
                        log.warn("elastic transport was not running, client recreated");
                        try {
                            previousRestClient.close();
                        } catch (Exception e) {
                            log.error("closing previous elastic rest client failed", e);
                        }
                    }
                }
            }
        }
        // ping is just another request giving false only on 404. other results != 200 would throw an IOException.
        if (!client.ping().value()) {
            throw new IOException("elasticsearch ping failed");
        }
    }

    private static boolean isClientRunning() {
        RestClient current = restClient;
        return client != null && current != null && current.isRunning();
    }

    public SearchResultNodeRef getMetadata(List<String> nodeIds) throws IOException {

        SearchResultNodeRef sr = new SearchResultNodeRef();
        List<NodeRef> data = new ArrayList<>();
        sr.setData(data);

        SearchRequest searchRequest = SearchRequest.of(req -> req
                .index(WORKSPACE_INDEX)
                .from(0)
                .size(nodeIds.size())
                .trackTotalHits(track -> track.enabled(true))
                .query(root -> root
                        .bool(getGlobalConditions(null, null, null)
                                .must(must -> must
                                        .bool(queryNodeIds -> queryNodeIds.minimumShouldMatch("1")
                                                .should(should -> {
                                                    nodeIds.forEach(x -> should.term(t -> t.field("nodeRef.id").value(x)));
                                                    return should;
                                                })))
                                .build())));
        SearchResponse<Map> searchResponse = client.search(searchRequest, Map.class);

        log.info("query: {}", JsonpUtils.toJsonString(searchRequest, new JacksonJsonpMapper()));
        HitsMetadata<Map> hits = searchResponse.hits();
        log.info("result count: {}", hits.total().value());
        boolean isAdmin = AuthorityServiceHelper.isAdmin();

        for (Hit<Map> hit : hits.hits()) {
            data.add(transformSearchHit(isAdmin, getUserAuthorities(), AuthenticationUtil.getFullyAuthenticatedUser(), hit.source(), true));
        }
        sr.setStartIDX(0);
        sr.setNodeCount((int) hits.total().value());
        return sr;
    }

    @Override
    public List<? extends Suggestion> getSuggestions(MetadataSet mds, String queryId, String parameterId, String value, List<MdsQueryCriteria> criterias) {
        Map<String, String[]> criteriasMap = MetadataSearchHelper.convertCriterias(criterias);
        SearchToken token = new SearchToken();
        token.setFacets(Collections.singletonList(parameterId).stream().map(p -> new SearchFacet(p, null)).collect(Collectors.toList()));
        token.setFrom(0);
        token.setMaxResult(0);
        token.setFacetLimit(50);
        token.setFacetsMinCount(1);
        token.setQueryString(value);
        try {
            Map<String, MetadataKey> captions = mds.findWidget(parameterId).getValuesAsMap();
            SearchResultNodeRef search = searchFacets(
                    mds, queryId, criteriasMap, token
            );
            if (search.getFacets().size() != 1) {
                return Collections.emptyList();
            }
            return search.getFacets().get(0).getValues().stream().filter(s ->
                    // if one document has i.e. multiple keywords, they will be shown in the facet
                    // so, we filter for values which actually contain the given string
                    s.getValue().toLowerCase().contains(value.toLowerCase())
            ).map(s -> {
                Suggestion suggestion = new Suggestion();
                suggestion.setKey(s.getValue());
                suggestion.setDisplayString(
                        captions.containsKey(s.getValue()) ? captions.get(s.getValue()).getCaption() : s.getValue()
                );
                return suggestion;
            }).distinct().limit(token.getFacetLimit()).collect(Collectors.toList());
        } catch (Throwable e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public org.edu_sharing.repository.server.SearchResult<SearchUserEvent> getRecentUserEvents(List<ActivityOnNodeEventType> filterByEvent, Map<String, String[]> searchCriteria, SearchToken searchToken) throws Exception {
        String username = AuthenticationUtil.getFullyAuthenticatedUser();
        Query childQuery = Query.of(q2 -> q2.hasChild(hc -> hc
                .type("userEvent")
                .scoreMode(ChildScoreMode.Min)
                .query(cq -> cq.functionScore(fs -> fs
                        .query(q3 -> q3.bool(b -> {
                            b = b.must(m -> m.term(t -> t
                                    .field("userEvent.initiator")
                                    .value(username)
                            ));
                            if (filterByEvent != null && !filterByEvent.isEmpty()) {
                                b.minimumShouldMatch("1");
                                for (ActivityOnNodeEventType activityOnNodeEventType : filterByEvent) {
                                    b = b.should(s -> s.term(t -> t
                                            .field("userEvent.type")
                                            .value(activityOnNodeEventType.name())
                                    ));
                                }
                            }
                            return b;
                        }))
                        // TODO: Filter by event if present!
                        .functions(f -> f.scriptScore(ss -> ss
                                .script(script -> script
                                        .source(scriptSrc -> scriptSrc.scriptString("decayDateLinear(params.originDate, '1m', '0', 1.5, doc['userEvent.timestamp'].value)"))
                                        .params(Map.of("originDate", JsonData.of(Instant.now().toString())
                                                )
                                        )
                                )))
                        .boostMode(FunctionBoostMode.Replace)
                ))
                .innerHits(ih -> ih
                        .name("userEvent")
                        .size(1)
                        .sort(so -> so
                                .field(sf -> sf
                                        .field("userEvent.timestamp")
                                        .order(SortOrder.Desc)
                                )
                        )
                )
        ));
        if (searchToken.getSortDefinition() == null) {
            searchToken.setSortDefinition(SortDefinition.SORT_DEFINITION_SCORE_ASC);
        }
        return searchInternalWithChildQuery("recentUserEvents", searchCriteria, searchToken, null, childQuery, (data) -> {
            Map userEvent = (Map) data.getInnerHits().get("userEvent").hits().hits().get(0).source().to(Map.class).get("userEvent");
            return new SearchUserEvent(
                    data.getNodeRef(),
                    userEvent.get("initiator").toString(),
                    new Date((Long) userEvent.get("timestamp")),
                    ActivityOnNodeEventType.valueOf(userEvent.get("type").toString())
            );
        });
    }

    @Override
    public org.edu_sharing.repository.server.SearchResult<SearchInviteEvent> getUserShares(UserShareDirection direction, Long maxAge, Map<String, String[]> searchCriteria, SearchToken searchToken) throws Exception {
        boolean rejected = UserShareDirection.rejectedByUser.equals(direction);
        Query childQuery = getUserSharesQuery(direction, maxAge, Instant.now()).build()._toQuery();
        if (searchToken.getSortDefinition() == null) {
            searchToken.setSortDefinition(SortDefinition.SORT_DEFINITION_SCORE_ASC);
        }
        return searchInternalWithChildQuery("shared", searchCriteria, searchToken, null, childQuery, (data) -> {
            Map share = (Map) data.getInnerHits().get("share").hits().hits().get(0).source().to(Map.class).get("share");
            return new SearchInviteEvent(
                    data.getNodeRef(),
                    share.get("id").toString(),
                    share.get("sharedBy").toString(),
                    share.get("sharedWith").toString(),
                    new Date((Long) share.get("timestamp")),
                    ShareInfo.ShareTypeEnum.valueOf(share.get("shareType").toString()),
                    // the innerHit is always the SHARED child (it carries sharedBy); report the
                    // effective status so clients can offer to un-reject the share
                    rejected
                            ? ShareInfo.ShareStatusEnum.REJECTED
                            : ShareInfo.ShareStatusEnum.valueOf(share.get("shareStatus").toString())
            );
        });
    }

    /**
     * Builds the has-child query for {@link #getUserShares}.
     *
     * @param originDate reference date of the recency decay score - passed in so the query is
     *                   deterministic and testable
     */
    BoolQuery.Builder getUserSharesQuery(UserShareDirection direction, Long maxAge, Instant originDate) {
        String username = AuthenticationUtil.getFullyAuthenticatedUser();
        boolean rejected = UserShareDirection.rejectedByUser.equals(direction);
        List<String> excludedShareGroups = LightbendConfigLoader.get().getStringList("repository.search.shares.excludeGroups");
        // a node the user has rejected (hidden) carries an additional share child with status
        // REJECTED and sharedWith = the user itself (see ShareInfoServiceImpl.rejectShare)
        Query rejectedByUserQuery = Query.of(q2 -> q2.hasChild(hc -> hc
                .type("share")
                .query(cq -> cq.bool(qcb -> qcb.must(
                                mnbm -> mnbm.term(t -> t
                                        .field("share.sharedWith")
                                        .value(username)
                                )).must(
                                mnbm -> mnbm.term(t -> t
                                        .field("share.shareStatus")
                                        .value("REJECTED")
                                )
                        ))
                )
        ));
        Query sharedQuery = Query.of(q2 -> q2.hasChild(hc -> hc
                        .type("share")
                        .scoreMode(ChildScoreMode.Min)
                        .query(cq -> cq.functionScore(fs -> fs
                                .query(q3 -> q3.bool(b -> {
                                    b = b.must(m -> m.term(t -> t
                                            .field("share.shareStatus")
                                            .value("SHARED")
                                    ));
                                    if (maxAge != null) {
                                        b = b.must(m -> m.range(t -> t
                                                .date(td -> td.field("share.timestamp").gte("now-" + maxAge + "s")
                                                )));
                                    }
                                    if (direction.equals(UserShareDirection.fromUser)) {
                                        b = b.must(m -> m.term(t -> t
                                                .field("share.sharedBy")
                                                .value(username)
                                        ));
                                    } else if (direction.equals(UserShareDirection.toUser)) {
                                        // fix: sometimes collections get invited the own user
                                        // but shared with me should not show them
                                        b = b.mustNot(m -> m.term(t -> t
                                                        .field("share.sharedBy")
                                                        .value(username)
                                        ));
                                        // hide shares from the System user in general
                                        b = b.mustNot(m -> m.term(t -> t
                                                .field("share.sharedBy")
                                                .value("System")
                                        ));
                                        b = b.must(m -> m.term(t -> t
                                                .field("share.sharedWith")
                                                .value(username)
                                        ));
                                    } else if (direction.equals(UserShareDirection.toUserGroups)) {
                                        // hide shares from the System user in general
                                        b = b.mustNot(m -> m.term(t -> t
                                                .field("share.sharedBy")
                                                .value("System")
                                        ));
                                        b.minimumShouldMatch("1");
                                        for (String group : getAllMemberships(username, false)) {
                                            if (excludedShareGroups.contains(group)) {
                                                continue;
                                            }
                                            b = b.should(m -> m.term(t -> t
                                                    .field("share.sharedWith")
                                                    .value(group)
                                            ));
                                        }
                                    } else if (direction.equals(UserShareDirection.rejectedByUser)) {
                                        // a share can only be rejected by its receiver, so this is
                                        // the union of toUser and toUserGroups. The SHARED child is
                                        // matched here (not the REJECTED one) because it is the one
                                        // carrying sharedBy - see the innerHits mapping in getUserShares.
                                        b = b.mustNot(m -> m.term(t -> t
                                                .field("share.sharedBy")
                                                .value(username)
                                        ));
                                        b.minimumShouldMatch("1");
                                        b = b.should(m -> m.term(t -> t
                                                .field("share.sharedWith")
                                                .value(username)
                                        ));
                                        for (String group : getAllMemberships(username, false)) {
                                            if (excludedShareGroups.contains(group)) {
                                                continue;
                                            }
                                            b = b.should(m -> m.term(t -> t
                                                    .field("share.sharedWith")
                                                    .value(group)
                                            ));
                                        }
                                    }
                                    return b;
                                }))
                                // TODO: Filter by event if present!
                                .functions(f -> f.scriptScore(ss -> ss
                                        .script(script -> script
                                                .source(scriptSrc -> scriptSrc.scriptString("decayDateLinear(params.originDate, '1m', '0', 1.5, doc['share.timestamp'].value)"))
                                                .params(Map.of("originDate", JsonData.of(originDate.toString())
                                                        )
                                                )
                                        )))
                                .boostMode(FunctionBoostMode.Replace)
                        ))
                        .innerHits(ih -> ih
                                .name("share")
                                .size(1)
                                .sort(so -> so
                                        .field(sf -> sf
                                                .field("share.timestamp")
                                                .order(SortOrder.Desc)
                                        )
                                )
                        )
                ));
        BoolQuery.Builder builder = QueryBuilders.bool().must(sharedQuery);
        // the "rejected" direction lists exactly what all other directions filter out
        if (rejected) {
            builder.must(rejectedByUserQuery);
        } else {
            builder.mustNot(rejectedByUserQuery);
        }
        return builder;
    }

    @Override
    public org.edu_sharing.repository.server.SearchResult<SearchSuggestionNode> getNodesBySuggestion(
            List<org.edu_sharing.service.suggestion.SuggestionStatus> statusFilter,
            List<org.edu_sharing.service.suggestion.SuggestionType> typeFilter,
            Map<String, String[]> searchCriteria,
            SearchToken searchToken) throws Exception {

        Query nestedQuery = Query.of(q -> q.nested(n -> n
                .path("suggestions")
                // parent score = sum of the child scores; each PENDING suggestion contributes
                // PENDING_SUGGESTION_WEIGHT (see the constant_score should below), so the score is
                // dominated by the number of pending suggestions the node has
                .scoreMode(ChildScoreMode.Sum)
                .query(nq -> nq.bool(b -> {
                    // keep the should clause optional so the filters (or "match all" when none are
                    // set) still decide which suggestions match; the should only affects scoring
                    b = b.minimumShouldMatch("0");
                    if (statusFilter != null && !statusFilter.isEmpty()) {
                        b = b.must(m -> m.bool(sb -> {
                            sb = sb.minimumShouldMatch("1");
                            for (org.edu_sharing.service.suggestion.SuggestionStatus status : statusFilter) {
                                sb = sb.should(s -> s.term(t -> t
                                        .field("suggestions.status")
                                        .value(status.name())
                                ));
                            }
                            return sb;
                        }));
                    }
                    if (typeFilter != null && !typeFilter.isEmpty()) {
                        b = b.must(m -> m.bool(tb -> {
                            tb = tb.minimumShouldMatch("1");
                            for (org.edu_sharing.service.suggestion.SuggestionType type : typeFilter) {
                                tb = tb.should(s -> s.term(t -> t
                                        .field("suggestions.type")
                                        .value(type.name())
                                ));
                            }
                            return tb;
                        }));
                    }
                    // score each matching pending suggestion with a constant weight so it pushes highest counts to the top
                    b = b.should(s -> s.constantScore(cs -> cs
                            .filter(f -> f.term(t -> t
                                    .field("suggestions.status")
                                    .value(org.edu_sharing.service.suggestion.SuggestionStatus.PENDING.name())
                            ))
                            // weight per pending suggestion. The parent _score is the sum of the child score multiplied
                            // to fix other constant query scores
                            .boost(100.f)
                    ));
                    return b;
                }))
                .innerHits(ih -> ih
                        .name("suggestions")
                        .size(100)
                        .sort(so -> so.field(sf -> sf
                                .field("suggestions.created")
                                .order(SortOrder.Desc)
                        ))
                )
        ));

        Query combinedQuery = BoolQuery.of(bool -> bool
                // write permissions only restrict the result set; keep them out of scoring so they
                // don't add to the pending-suggestion-weighted score
                .filter(wq -> wq.bool(b -> getWritePermissionsQuery(b)))
                .must(nestedQuery)
        )._toQuery();

        // default ordering: nodes with the most pending suggestions first (score dominated by pending count)
        if (searchToken.getSortDefinition() == null) {
            searchToken.setSortDefinition(SortDefinition.SORT_DEFINITION_SCORE_DESC);
        }

        List<SearchFacet> requestedFacets = searchToken.getFacets();
        // we set facets null because the
        searchToken.setFacets(null);

        org.edu_sharing.repository.server.SearchResult<SearchSuggestionNode> result =
            searchInternalWithChildQuery("nodesBySuggestion", searchCriteria, searchToken, null, combinedQuery, (data) -> {
            List<Map> suggestionMaps = data.getInnerHits().get("suggestions").hits().hits().stream()
                    .map(hit -> hit.source().to(Map.class))
                    .collect(Collectors.toList());
            List<SearchSuggestionNode.SuggestionNode> suggestions = suggestionMaps.stream()
                    .map(s -> new SearchSuggestionNode.SuggestionNode(
                            Objects.toString(s.get("id"), null),
                            s.get("type") != null ? org.edu_sharing.service.suggestion.SuggestionType.valueOf(s.get("type").toString()) : null,
                            s.get("status") != null ? org.edu_sharing.service.suggestion.SuggestionStatus.valueOf(s.get("status").toString()) : null,
                            Objects.toString(s.get("propertyId"), null),
                            Objects.toString(s.get("value"), null),
                            Objects.toString(s.get("version"), null),
                            Objects.toString(s.get("description"), null),
                            Objects.toString(s.get("createdBy"), null),
                            parseElasticDate(s.get("created"))
                    ))
                    .collect(Collectors.toList());
            return new SearchSuggestionNode(data.getNodeRef(), suggestions);
        });

        if (requestedFacets != null && !requestedFacets.isEmpty()) {
            result.setFacets(computeCombinedSuggestionFacets(requestedFacets, combinedQuery, searchToken));
        }
        return result;
    }

    private List<NodeSearch.Facet> computeCombinedSuggestionFacets(
            List<SearchFacet> requestedFacets, Query combinedQuery, SearchToken searchToken) throws IOException {
        Map<String, Aggregation> aggregations = new LinkedHashMap<>();
        int bucketSize = searchToken.getFacetLimit() * MetadataElasticSearchHelper.FACET_LIMIT_MULTIPLIER;
        for (SearchFacet sf : requestedFacets) {
            String property = sf.getProperty();
            aggregations.put(property, Aggregation.of(a -> a.terms(t -> t
                    .script(s -> s
                            .source(scriptSrc -> scriptSrc.scriptString(MetadataElasticSearchHelper.COMBINED_SUGGESTION_FACET_SCRIPT))
                            .lang("painless")
                            .params(Map.of("property", JsonData.of(property)))
                    )
                    .size(bucketSize)
            )));
        }
        SearchRequest req = new SearchRequest.Builder()
                .index(WORKSPACE_INDEX)
                .size(0)
                .query(combinedQuery)
                .aggregations(aggregations)
                .build();
        SearchResponse<Map> resp = client.search(req, Map.class);

        List<NodeSearch.Facet> result = new ArrayList<>();
        for (SearchFacet sf : requestedFacets) {
            String property = sf.getProperty();
            Aggregate agg = resp.aggregations().get(property);
            if (agg != null && agg.isSterms()) {
                NodeSearch.Facet facet = new NodeSearch.Facet();
                facet.setProperty(property);
                List<NodeSearch.Facet.Value> values = new ArrayList<>();
                for (StringTermsBucket b : agg.sterms().buckets().array()) {
                    values.add(new NodeSearch.Facet.Value(b.key().stringValue(), b.docCount()));
                }
                facet.setValues(values);
                result.add(facet);
            }
        }
        return result;
    }

    private <T> org.edu_sharing.repository.server.SearchResult<T> searchInternalWithChildQuery(
            String queryId,
            Map<String, String[]> searchCriteria,
            SearchToken searchToken,
            String collapseField,
            Query childQuery,
            Function<ResultData, T> mapResult
    ) throws Exception {
        MetadataSet mds = MetadataHelper.getLocalDefaultMetadataset();
        MetadataQueries queries = mds.getQueries(MetadataReader.QUERY_SYNTAX_DSL);
        MetadataQuery queryData = queries.findQuery(queryId);
        String basequery = queryData.getPrimaryBasequery();
        BoolQuery.Builder builder = QueryBuilders.bool()
                .filter(
                        filter -> filter.bool(MetadataElasticSearchHelper.getElasticSearchQuery(searchToken, mds.getQueries(MetadataReader.QUERY_SYNTAX_DSL), queryData, searchCriteria, true).build())
                )
                .must(
                        must -> must.bool(MetadataElasticSearchHelper.getElasticSearchQuery(searchToken, mds.getQueries(MetadataReader.QUERY_SYNTAX_DSL), queryData, searchCriteria, false).build())
                ).must(
                        b -> b.wrapper(new ReadableWrapperQueryBuilder(basequery).build())
                ).must(
                        getContentTypeQuery(searchToken.getContentType())
                ).must(
                        must -> must.bool(getGlobalConditions(null, null, null).build())
                ).must(
                        childQuery
                );
        processSpecialFilters(queryData, builder);
        if ("shared".equals(queryId)) {
            for (String excludedPath : LightbendConfigLoader.get().getStringList("repository.search.shares.excludePaths")) {
                builder.mustNot(mustNot -> mustNot.match(m -> m.field("path").query(excludedPath)));
            }
        }
        searchToken.setElasticQuery(builder.build());
        SearchResultNodeRef queryResult = search(searchToken, true);
        org.edu_sharing.repository.server.SearchResult<T> result = new org.edu_sharing.repository.server.SearchResult<>();
        ArrayList<T> list = new ArrayList<>();
        int i = 0;
        for (Hit<Map> elasticHit : queryResult.getElasticHits()) {
            Map<String, InnerHitsResult> innerHits = elasticHit.innerHits();
            NodeRef data = queryResult.getData().get(i++);
            list.add(mapResult.apply(new ResultData(innerHits, data)));
        }
        result.setFacets(queryResult.getFacets());

        if (searchToken.getFacets() != null) {
            BoolQuery.Builder queryBuilderGlobalConditions = getGlobalConditions(searchToken.getAuthorityScope(), searchToken.getPermissions(), queryData, null, true, searchToken.getScopeRole());
            queryBuilderGlobalConditions.must(
                    childQuery
            );
            List<NodeSearch.Facet> facetsResult = null;
            SearchResponse<Map> searchResponseAggregations = null;
            Set<MetadataQueryParameter> excludeOwnFacets = MetadataElasticSearchHelper.getExcludeOwnFacets(queryData, searchCriteria, searchToken.getFacets());
            if (!excludeOwnFacets.isEmpty()) {
                SearchRequest.Builder searchSourceAggs = new SearchRequest.Builder()
                        .index(WORKSPACE_INDEX)
                        .from(0)
                        .size(0);
                if(StringUtils.isNotBlank(collapseField)) {
                    searchSourceAggs.collapse(c -> c.field(collapseField));
                }
                Map<String, Aggregation> excludedOwnAggregations = MetadataElasticSearchHelper.applyAggregations(
                        searchSourceAggs,
                        mds,
                        queryData,
                        searchCriteria,
                        searchToken.getFacets(),
                        excludeOwnFacets,
                        queryBuilderGlobalConditions.build()._toQuery(),
                        searchToken);

                // remove duplicate facet entries
                excludedOwnAggregations.entrySet().removeIf(e -> e.getKey().endsWith(MetadataElasticSearchHelper.FACET_SELECTED_POSTFIX));

                searchSourceAggs.aggregations(excludedOwnAggregations);
                searchResponseAggregations = client.search(searchSourceAggs.build(), Map.class);
                facetsResult = getFacets(mds, queryData, excludedOwnAggregations, searchResponseAggregations);
                result.setFacets(facetsResult);
            }
        }

        result.setData(list);
        result.setStartIDX(queryResult.getStartIDX());
        result.setNodeCount(queryResult.getNodeCount());
        return result;
    }

    @Override
    public SearchResultNodeRef getFilesSharedByMe(SortDefinition sortDefinition, ContentType contentType, int skipCount, int maxItems) throws Exception {
        BoolQuery.Builder query = QueryBuilders.bool()
                .must(
                        SearchServiceElastic.getFilesSharedByMeQuery(MetadataHelper.getLocalDefaultMetadataset().getQueries(MetadataReader.QUERY_SYNTAX_DSL))._toQuery()
                ).must(
                        getContentTypeQuery(contentType)
                ).must(
                        must -> must.bool(getGlobalConditions(null, null, null).build())
                );
        return searchByQuery(query.build(), skipCount, maxItems, sortDefinition);
    }

    @Override
    public SearchResultNodeRef getFilesSharedToMe(SharedToMeType type, SortDefinition sortDefinition, ContentType contentType, int skipCount, int maxItems) throws Exception {
        BoolQuery.Builder query = QueryBuilders.bool()
                .must(
                        SearchServiceElastic.getFilesSharedToMeQuery(MetadataHelper.getLocalDefaultMetadataset().getQueries(MetadataReader.QUERY_SYNTAX_DSL), type)._toQuery()
                ).must(
                        getContentTypeQuery(contentType)
                ).must(
                        must -> must.bool(getGlobalConditions(null, null, null).build())
                );
        return searchByQuery(query.build(), skipCount, maxItems, sortDefinition);
    }

    @Override
    public SearchResultNodeRef getWorkflowReceive(String user, SortDefinition sortDefinition, ContentType contentType, int skipCount, int maxItems) throws Exception {
        BoolQuery.Builder builder = QueryBuilders.bool();
        builder.minimumShouldMatch("1");
        getAllMemberships(user, true).forEach(authority -> builder.should(b -> b.match(m -> m.field(
                "properties.ccm:wf_receiver.keyword").query(authority)))
        );
        builder.mustNot(b -> b.exists(e -> e.field(CCConstants.getValidLocalName(CCConstants.CCM_PROP_IO_PUBLISHED_ORIGINAL))));
        builder.mustNot(b -> b.match(m -> m.field("aspects").query(CCConstants.getValidLocalName(CCConstants.CCM_ASPECT_COLLECTION_IO_REFERENCE))));
        builder.must(getContentTypeQuery(contentType));
        builder.must(
                must -> must.bool(getGlobalConditions(null, null, null).build())
        );
        MetadataQueries queries = MetadataHelper.getLocalDefaultMetadataset().getQueries(MetadataReader.QUERY_SYNTAX_DSL);
        String basequery = queries.findQuery("workflowReceive").getPrimaryBasequery();
        if (StringUtils.isNotBlank(basequery)) {
            builder.must(b -> b.wrapper(new ReadableWrapperQueryBuilder(basequery).build()));
        }
        return searchByQuery(builder.build(), skipCount, maxItems, sortDefinition);
    }

    @Override
    public SearchResult<String> searchGroupMembers(String groupName, String pattern, String authorityType, int skipCount, int maxValues, SortDefinition sort) {
        return retryingTransactionHelper.doInTransaction(() -> {
            String[] data = authorityService.getContainedAuthorities(null, groupName, true)
                    .toArray(new String[0]);
            return filterAndSortAuthorities(data, pattern, authorityType, skipCount, maxValues, sort);
        }, true);
    }

    private SearchResult<String> filterAndSortAuthorities(String[] data, String pattern, String authorityType, int skipCount, int maxValues, SortDefinition sort) throws Exception {
        List<String> list2 = new ArrayList<>();
        if (authorityType != null && !authorityType.isEmpty()) {
            for (String authority : data) {
                if (authorityType.equals("GROUP")
                        && !authority.startsWith(org.alfresco.service.cmr.security.PermissionService.GROUP_PREFIX))
                    continue;
                if (authorityType.equals("USER")
                        && authority.startsWith(org.alfresco.service.cmr.security.PermissionService.GROUP_PREFIX))
                    continue;
                list2.add(authority);
            }
        } else {
            list2 = Arrays.asList(data);
        }

        List<String> list = new ArrayList<>();
        if (pattern != null && !pattern.isEmpty()) {
            String patternLower = pattern.toLowerCase();
            // if the pattern is a UUID (e.g. an esuid based username) it can only ever match the
            // authority name, never a display/first/last name, so we can skip the expensive resolution
            boolean patternIsUuid = isUuid(pattern);
            for (String authority : list2) {


                String name = authority;

                String toCompare = name;

                if (toCompare.toLowerCase().contains(patternLower)){
                    list.add(authority);
                    if(patternIsUuid) {
                        // only one entry when an uuid was requested
                        // logged to find out whether callers still rely on this shortcut before removing it
                        log.warn("authority lookup used the UUID shortcut (early break); use GET /iam/v1/groups/{repository}/{group}/member?authorityName= instead");
                        break;
                    } else {
                        continue;
                    }
                }

                if (patternIsUuid) {
                    continue;
                }

                if (name.startsWith(org.alfresco.service.cmr.security.PermissionService.GROUP_PREFIX)) {
                    org.alfresco.service.cmr.repository.NodeRef authorityNodeRef = authorityService.getAuthorityNodeRef(authority);
                    if (authorityNodeRef != null) {
                        String displayName = (String) nodeService.getProperty(authorityNodeRef, ContentModel.PROP_AUTHORITY_DISPLAY_NAME);
                        if (displayName != null) {
                            toCompare += displayName;
                        }
                    }
                } else {
                    User user = userCache.getUser(name);
                    String firstName = null;
                    String lastName = null;
                    if(user != null){
                        firstName = user.getGivenName();
                        lastName = user.getSurname();
                    }
                    if(firstName != null) {
                        toCompare+=firstName;
                    }
                    if(lastName != null) {
                        toCompare+=lastName;
                    }
                }


                if (toCompare.toLowerCase().contains(pattern.toLowerCase()))
                    list.add(authority);
            }
        } else {
            list = list2;
        }

        if (sort.hasContent()) {
            if (!sort.getFirstSortBy().equals("authorityName")) {
                throw new Exception("Group Members can only be sorted by authorityName, requested: "
                        + sort.getFirstSortBy());
            }
            list.sort((o1, o2) -> {
                if (o1.startsWith(org.alfresco.service.cmr.security.PermissionService.GROUP_PREFIX))
                    o1 = o1.substring(org.alfresco.service.cmr.security.PermissionService.GROUP_PREFIX.length());
                if (o2.startsWith(org.alfresco.service.cmr.security.PermissionService.GROUP_PREFIX))
                    o2 = o2.substring(org.alfresco.service.cmr.security.PermissionService.GROUP_PREFIX.length());
                return o1.compareToIgnoreCase(o2) * (sort.getFirstSortAscending() ? 1 : -1);
            });
        }
        int count = list.size();
        list = limitList(list, skipCount, maxValues);
        return new SearchResult<>(list, skipCount, count);
    }

    private static boolean isUuid(String value) {
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private <T> List<T> limitList(List<T> list, int skipCount, int maxValues) {
        return list.subList(Math.min(skipCount, list.size()), Math.min(list.size(), skipCount + maxValues));
    }

    public Query getContentTypeQuery(ContentType contentType) {
        if (contentType == null || contentType.equals(ContentType.ALL)) {
            return QueryBuilders.matchAll().build()._toQuery();
        }
        SearchToken token = new SearchToken();
        token.setContentType(contentType);
        BoolQuery.Builder builder = QueryBuilders.bool();
        if (contentType.equals(ContentType.FILES)) {
            builder.must(m -> m.match(match -> match.field("type").query(CCConstants.getValidLocalName(CCConstants.CCM_TYPE_IO))));
        } else if (contentType.equals(ContentType.FOLDERS)) {
            builder.must(m -> m.match(match -> match.field("type").query(CCConstants.getValidLocalName(CCConstants.CCM_TYPE_MAP))));
            builder.mustNot(m -> m.match(match -> match.field("aspects").query(CCConstants.getValidLocalName(CCConstants.CCM_ASPECT_COLLECTION))));
        } else if (contentType.equals(ContentType.COLLECTIONS)) {
            builder.must(m -> m.match(match -> match.field("type").query(CCConstants.getValidLocalName(CCConstants.CCM_TYPE_MAP))));
            builder.must(m -> m.match(match -> match.field("aspects").query(CCConstants.getValidLocalName(CCConstants.CCM_ASPECT_COLLECTION))));
        } else if (contentType.equals(ContentType.FILES_AND_FOLDERS)) {
            builder.minimumShouldMatch("1");
            builder.should(
                    s -> s.bool(
                            b -> b.must(m -> m.match(match -> match.field("type").query(CCConstants.getValidLocalName(CCConstants.CCM_TYPE_MAP)))).
                                    mustNot(m -> m.match(match -> match.field("aspects").query(CCConstants.getValidLocalName(CCConstants.CCM_ASPECT_COLLECTION))))
                    )).should(s -> s.match(match -> match.field("type").query(CCConstants.getValidLocalName(CCConstants.CCM_TYPE_IO)))
            );
        } else if (contentType.equals(ContentType.COLLECTION_PROPOSALS)) {
            builder.must(m -> m.match(match -> match.field("type").query(CCConstants.getValidLocalName(CCConstants.CCM_TYPE_COLLECTION_PROPOSAL))));
        } else if (contentType.equals(ContentType.TOOLPERMISSIONS)) {
            builder.must(m -> m.match(match -> match.field("type").query(CCConstants.getValidLocalName(CCConstants.CCM_TYPE_TOOLPERMISSION))));
        } else {
            log.warn("Unsupported/Unknown content type: " + contentType);
        }
        return builder.build()._toQuery();
    }

    private SearchResultNodeRef searchByQuery(QueryVariant query, int skipCount, int maxItems, SortDefinition sortDefinition) throws IOException {
        return searchByQuery(query, skipCount, maxItems, sortDefinition, null, null);
    }

    private SearchResultNodeRef searchByQuery(QueryVariant query, int skipCount, int maxItems, SortDefinition sortDefinition, String index, Map<SearchFacet, Aggregation> aggregations) throws IOException {
        if (index == null) index = WORKSPACE_INDEX;

        if ((maxItems - skipCount) > 10000) {
            return searchAllByQuery(query, sortDefinition, index, aggregations);
        }
        checkClient();
        SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder().index(index);
        searchRequestBuilder.query(query._toQuery());
        searchRequestBuilder.from(skipCount);
        searchRequestBuilder.size(maxItems);
        searchRequestBuilder.trackTotalHits(new TrackHits.Builder().enabled(true).build());
        searchRequestBuilder.source(src -> src
                .filter(filter -> filter.excludes(appendDefaultExcludes(new ArrayList<>())))
        );
        if (aggregations != null) {
            searchRequestBuilder.aggregations(convertSearchFacetAggregations(aggregations));
        }
        if (sortDefinition != null) {
            sortDefinition.applyToSearchSourceBuilder(searchRequestBuilder);
        }
        SearchRequest searchRequest = searchRequestBuilder.build();
        SearchResponse<Map> searchResponse = client.search(searchRequest, Map.class);
        HitsMetadata<Map> hits = searchResponse.hits();
        Set<String> authorities = getUserAuthorities();
        String user = authenticationService.getCurrentUserName();
        boolean isAdmin = AuthorityServiceHelper.isAdmin();
        SearchResultNodeRef sr = new SearchResultNodeRef();
        sr.setElasticHits(hits.hits());
        sr.setData(hits.hits().stream().map(h -> transformSearchHit(isAdmin, authorities, user, h.source(), false)).collect(Collectors.toList()));
        sr.setStartIDX(skipCount);
        sr.setNodeCount((int) hits.total().value());

        if (aggregations != null) {
            sr.setFacets(getFacets(null, null, convertSearchFacetAggregations(aggregations), searchResponse));
        }

        return sr;
    }

    private Map<String, Aggregation> convertSearchFacetAggregations(Map<SearchFacet, Aggregation> aggregations) {
        return aggregations.entrySet().stream().collect(Collectors.toMap(
                entry -> entry.getKey().getProperty(),
                Map.Entry::getValue
        ));

    }

    @Override
    public SearchResult<String> findAuthorities(AuthorityType type, String searchWord, boolean globalContext, int from, int nrOfResults, SortDefinition sort, Map<String, String> customProperties) {
        String signupMethod = customProperties == null ? null : customProperties.get(CCConstants.getValidLocalName(CCConstants.CCM_PROP_GROUP_SIGNUP_METHOD));
        boolean searchingSignupGroups = toolPermissionService.hasToolPermission(CCConstants.CCM_VALUE_TOOLPERMISSION_SIGNUP_GROUP) &&
                AuthorityType.GROUP.equals(type) &&
                signupMethod != null &&
                !signupMethod.isEmpty();
        if (globalContext && !searchingSignupGroups) {
            checkGlobalSearchPermission();
        }

        // fields to search in - also using username as admin (6.0 or later)

        BoolQuery.Builder findUsersQuery = getFindUsersSearch(searchWord, AuthorityServiceHelper.getDefaultAuthoritySearchFields(), globalContext);
        // we're skipping TP checks when the search requested signup groups -> it's possible to see them even without GLOBAL_AUTHORITY_SEARCH permissions
        //StringBuffer findGroupsQuery = permissionService.getFindGroupsSearchString(searchWord, globalContext, searchingSignupGroups);
        BoolQuery.Builder findGroupsQuery = getFindGroupsSearch(searchWord, globalContext, searchingSignupGroups);

        if (findUsersQuery == null && findGroupsQuery == null) {
            return new SearchResult<>(new ArrayList<>(), 0, 0);
        }

        // don't find groups of scope when no scope is provided
        if (NodeServiceInterceptor.getEduSharingScope() == null && findGroupsQuery != null) {

            /*
             * groups arent initialized with eduscope aspect and eduscopename
             * null
             */
            findGroupsQuery.mustNot(mn -> mn.exists(e -> e.field("properties.ccm:eduscopename")));
        }

        BoolQuery.Builder finalQuery = getAuthorityCombinedQuery(type, customProperties, findUsersQuery, findGroupsQuery);
        if (!finalQuery.hasClauses())
            return new SearchResult<>();


        //logger.debug("finalQuery:" + finalQuery.build().toString());

        List<String> result = new ArrayList<>();


        try {


            SearchResultNodeRef searchResultNodeRef = this.searchByQuery(finalQuery.build(), from, nrOfResults, sort, AUTHORITIES_INDEX, null);

            searchResultNodeRef.getData().forEach(c -> {
                String authorityName = (String) c.getProperties().get(CCConstants.CM_PROP_AUTHORITY_NAME);
                if (authorityName == null) {
                    authorityName = (String) c.getProperties().get(CCConstants.CM_PROP_PERSON_USERNAME);
                }
                result.add(authorityName);
            });
            return new SearchResult<>(result, from, searchResultNodeRef.getNodeCount());
        } catch (Throwable e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public SearchResult<String> searchUsers(String _pattern, boolean globalSearch, int _skipCount, int _maxValues, SortDefinition sort, Map<String, String> customProperties) {
        return findAuthorities(AuthorityType.USER, _pattern, globalSearch, _skipCount, _maxValues, sort, customProperties);
    }

    @Override
    public SearchResult<String> searchPersonGroups(String authorityName, String pattern, int skipCount, int maxValues, SortDefinition sort) {
        return retryingTransactionHelper.doInTransaction(() -> {
            String[] data = authorityService.getContainingAuthorities(null, authorityName, true)
                    .toArray(new String[0]);
            return filterAndSortAuthorities(data, pattern, null, skipCount, maxValues, sort);
        }, true);
    }

    @Override
    public Map<ContentType, SearchToken> getLastSearchTokens() {
        return Optional.ofNullable(Context.getCurrentInstance())
                .map(Context::getRequest)
                .map(HttpServletRequest::getSession)
                .map(x -> x.getAttribute(CCConstants.SESSION_LAST_SEARCH_TOKENS))
                .map(x -> (Map<ContentType, SearchToken>) x)
                .orElse(new HashMap<>());
    }

    static BoolQuery.Builder getAuthorityCombinedQuery(AuthorityType type, Map<String, String> customProperties, BoolQuery.Builder findUsersQuery, BoolQuery.Builder findGroupsQuery) {
        BoolQuery.Builder finalQuery = QueryBuilders.bool().minimumShouldMatch("1");
        if (findUsersQuery != null && customProperties != null) {
            for (Map.Entry<String, String> entry : customProperties.entrySet().stream().filter(k -> Objects.equals(CCConstants.getValidGlobalName(k.getKey()), CCConstants.CM_PROP_PERSON_ESPERSONSTATUS)).collect(Collectors.toList())) {
                findUsersQuery.must(m -> m.wildcard(t -> t
                        .field("properties." + entry.getKey() + ".keyword")
                        .value(entry.getValue())
                ));
            }
        }
        if (findGroupsQuery != null && customProperties != null) {
            for (Map.Entry<String, String> entry : customProperties.entrySet()) {
                findGroupsQuery.must(m -> m.wildcard(t -> t
                        .field("properties." + entry.getKey() + ".keyword")
                        .value(entry.getValue())
                ));
            }
        }

        if (type == null) {
            if (findUsersQuery != null) {
                finalQuery.should(s -> s.bool(findUsersQuery.build()));
            }
            if (findGroupsQuery != null) {
                finalQuery.should(s -> s.bool(findGroupsQuery.build()));
            }
        } else if (type.equals(AuthorityType.USER)) {
            finalQuery = findUsersQuery;

        } else if (type.equals(AuthorityType.GROUP)) {
            if (findGroupsQuery != null)
                finalQuery = findGroupsQuery;
        } else {
            throw new IllegalArgumentException("Unsupported authority type " + type);
        }
        return finalQuery;
    }


    BoolQuery.Builder getFindUsersSearch(String query, Map<String, Double> searchFields, boolean globalContext) {
        boolean fuzzyUserSearch = !globalContext || toolPermissionService
                .hasToolPermission(CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_FUZZY);


        BoolQuery.Builder subQuery = QueryBuilders.bool();

        if (fuzzyUserSearch) {
            if (query != null) {
                for (String token : StringTool.getPhrases(query)) {

                    boolean isPhrase = token.startsWith("\"") && token.endsWith("\"");

                    if (isPhrase) {

                        token = (token.length() > 2) ? token.substring(1, token.length() - 1) : "";

                    } else {

                        if (!(token.startsWith("*") || token.startsWith("?"))) {
                            token = "*" + token;
                        }

                        if (!(token.endsWith("*") || token.endsWith("?"))) {
                            token = token + "*";
                        }
                    }
                    BoolQuery.Builder fieldQuery = QueryBuilders.bool().minimumShouldMatch("1");
                    for (Map.Entry<String, Double> field : searchFields.entrySet()) {
                        String fToken = token;
                        fieldQuery.should(s -> s.wildcard(w -> w
                                .field("properties.cm:" + field.getKey() + ".keyword")
                                .value(fToken)
                                .caseInsensitive(true))
                        );
                        if (field.getValue() > 1) {
                            fieldQuery.should(s -> s.wildcard(w -> w
                                    .field("properties.cm:" + field.getKey() + ".keyword")
                                    .value(StringUtils.strip(fToken, "*"))
                                    .boost(field.getValue().floatValue())
                                    .caseInsensitive(true)));
                        }
                    }
                    subQuery.must(m -> m.bool(fieldQuery.build()));
                }
            }
        } else {

            // when no fuzzy search remove "*" from searchstring and remove all params
            // except email

            String emailValue = query;

            // remove wildcards (*,?)
            if (emailValue != null) {
                emailValue = emailValue.replaceAll("[*?]", "");
            }

            for (String token : StringTool.getPhrases(emailValue)) {

                boolean isPhrase = token.startsWith("\"") && token.endsWith("\"");

                if (isPhrase) {
                    token = (token.length() > 2) ? token.substring(1, token.length() - 1) : "";
                }

                if (!token.isEmpty()) {
                    String ftoken = token;
                    subQuery.must(m -> m.match(ma -> ma.field("properties.cm:email.keyword").query(ftoken)));
                }
            }

            // if not fuzzy and no value for email return empty result
            if (!subQuery.hasClauses()) {
                return null;
            }
        }

        // global / groupcontext search
        BoolQuery.Builder searchQuery = QueryBuilders.bool()
                .must(m -> m.term(t -> t.field("type").value("cm:person")));

        boolean hasToolPermission = toolPermissionService
                .hasToolPermission(CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH);
        boolean hasFuzzyToolPermission = toolPermissionService
                .hasToolPermission(CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_FUZZY);

        if (globalContext) {

            if (!hasToolPermission) {
                return null;
            }
            addGlobalAuthoritySearchQuery(searchQuery);

        } else {

            List<String> eduGroupAuthorityNames = eduPermissionService.getOrganizationsOfUser();

            /*
             * if there are no edugroups you you are not allowed to search global return
             * nothing
             */
            if (eduGroupAuthorityNames.isEmpty()) {
                if (!hasToolPermission || !hasFuzzyToolPermission) {
                    return null;
                }
                return getFindUsersSearch(query, searchFields, true);
            }

            BoolQuery.Builder groupPathQuery = QueryBuilders.bool();
            for (String eduGroup : eduGroupAuthorityNames) {
                addAuthorityFullPathQuery(eduGroup, groupPathQuery);
            }

            if (groupPathQuery.hasClauses()) {
                searchQuery.must(m -> m.bool(groupPathQuery.build()));
            }
        }
        if (!AuthorityServiceHelper.isAdmin()) {
            // allow the access to the guest user for admin
            filterGuestAuthority(searchQuery);
        }

        if (subQuery.hasClauses()) {
            searchQuery.must(m -> m.bool(subQuery.build()));
        }

        //cm:espersonstatus
        if (!LightbendConfigLoader.get().getIsNull("repository.personActiveStatus")
                && !AppContextScope.useLocalAppContext(eduAuthorityService::isGlobalAdmin)) {
            String personActiveStatus = LightbendConfigLoader.get().getString("repository.personActiveStatus");
            searchQuery.must(m -> m.term(t -> t.field("properties.cm:espersonstatus.keyword").value(personActiveStatus)));
        }

        // filter out remote users
        String homeRepo = ApplicationInfoList.getHomeRepository().getAppId();
        searchQuery.must(m -> m.bool(b -> b
                .minimumShouldMatch("1")
                .should(s -> s.bool(b2 -> b2.mustNot(mn -> mn.exists(e -> e.field("properties.cm:repositoryid")))))
                // @TODO check if needed
                //.should(s -> s.term(t -> t.field("properties.cm:repositoryid").value((String)null)))
                .should(s -> s.term(t -> t.field("properties.cm:repositoryid").value(homeRepo)))
        ));

        //logger.info("findUsers: " + searchQuery.build().toString());

        return searchQuery;
    }


    private void addGlobalAuthoritySearchQuery(BoolQuery.Builder searchQuery) {
        if (NodeServiceInterceptor.getEduSharingScope() == null)
            return;
        try {
            // fetch all groups which are allowed to acces confidential and
            String nodeId = toolPermissionService.getToolPermissionNodeId(CCConstants.CCM_VALUE_TOOLPERMISSION_CONFIDENTAL, true);
            BoolQuery.Builder groupPathQuery = QueryBuilders.bool();
            // user may not has ReadPermissions on ToolPermission, so fetch as admin
            ACL permissions = AuthenticationUtil.runAsSystem(() -> {
                try (AppContextScope.UseAppContext useAppContext = AppContextScope.useLocalAppContext()) {
                    return eduPermissionService.getPermissions(nodeId);
                }
            });
            for (ACE ace : permissions.getAces()) {

                //@TODO get sys:system, sys:authorities nodeID's and use them instead of *
                addAuthorityFullPathQuery(ace.getAuthority(), groupPathQuery);
            }
            if (!groupPathQuery.hasClauses()) {
                throw new IllegalArgumentException("Global search failed for scope, there were no groups found on the toolpermission " + CCConstants.CCM_VALUE_TOOLPERMISSION_CONFIDENTAL);
            }
            searchQuery.must(m -> m.bool(groupPathQuery.build()));
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private void addAuthorityFullPathQuery(String authorityName, BoolQuery.Builder groupPathQuery) {
        org.alfresco.service.cmr.repository.NodeRef authorityNodeRef = authorityService.getAuthorityNodeRef(authorityName);
        // /sys:system/sys:authorities/cm:GROUP_testGruppe/*
        //groupPathQuery.should(s -> s.wildcard(w -> w.field("fullpath").value("*/*/"+authorityNodeRef.getId()+"/*")));
        groupPathQuery.should(s -> s.wildcard(w -> w
                .field("fullpaths")
                .value(rootHomeId + "/" + sysSystemNodeId + "/" + sysAuthoritiesNodeId + "/" + authorityNodeRef.getId() + "*")
        ));
    }

    private void filterGuestAuthority(BoolQuery.Builder searchQuery) {
        for (String guest : guestService.getAllGuestAuthorities()) {
            searchQuery.mustNot(mn -> mn.term(t -> t
                    .field("properties.cm:userName.keyword")
                    .value(guest)));
        }
    }


    public BoolQuery.Builder getFindGroupsSearch(String searchWord, boolean globalContext, boolean skipTpCheck) {
        boolean fuzzyGroupSearch = skipTpCheck || !globalContext || toolPermissionService.hasToolPermission(CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_FUZZY);

        //StringBuffer searchQuery = new StringBuffer("TYPE:cm\\:authorityContainer AND NOT @ccm\\:scopetype:system");
        BoolQuery.Builder searchQuery = QueryBuilders.bool()
                .must(m -> m.term(t -> t.field("type").value("cm:authorityContainer")))
                .mustNot(mn -> mn.term(t -> t.field("properties.ccm:scopetype.keyword:").value("system")));

        searchWord = searchWord != null ? searchWord.trim() : "";

        BoolQuery.Builder subQuery = QueryBuilders.bool();
        if (fuzzyGroupSearch) {
            if (("*").equals(searchWord)) {
                searchWord = "";
            }
            if (!searchWord.isEmpty()) {


                for (String token : StringTool.getPhrases(searchWord)) {

                    boolean isPhrase = token.startsWith("\"") && token.endsWith("\"");

                    if (isPhrase) {

                        token = (token.length() > 2) ? token.substring(1, token.length() - 1) : "";

                    } else {

                        if (!(token.startsWith("*") || token.startsWith("?"))) {
                            token = "*" + token;
                        }

                        if (!(token.endsWith("*") || token.endsWith("?"))) {
                            token = token + "*";
                        }
                    }

                    if (!token.isEmpty()) {
                        String ftoken = token;
                        BoolQuery.Builder fieldQuery = QueryBuilders.bool().minimumShouldMatch("1");
                        fieldQuery.should(s -> s.wildcard(w -> w
                                .field("properties.cm:authorityDisplayName.keyword")
                                .value(StringUtils.strip(ftoken, "*"))
                                .boost((float) 10.0)
                                .caseInsensitive(true)
                        )).should(s -> s.wildcard(w -> w
                                .field("properties.cm:authorityDisplayName.keyword")
                                .value(ftoken)
                                .caseInsensitive(true)
                        )).should(s -> s.wildcard(w -> w
                                .field("properties.ccm:groupEmail.keyword")
                                .value(ftoken)
                                .caseInsensitive(true)
                        ));

                        if (eduPermissionService.isAdminOrSystem()) {
                            fieldQuery.should(s -> s.wildcard(w -> w
                                    .field("properties.cm:authorityName.keyword")
                                    .value(ftoken)
                                    .caseInsensitive(true)
                            ));
                        }
                        subQuery.must(f -> f.bool(fieldQuery.build()));
                    }
                }
            }
        } else {

            // remove wildcards (*,?)
            searchWord = searchWord.replaceAll("[*?]", "");

            String token = searchWord;
            boolean isPhrase = token.startsWith("\"") && token.endsWith("\"");

            if (isPhrase) {
                token = (token.length() > 2) ? token.substring(1, token.length() - 1) : "";
            }

            if (!token.isEmpty()) {
                String nonFuzzyField = LightbendConfigLoader.get().getString("repository.search.groups.nonFuzzyField");
                if (nonFuzzyField.startsWith("=@")) {
                    nonFuzzyField = nonFuzzyField.replace("=@", "");
                }
                String fnonFuzzyField = "properties." + nonFuzzyField + ".keyword";
                String ftoken = token;
                subQuery.must(m -> m.wildcard(w -> w.
                        field(fnonFuzzyField)
                        .value(ftoken)
                        .caseInsensitive(true)
                ));
            }

            // if not fuzzy and no value for email return empty result
            if (!subQuery.hasClauses()) {
                return null;
            }
        }
        if (subQuery.hasClauses()) {
            searchQuery.must(m -> m.bool(subQuery.build()));
        }

        boolean hasToolPermission = skipTpCheck || toolPermissionService
                .hasToolPermission(CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH);
        boolean hasFuzzyToolPermission = skipTpCheck || toolPermissionService
                .hasToolPermission(CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_FUZZY);

        if (globalContext) {
            if (!hasToolPermission) {
                return null;
            }
            addGlobalAuthoritySearchQuery(searchQuery);
        } else {

            List<String> eduGroupAuthorityNames = eduPermissionService.getOrganizationsOfUser();

            /*
             * if there are no edugroups you you are not allowed to search global return
             * nothing
             */
            if (eduGroupAuthorityNames.isEmpty()) {
                if (!hasToolPermission || !hasFuzzyToolPermission) {
                    return null;
                }
            }

            BoolQuery.Builder groupPathQuery = QueryBuilders.bool();
            for (String eduGroup : eduGroupAuthorityNames) {
                addAuthorityFullPathQuery(eduGroup, groupPathQuery);
            }

            if (groupPathQuery.hasClauses()) {
                searchQuery.must(m -> m.bool(groupPathQuery.build()));
            }
        }
        if (!eduPermissionService.isAdminOrSystem()) {
            searchQuery.mustNot(mn -> mn.bool(b -> b
                    .should(s -> s.term(t -> t.field("properties.cm:authorityName.keyword").value(CCConstants.AUTHORITY_GROUP_ALFRESCO_ADMINISTRATORS)))
                    .should(s -> s.term(t -> t.field("properties.cm:authorityName.keyword").value(CCConstants.AUTHORITY_GROUP_EMAIL_CONTRIBUTORS)))
            ));
        }

        //logger.info("findGroups: " + searchQuery);

        return searchQuery;
    }

    /**
     * @param membershipsOnly (only for admin/system) when true, behave like regular users and show only groups
     *                        false will show all mz of the system
     */
    @Override
    public List<NodeRef> getAllMediacentersNodeRef(boolean membershipsOnly) throws Exception {


        Set<String> memberships = authorityService.getAuthorities();
        boolean isSystemUser = AuthenticationUtil.isRunAsUserTheSystemUser();
        boolean isAdmin = ((memberships != null && memberships.contains(CCConstants.AUTHORITY_GROUP_ALFRESCO_ADMINISTRATORS))
                || "admin".equals(AuthenticationUtil.getFullAuthentication().getName())
                || isSystemUser) ? true : false;


        if (isAdmin && !membershipsOnly) {
            BoolQuery.Builder finalQuery = QueryBuilders.bool()
                    .must(must -> must
                            .match(match -> match
                                    .field("nodeRef.storeRef.protocol")
                                    .query("workspace")))
                    .must(must -> must
                            .match(match -> match
                                    .field("properties.ccm:groupType.keyword")
                                    .query(org.edu_sharing.alfresco.service.AuthorityService.MEDIA_CENTER_GROUP_TYPE)));

            SortDefinition sort = new SortDefinition();
            sort.addSortDefinitionEntry(new SortDefinition.SortDefinitionEntry(CCConstants.getValidLocalName(CCConstants.CM_PROP_AUTHORITY_AUTHORITYDISPLAYNAME), true));
            return this.searchAllByQuery(
                    finalQuery.build(),
                    sort,
                    AUTHORITIES_INDEX, null).getData();
        } else {
            assert memberships != null;
            return memberships.stream().map(m -> {
                org.alfresco.service.cmr.repository.NodeRef nodeRef = authorityService.getAuthorityNodeRef(m);
                if (nodeRef != null && nodeService.hasAspect(nodeRef, QName.createQName(CCConstants.CCM_ASPECT_MEDIACENTER))) {
                    NodeRef ref = new NodeRefImpl(nodeRef);
                    ref.setProperties(new HashMap<>() {{
                        put(CCConstants.CM_PROP_AUTHORITY_NAME, m);
                    }});
                    return ref;
                }
                return null;
            }).filter(Objects::nonNull).collect(Collectors.toList());
        }

    }

    private SearchResultNodeRef searchAllByQuery(QueryVariant query, SortDefinition sortDefinition, String index, Map<SearchFacet, Aggregation> aggregations) throws IOException {
        checkClient();
        SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder().index(index)
                .query(query._toQuery())
                .scroll(Time.of(time -> time.time("60s")))
                .size(100)
                .trackTotalHits(new TrackHits.Builder().enabled(true).build())
                .source(src -> src
                        .filter(filter -> filter.excludes(appendDefaultExcludes(new ArrayList<>())))
                );
        if (aggregations != null) {
            searchRequestBuilder.aggregations(convertSearchFacetAggregations(aggregations));
        }
        if (sortDefinition != null) {
            sortDefinition.applyToSearchSourceBuilder(searchRequestBuilder);
        }
        SearchToken token = new SearchToken();

        return fetchAllFromRequest(null, null, token, searchRequestBuilder, aggregations);
    }

    public List<NodeRef> getAllPinnedCollections() throws IOException {
        BoolQuery.Builder b = QueryBuilders.bool();
        b.must(m -> m.term(t -> t.field("aspects").value(CCConstants.getValidLocalName(CCConstants.CCM_ASPECT_COLLECTION_PINNED))));
        b.must(m -> m.term(t -> t.field("nodeRef.storeRef.protocol").value("workspace")));
        return searchAllByQuery(b.build(), null, WORKSPACE_INDEX, null).getData();
    }

    @Override
    public List<NodeRef> getReferenceObjects(String nodeId) throws IOException {
        //"ASPECT:\"ccm:collection_io_reference\" AND @ccm\\:original:" + QueryParser.escape(nodeId) + " AND NOT @sys\\:node-uuid:" + QueryParser.escape(nodeId)
        BoolQuery.Builder globalConditions = getGlobalConditions(null, null, null);
        BoolQuery.Builder b = QueryBuilders.bool();
        b.must(m -> m.term(
                t -> t.field("aspects").value("ccm:collection_io_reference"))
        ).must(m -> m.term(
                t -> t.field("properties.ccm:original").value(nodeId)
        )).mustNot(mn -> mn.term(
                t -> t.field("properties.sys:node-uuid").value(nodeId)
        ));
        globalConditions.must(m -> m.bool(b.build()));
        return searchAllByQuery(globalConditions.build(), null, WORKSPACE_INDEX, null).getData();
    }

    @Override
    public SearchResultNodeRef getRelevantNodes(int skipCount, int maxItems) throws Throwable {
        MetadataSet mds = MetadataHelper.getMetadataset(ApplicationInfoList.getHomeRepository(), CCConstants.metadatasetdefault_id);
        Map<String, String[]> criteria = SearchRelevancyTool.getCriteria();
        if (criteria.isEmpty()) {
            return new SearchResultNodeRefElastic();
        }
        SearchToken token = new SearchToken();
        token.setFrom(skipCount);
        token.setMaxResult(maxItems);
        return this.search(mds, "stream_relevant", criteria, token);
    }


    @Override
    public SearchResult<EduGroup> searchOrganizations(String pattern, int skipCount, int maxValues, SortDefinition sort, boolean scoped, boolean onlyMemberShips) {
        return searchOrganizations(pattern, skipCount, maxValues, sort, scoped, onlyMemberShips, null);
    }

    @Override
    public SearchResult<EduGroup> searchOrganizations(String pattern, int skipCount, int maxValues, SortDefinition sort, boolean scoped, boolean onlyMemberShips, String groupType) {
        try {
            String searchPattern = pattern == null ? "" : pattern;


            Set<String> memberships;
            {
                Set<String> m = authorityService.getAuthorities();
                if (m == null) {
                    m = Collections.emptySet();
                }
                memberships = m;
            }
            boolean isAdmin = (memberships.contains(CCConstants.AUTHORITY_GROUP_ALFRESCO_ADMINISTRATORS)
                    || "admin".equals(AuthenticationUtil.getFullAuthentication().getName())) ? true : false;

            return AuthenticationUtil.runAsSystem(() -> {
                try {
                    BoolQuery.Builder finalQuery = QueryBuilders.bool()
                            .minimumShouldMatch("1")
                            .should(should -> should
                                    .wildcard(wildcard -> wildcard
                                            .caseInsensitive(true)
                                            .field("properties.cm:authorityName.keyword")
                                            .value("*" + searchPattern + "*")))
                            .should(should -> should
                                    .wildcard(wildcard -> wildcard
                                            .caseInsensitive(true)
                                            .field("properties.cm:authorityDisplayName.keyword")
                                            .value("*" + searchPattern + "*")))
                            .must(must -> must
                                    .match(match -> match
                                            .field("nodeRef.storeRef.protocol")
                                            .query("workspace")))
                            .must(must -> must
                                    .wildcard(exists -> exists
                                            .field("properties.ccm:edu_homedir.keyword")
                                            .value("workspace://*")
                                    ));
                    if (groupType != null) {
                        finalQuery.filter(filter -> filter.term(term -> term
                                .field("properties.ccm:groupType.keyword")
                                .value(groupType)));
                    }

                    //only search organisations the curren user is in,except: its adminuser and onlyMemberShips == true
                    if (onlyMemberShips) {
                        BoolQuery.Builder memberQuery = QueryBuilders.bool().minimumShouldMatch("1");
                        if (!memberships.isEmpty()) {
                            for (String membershib : memberships) {
                                org.alfresco.service.cmr.repository.NodeRef authorityNodeRef = authorityService.getAuthorityNodeRef(membershib);
                                if (authorityNodeRef != null) {
                                    if (nodeService.hasAspect(authorityNodeRef,
                                            QName.createQName(CCConstants.CCM_ASPECT_EDUGROUP))) {
                                        memberQuery.should(should -> should
                                                .match(match -> match
                                                        .field("properties.cm:authorityName.keyword")
                                                        .query(membershib)
                                                )
                                        );

                                    }
                                }
                            }
                            if (!memberQuery.hasClauses()) {
                                return new SearchResult<EduGroup>();
                            }
                            finalQuery.must(must -> must.bool(memberQuery.build()));

                        }
                    } else if (!isAdmin) {
                        // seems not necessary since we filter by user groups anyway
                        // + this will also hide any groups in the user manager for org admins
                        // additionalQuery.append(" AND NOT ISNULL:\"ccm:group_signup_method\"");
                    }

                    SearchResultNodeRef eduGroups = this.searchByQuery(
                            finalQuery.build(),
                            skipCount,
                            maxValues,
                            sort,
                            AUTHORITIES_INDEX, null);
                    // do in transaction for better performance of getProperty
                    return retryingTransactionHelper.doInTransaction(() -> {
                        List<EduGroup> result = new ArrayList<>();
                        for (NodeRef row : eduGroups.getData()) {
                            Map<String, Object> entry = row.getProperties();
                            String nodeRef = (String) entry.get(CCConstants.CCM_PROP_AUTHORITYCONTAINER_EDUHOMEDIR);
                            // when a group folder relation is removed the noderef can be null cause of async solr refresh
                            if (nodeRef != null) {
                                String nodeId = nodeRef.replace("workspace://SpacesStore/", "");
                                EduGroup eduGroup = new EduGroup();
                                eduGroup.setGroupId((String) entry.get(CCConstants.SYS_PROP_NODE_UID));
                                eduGroup.setGroupname((String) entry.get(CCConstants.CM_PROP_AUTHORITY_AUTHORITYNAME));
                                eduGroup.setGroupDisplayName(
                                        (String) entry.get(CCConstants.CM_PROP_AUTHORITY_AUTHORITYDISPLAYNAME));

                                eduGroup.setGroupDisplayName(
                                        (String) entry.get(CCConstants.CM_PROP_AUTHORITY_AUTHORITYDISPLAYNAME));

                                eduGroup.setFolderId(nodeId);
                                try {
                                    org.alfresco.service.cmr.repository.NodeRef folderRef = new org.alfresco.service.cmr.repository.NodeRef(StoreRef.STORE_REF_WORKSPACE_SPACESSTORE, nodeId);
                                    eduGroup.setScope(NodeServiceHelper.getProperty(folderRef, CCConstants.CCM_PROP_EDUSCOPE_NAME));
                                } catch (Throwable t) {
                                    log.warn("Exception while fetching edu organization folder for {}(folder: {})", eduGroup.getGroupId(), nodeId, t);
                                }
                                boolean add = false;
                                for (String group : memberships) {
                                    if (group.equals(CCConstants.AUTHORITY_GROUP_ALFRESCO_ADMINISTRATORS)
                                            || group.equals(eduGroup.getGroupname())) {
                                        add = true;
                                        break;
                                    }
                                }
                                if (scoped) {
                                    String currentScope = NodeServiceInterceptor.getEduSharingScope();
                                    if (eduGroup.getScope() == null && currentScope != null)
                                        add = false;
                                    if (eduGroup.getScope() != null && !eduGroup.getScope().equals(currentScope))
                                        add = false;
                                }
                                if (add) {
                                    result.add(eduGroup);
                                }
                            }
                        }
                        int count = memberships.contains(CCConstants.AUTHORITY_GROUP_ALFRESCO_ADMINISTRATORS) ? eduGroups.getNodeCount() : result.size();
                        return new SearchResult<>(result, skipCount, count);
                    });

                } catch (Throwable t) {
                    throw new Exception(t);
                }
            });
        } catch (Throwable t) {
            throw t;
        }
    }

    public SearchResultNodeRef searchByProperty(
            SearchToken searchToken,
            SearchService.CombineMode combineMode,
            List<String> properties,
            List<String> value,
            List<String> comparator) throws IOException {

        BoolQuery.Builder b = QueryBuilders.bool();
        for (int i = 0; i < properties.size(); i++) {
            int finalI = i;
            String comp = "=";
            if (comparator != null)
                comp = comparator.get(i);

            QueryVariant query;
            if (comp.equals("<=")) {
                RangeQuery.Builder r = QueryBuilders.range();
                r.number(n -> n.field("properties." + properties.get(finalI) + ".number").lte(Double.valueOf(value.get(finalI))));
                query = r.build();
            } else if (comp.equals(">=")) {
                RangeQuery.Builder r = QueryBuilders.range();
                r.number(n -> n.field("properties." + properties.get(finalI) + ".number").gte(Double.valueOf(value.get(finalI))));
                query = r.build();
            } else {
                TermQuery.Builder t = QueryBuilders.term();
                t.field("properties." + properties.get(finalI)).value(value.get(finalI));
                query = t.build();
            }

            if (CombineMode.AND.equals(combineMode)) {
                if (query instanceof RangeQuery) {
                    b.must(m -> m.range((RangeQuery) query));
                } else if (query instanceof TermQuery) {
                    b.must(m -> m.term((TermQuery) query));
                }
            } else {
                if (query instanceof RangeQuery) {
                    b.should(m -> m.range((RangeQuery) query));
                } else if (query instanceof TermQuery) {
                    b.should(m -> m.term((TermQuery) query));
                }
            }
        }
        BoolQuery.Builder globalConditions = getGlobalConditions(null, null, null, null, true);
        globalConditions.must(m -> m.bool(b.build()));
        if (searchToken.getContentType() != null) {
            globalConditions.must(getContentTypeQuery(searchToken.getContentType()));
        }

        if ((searchToken.getMaxResult() - searchToken.getFrom()) > 10000) {
            return searchAllByQuery(globalConditions.build(), searchToken.getSortDefinition(), WORKSPACE_INDEX, null);
        } else {
            return searchByQuery(globalConditions.build(), searchToken.getFrom(), searchToken.getMaxResult(), searchToken.getSortDefinition());
        }
    }

    @Override
    public SearchResultNodeRef search(SearchToken searchToken, boolean scoped) {
        try {
            StoreRef storeRef = (searchToken.getStoreProtocol() != null && searchToken.getStoreName() != null)
                    ? new StoreRef(searchToken.getStoreProtocol(), searchToken.getStoreName())
                    : null;
            BoolQuery.Builder globalConditions = getGlobalConditions(searchToken.getAuthorityScope(), null, null, storeRef, scoped);
            globalConditions.must(searchToken.getElasticQuery()._toQuery());

            Map<SearchFacet, Aggregation> aggregations = null;
            if (searchToken.getFacets() != null && !searchToken.getFacets().isEmpty()) {
                aggregations = searchToken.getFacets()
                        .stream()
                        .collect(Collectors.toMap(s -> s, s ->
                                AggregationBuilders.terms()
                                        .field((MetadataElasticSearchHelper.nonKeywordFacets.contains(s.getProperty())) ? "properties." + s.getProperty() : "properties." + s.getProperty() + ".keyword")
                                        .size(searchToken.getFacetLimit())
                                        .minDocCount(searchToken.getFacetsMinCount())
                                        .build()._toAggregation()));

            }
            return searchByQuery(globalConditions.build(), searchToken.getFrom(), searchToken.getMaxResult(), searchToken.getSortDefinition(), searchToken.getElasticIndex(), aggregations);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public SearchResultNodeRef search(SearchToken searchToken) {
        return search(searchToken, true);
    }

    @Override
    public SearchResult<EduGroup> getAllOrganizations(boolean scoped) {
        return searchOrganizations("", 0, Integer.MAX_VALUE, null, scoped, true);
    }

    @Override
    public SearchResultNodeRef searchByDisplayPath(String path, String index) throws IOException {
        BoolQuery.Builder globalConditions = getGlobalConditions(null, null, null, null, true);
        globalConditions.must(m -> m.wildcard(QueryBuilders.wildcard()
                .field("fulldisplaypath")
                .value(path)
                .build()
        ));
        return searchAllByQuery(globalConditions.build(), null, index, null);
    }

    protected void checkGlobalSearchPermission() throws InsufficientPermissionException {

        if (authTool.getScope() == null) {
            if ((toolPermissionService.hasToolPermission(CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH)
                    || toolPermissionService
                    .hasToolPermission(CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SHARE)))
                return;
            throw new InsufficientPermissionException(
                    "Toolpermission " + CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH + " or "
                            + CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SHARE + " are missing");
        } else {
            if ((toolPermissionService
                    .hasToolPermission(CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SAFE)
                    || toolPermissionService.hasToolPermission(
                    CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SHARE_SAFE)))
                return;
            throw new InsufficientPermissionException(
                    "Toolpermission " + CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SAFE + " or "
                            + CCConstants.CCM_VALUE_TOOLPERMISSION_GLOBAL_AUTHORITY_SEARCH_SHARE_SAFE + " are missing");
        }
    }


    /**
     * Parses an object into a Date instance. The method supports Long and String values.
     * If the provided value is a Long, it will be interpreted as the number of milliseconds
     * since the epoch. If the value is a String, it will attempt to parse it as an ISO-8601
     * formatted date-time string. If the value is of an unsupported type, the method returns null.
     */
    private static Date parseElasticDate(Object value) {
        if (value instanceof Long l) return new Date(l);
        if (value instanceof String s) return Date.from(Instant.parse(s));
        return null;
    }

    @Data
    @AllArgsConstructor
    private static class ResultData {
        private Map<String, InnerHitsResult> innerHits;
        private NodeRef nodeRef;
    }
}
