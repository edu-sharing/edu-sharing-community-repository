package org.edu_sharing.restservices.exception_mapper;

import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import org.edu_sharing.alfresco.service.toolpermission.ToolPermissionException;
import org.edu_sharing.restservices.DAOException;
import org.edu_sharing.restservices.shared.ErrorResponse;
import org.springframework.stereotype.Component;

/**
 * a missing toolpermission thrown straight from an endpoint (e.g. via ToolPermissionHelper.throwIfToolpermissionMissing)
 * is a 403, not a 500
 */
@Component
public class ToolPermissionExceptionMapper implements ExceptionMapper<ToolPermissionException> {
    @Override
    public Response toResponse(ToolPermissionException exception) {
        return ErrorResponse.createResponse(DAOException.mapping(exception), ErrorResponse.ErrorResponseLogging.relaxed);
    }
}
