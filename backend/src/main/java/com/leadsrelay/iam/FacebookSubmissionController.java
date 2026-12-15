package com.leadsrelay.iam;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workspaces/{wid}")
class FacebookSubmissionController {
    private final FacebookSubmissionQueries queries;
    private final FacebookSubmissionService service;
    FacebookSubmissionController(FacebookSubmissionQueries queries,FacebookSubmissionService service) {
        this.queries=queries;this.service=service;
    }
    @GetMapping("/facebook/summary")
    Object summary(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid) {
        return queries.summary(session,wid);
    }
    @GetMapping("/facebook/filters")
    Object filters(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@RequestParam(defaultValue="false")boolean review) {
        return queries.filters(session,wid,review);
    }
    @GetMapping("/facebook/submissions")
    Object list(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,
            @ModelAttribute FacebookSubmissionQueries.Filter filter) {
        return queries.list(session,wid,filter);
    }
    @GetMapping("/facebook/submissions/{id}")
    Object detail(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID id) {
        return queries.detail(session,wid,id);
    }
    @GetMapping("/leads/{lead}/facebook-submissions")
    Object source(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID lead) {
        return queries.leadSubmissions(session,wid,lead);
    }
    @PostMapping("/facebook/submissions/{id}/{action:retry|reprocess|resolve|dismiss}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void act(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID id,
            @PathVariable String action,@RequestBody FacebookSubmissionService.Resolution resolution) {
        service.act(session,wid,id,action,resolution);
    }
    @PostMapping("/facebook/submissions/{id}/redact-answers")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void redact(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID id,
            @RequestBody FacebookSubmissionService.PrivacyRequest request) {
        service.redactAnswers(session,wid,id,request);
    }
}
