package org.edu_sharing.restservices.scope.v1.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(name = "ScopeJoinRequest")
public class ScopeJoinRequestDTO {
    /** the token of the invitation link */
    private String token;
}
