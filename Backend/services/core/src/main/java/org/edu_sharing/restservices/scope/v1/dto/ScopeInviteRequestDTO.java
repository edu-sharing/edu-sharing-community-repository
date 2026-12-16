package org.edu_sharing.restservices.scope.v1.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

@Data
@Schema(name = "ScopeInviteRequest")
public class ScopeInviteRequestDTO {
    /** mail addresses to invite, each gets its own link */
    private List<String> emails;
}
