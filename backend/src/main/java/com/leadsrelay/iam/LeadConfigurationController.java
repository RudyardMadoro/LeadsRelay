package com.leadsrelay.iam;

import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workspaces/{wid}/settings")
class LeadConfigurationController {
    private final PipelineConfiguration configuration;
    private final LeadFields fields;

    LeadConfigurationController(PipelineConfiguration configuration,LeadFields fields) {
        this.configuration=configuration;
        this.fields=fields;
    }

    @GetMapping("/lead-schema")
    PipelineConfiguration.Schema schema(@CookieValue(name=IamService.COOKIE,required=false) String token,
                                        @PathVariable UUID wid) {
        return configuration.schema(token,wid);
    }
    @PostMapping("/fields")
    PipelineConfiguration.Schema field(@CookieValue(name=IamService.COOKIE,required=false) String token,
                                       @PathVariable UUID wid,@RequestBody LeadFields.Field input) {
        fields.save(token,wid,input);
        return configuration.schema(token,wid);
    }
    @PostMapping("/pipelines")
    PipelineConfiguration.Schema pipeline(@CookieValue(name=IamService.COOKIE,required=false) String token,
                                          @PathVariable UUID wid,@RequestBody PipelineConfiguration.Pipeline input) {
        configuration.save(token,wid,input);
        return configuration.schema(token,wid);
    }
}
