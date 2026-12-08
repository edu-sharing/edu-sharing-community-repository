package org.edu_sharing.service.permission;

import org.alfresco.repo.security.authentication.AuthenticationUtil;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.edu_sharing.repository.client.tools.CCConstants;
import org.edu_sharing.service.nodeservice.NodeServiceInterceptor;
import org.edu_sharing.service.nodeservice.NodeServiceInterceptorPermissions;
import org.edu_sharing.service.nodeservice.PropertiesInterceptorFactory;

import java.util.*;
import java.util.stream.Collectors;

public class PermissionServiceInterceptor implements MethodInterceptor {

    public void init() {

    }

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        String methodName = invocation.getMethod().getName();
        if (methodName.equals("hasPermission") || methodName.equals("hasAllPermissions")) {
            String nodeId = (String) invocation.getArguments()[2];
            Object data = invocation.getArguments()[3];
            // a remote object accessed via a usage or collection reference without the toolpermission of its repository: no content,
            // whether the permissions come from the acl or from the usage
            boolean remoteRestricted = NodeServiceInterceptor.isRemoteRepositoryRestricted(nodeId);
            if (methodName.equals("hasPermission")) {
                if (remoteRestricted && NodeServiceInterceptor.isRemoteRepositoryRestrictedPermission((String) data)) {
                    return false;
                }
                boolean result = (boolean) invocation.proceed();
                // to improve performance, if node seems to have already valid permission, return true
                if (result)
                    return result;

                for (NodeServiceInterceptorPermissions nodeServiceInterceptorPermission : PropertiesInterceptorFactory.getNodeServiceInterceptorPermissions()) {
                    if(nodeServiceInterceptorPermission.hasPermission(nodeId,(String) data)){
                        return true;
                    }
                }

                if (!CCConstants.getUsagePermissions().contains((String) data)) {
                    return false;
                }
                return NodeServiceInterceptor.getIndirectPermissions(nodeId, Collections.singletonList((String) data)).size() == 1;
            } else if (methodName.equals("hasAllPermissions")) {
                Map<String, Boolean> result = (Map<String, Boolean>) invocation.proceed();
                // to improve performance, if node seems to have any valid permissions, return true
                if (result.values().stream().anyMatch((v) -> v)) {
                    return remoteRestricted ? restrictContent(result) : result;
                }
                // fetch all permissions but only allow the onces that are allowed for usages
                List<String> filteredPermissions = Arrays.stream((String[]) data)
                        .filter(CCConstants.getUsagePermissions()::contains).collect(Collectors.toList());
                List<String> validPermissions = NodeServiceInterceptor.getIndirectPermissions(nodeId, filteredPermissions);
                Map<String, Boolean> indirect = filteredPermissions.stream().map(p -> new AbstractMap.SimpleEntry<>(p, validPermissions.contains(p)))
                        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
                return remoteRestricted ? restrictContent(indirect) : indirect;
            }
        } else if (methodName.equals("getPermissionsForAuthority")) {
            String nodeId = (String) invocation.getArguments()[0];
            String authority = (String) invocation.getArguments()[1];
            // do only intercEept in case the current authority is requested
            if (AuthenticationUtil.getFullyAuthenticatedUser().equals(authority)) {
                List<String> result = (List<String>) invocation.proceed();
                if (NodeServiceInterceptor.isRemoteRepositoryRestricted(nodeId)) {
                    // no content, also if the acl grants it (remote objects are usually readable by everyone)
                    List<String> granted = result.isEmpty()
                            ? NodeServiceInterceptor.getIndirectPermissions(nodeId, List.of(CCConstants.PERMISSION_READ))
                            : result;
                    return NodeServiceInterceptor.filterRemoteRepositoryRestricted(granted);
                }
                if (!result.isEmpty()) {
                    return result;
                }
                // fetch all usage permissions at once (a collection check is an elastic query, so only query once)
                // and return them if indirect read access is available (restricted by ccm:restricted_access, if present)
                List<String> indirectPermissions = NodeServiceInterceptor.getIndirectPermissions(nodeId, new ArrayList<>(CCConstants.getUsagePermissions()));
                if (indirectPermissions.contains(CCConstants.PERMISSION_READ)) {
                    return indirectPermissions;
                }
                return result.stream().filter(e -> CCConstants.getUsagePermissions().contains(e)).collect(Collectors.toList());
            }
        }
        return invocation.proceed();
    }

    private static Map<String, Boolean> restrictContent(Map<String, Boolean> permissions) {
        Map<String, Boolean> restricted = new HashMap<>();
        permissions.forEach((permission, granted) -> restricted.put(permission, granted && !NodeServiceInterceptor.isRemoteRepositoryRestrictedPermission(permission)));
        return restricted;
    }
}
