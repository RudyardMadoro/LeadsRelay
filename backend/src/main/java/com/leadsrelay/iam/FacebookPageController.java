package com.leadsrelay.iam;

import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.*;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@RestController
class FacebookPageController {
    private static final String BASE = "/api/workspaces/{wid}/integrations/facebook";
    private static final String WEBHOOK = "/api/webhooks/meta/facebook";
    private final FacebookPageService pages;
    private final MetaWebhookAuth auth;
    private final FacebookWebhookService webhook;

    FacebookPageController(FacebookPageService pages, MetaWebhookAuth auth, FacebookWebhookService webhook) {
        this.pages = pages;
        this.auth = auth;
        this.webhook = webhook;
    }
    record Connect(@NotBlank @Pattern(regexp="[A-Za-z0-9_-]{1,255}") String pageId, @NotBlank String environment,
                   @Size(max=8192) String accessToken) {}
    record Reconnect(@Size(max=8192) String accessToken) {}
    record Enable(@NotNull Boolean enabled) {}

    @GetMapping(value=WEBHOOK,produces=MediaType.TEXT_PLAIN_VALUE)
    String callback(@RequestParam(name="hub.mode", required=false) String mode,
                    @RequestParam(name="hub.challenge", required=false) String challenge,
                    @RequestParam(name="hub.verify_token", required=false) String token) {
        return auth.verify(mode,challenge,token);
    }
    @PostMapping(value=WEBHOOK,consumes=MediaType.APPLICATION_JSON_VALUE)
    Object receive(@RequestHeader(name="X-Hub-Signature-256",required=false) String signature,HttpServletRequest request) throws java.io.IOException {
        return webhook.receive(signature,request.getInputStream().readNBytes(FacebookWebhookService.MAX_BATCH_BYTES+1));
    }
    @GetMapping(BASE+"/pages")
    Object pages(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid) {
        return pages.pages(session,wid);
    }
    @GetMapping(BASE+"/available-pages")
    Object available(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid) {
        return pages.available(session,wid);
    }
    @PostMapping(BASE+"/pages")
    Object connect(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,
                   @Valid @RequestBody Connect request) {
        return pages.connect(session,wid,request.pageId(),request.accessToken(),request.environment());
    }
    @PostMapping(BASE+"/pages/{id}/verify")
    Object verify(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID id) {
        return pages.verify(session,wid,id,null,false);
    }
    @PostMapping(BASE+"/pages/{id}/reconnect")
    Object reconnect(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID id,
                     @Valid @RequestBody(required=false) Reconnect request) {
        return pages.verify(session,wid,id,request==null?null:request.accessToken(),true);
    }
    @PostMapping(BASE+"/pages/{id}/disable")
    Object disable(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID id) {
        return pages.disable(session,wid,id);
    }
    @PostMapping(BASE+"/pages/{id}/forms/sync")
    Object sync(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID id) {
        return pages.sync(session,wid,id);
    }
    @GetMapping(BASE+"/pages/{id}/forms")
    Object forms(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID id,
                 @RequestParam(defaultValue="") String search,@RequestParam(defaultValue="") String status,
                 @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size) {
        return pages.forms(session,wid,id,search,status,page,size);
    }
    @GetMapping(BASE+"/forms/{id}")
    Object details(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID id) {
        return pages.details(session,wid,id);
    }
    @PostMapping(BASE+"/forms/{id}/enabled")
    Object enable(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,@PathVariable UUID id,
                  @Valid @RequestBody Enable request) {
        return pages.enable(session,wid,id,request.enabled());
    }
}
