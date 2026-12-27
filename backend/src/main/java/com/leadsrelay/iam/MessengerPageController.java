package com.leadsrelay.iam;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
class MessengerPageController {
    private static final String BASE="/api/workspaces/{wid}/integrations/messenger";
    private final MessengerPageService pages;
    private final String origin;

    MessengerPageController(MessengerPageService pages,@Value("${app.allowed-origin}") String origin) {
        this.pages=pages;
        this.origin=origin.replaceAll("/+$","");
    }

    record Selection(@NotEmpty @Size(max=50) List<@NotNull @Pattern(regexp="[a-zA-Z0-9_-]{1,255}") String> pageIds,
                     @NotNull @Pattern(regexp="SANDBOX|PRODUCTION") String environment) {}

    @GetMapping(BASE+"/pages")
    Object pages(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid) {
        return pages.pages(session,wid);
    }

    @PostMapping(BASE+"/authorize")
    Object authorize(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid) {
        return Map.of("url",pages.authorize(session,wid));
    }

    @GetMapping("/api/integrations/messenger/callback")
    ResponseEntity<Void> callback(@CookieValue(name=IamService.COOKIE,required=false) String session,
            @RequestParam(required=false) String state,@RequestParam(required=false) String code,
            @RequestParam(required=false) String error) {
        // No query data from Meta is copied to the app URL, including the authorisation code or errors.
        String result=pages.callback(session,state,code,error);
        return ResponseEntity.status(HttpStatus.SEE_OTHER).cacheControl(CacheControl.noStore())
            .header("Referrer-Policy","no-referrer")
            .location(URI.create(origin+"/integrations/messenger?authorization="+result)).build();
    }

    @GetMapping(BASE+"/available")
    Object available(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid) {
        return pages.available(session,wid);
    }

    @PostMapping(BASE+"/pages")
    Object connect(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,
                   @Valid @RequestBody Selection selection) {
        return pages.connect(session,wid,selection.pageIds(),selection.environment());
    }

    @PostMapping(BASE+"/pages/{id}/verify")
    Object verify(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,
                  @PathVariable UUID id) {
        return pages.verify(session,wid,id);
    }

    @PostMapping(BASE+"/pages/{id}/disconnect")
    Object disconnect(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,
                      @PathVariable UUID id) {
        return pages.disconnect(session,wid,id);
    }

    @GetMapping(BASE+"/pages/{id}/picture")
    ResponseEntity<byte[]> picture(@CookieValue(name=IamService.COOKIE,required=false) String session,
                                   @PathVariable UUID wid,@PathVariable UUID id) {
        return pages.picture(session,wid,id);
    }
}
