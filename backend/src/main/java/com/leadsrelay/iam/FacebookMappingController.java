package com.leadsrelay.iam;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import static com.leadsrelay.iam.FormFieldMapping.*;
import static com.leadsrelay.iam.FacebookMappingService.*;

@RestController
@RequestMapping("/api/workspaces/{wid}")
class FacebookMappingController {
    private static final String MAPPING = "/integrations/facebook/forms/{id}/mapping";
    private final FacebookMappingService mapping;

    FacebookMappingController(FacebookMappingService mapping) { this.mapping = mapping; }
    record Preview(Configuration configuration, Map<String,List<String>> answers) {}

    @GetMapping(MAPPING)
    Editor get(@CookieValue(name=IamService.COOKIE,required=false) String token,
               @PathVariable UUID wid, @PathVariable UUID id) {
        return mapping.editor(token,wid,id);
    }
    @PutMapping(MAPPING)
    Editor draft(@CookieValue(name=IamService.COOKIE,required=false) String token,
                 @PathVariable UUID wid, @PathVariable UUID id, @RequestBody Configuration configuration) {
        return mapping.save(token,wid,id,configuration,false);
    }
    @PostMapping(MAPPING+"/activate")
    Editor activate(@CookieValue(name=IamService.COOKIE,required=false) String token,
                    @PathVariable UUID wid, @PathVariable UUID id, @RequestBody Configuration configuration) {
        return mapping.save(token,wid,id,configuration,true);
    }
    @PostMapping(MAPPING+"/validate")
    Validation check(@CookieValue(name=IamService.COOKIE,required=false) String token,
                     @PathVariable UUID wid, @PathVariable UUID id, @RequestBody Configuration configuration) {
        return mapping.validate(token,wid,id,configuration);
    }
    @PostMapping(MAPPING+"/preview")
    Evaluation preview(@CookieValue(name=IamService.COOKIE,required=false) String token,
                       @PathVariable UUID wid, @PathVariable UUID id, @RequestBody Preview input) {
        return mapping.preview(token,wid,id,input.configuration(),input.answers());
    }
    @GetMapping(MAPPING+"/history")
    List<Revision> history(@CookieValue(name=IamService.COOKIE,required=false) String token,
                           @PathVariable UUID wid, @PathVariable UUID id, @RequestParam(defaultValue="0") int page,
                           @RequestParam(defaultValue="25") int size) {
        return mapping.history(token,wid,id,page,size);
    }
    @GetMapping(MAPPING+"/history/{revision}")
    Configuration revision(@CookieValue(name=IamService.COOKIE,required=false) String token,
                           @PathVariable UUID wid, @PathVariable UUID id, @PathVariable UUID revision) {
        return mapping.revision(token,wid,id,revision);
    }
    @GetMapping("/custom-fields")
    List<CustomField> fields(@CookieValue(name=IamService.COOKIE,required=false) String token, @PathVariable UUID wid) {
        return mapping.fields(token,wid);
    }
    @PostMapping("/custom-fields")
    @ResponseStatus(HttpStatus.CREATED)
    CustomField create(@CookieValue(name=IamService.COOKIE,required=false) String token, @PathVariable UUID wid,
                       @RequestBody CustomInput field) {
        return mapping.createField(token,wid,field);
    }
}
