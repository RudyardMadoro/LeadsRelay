package com.leadsrelay.iam;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
class InstagramAccountController {
    private static final String BASE="/api/workspaces/{wid}/integrations/instagram";
    private final InstagramAccountService accounts;
    private final String origin;

    InstagramAccountController(InstagramAccountService accounts,@Value("${app.allowed-origin}") String origin) {
        this.accounts=accounts;
        this.origin=origin.replaceAll("/+$","");
    }

    record Selection(@NotEmpty @Size(max=50) List<@NotNull @Pattern(regexp="[a-zA-Z0-9_-]{1,255}") String> accountIds,
                     @NotNull @Pattern(regexp="SANDBOX|PRODUCTION") String environment) {}

    @GetMapping(BASE+"/accounts")
    Object accounts(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid) {
        return accounts.accounts(session,wid);
    }

    @PostMapping(BASE+"/authorize")
    Object authorize(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid) {
        return Map.of("url",accounts.authorize(session,wid));
    }

    @GetMapping("/api/integrations/instagram/callback")
    ResponseEntity<Void> callback(@CookieValue(name=IamService.COOKIE,required=false) String session,
            @RequestParam(required=false) String state,@RequestParam(required=false) String code,
            @RequestParam(required=false) String error) {
        // No query data from Meta is copied to the app URL, including the authorisation code or errors.
        String result=accounts.callback(session,state,code,error);
        return ResponseEntity.status(HttpStatus.SEE_OTHER).cacheControl(CacheControl.noStore())
            .header("Referrer-Policy","no-referrer")
            .location(URI.create(origin+"/integrations/instagram?authorization="+result)).build();
    }

    @GetMapping(BASE+"/available")
    Object available(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid) {
        return accounts.available(session,wid);
    }

    @PostMapping(BASE+"/accounts")
    Object connect(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,
                   @Valid @RequestBody Selection selection) {
        return accounts.connect(session,wid,selection.accountIds(),selection.environment());
    }

    @PostMapping(BASE+"/accounts/{id}/verify")
    Object verify(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,
                  @PathVariable UUID id) {
        return accounts.verify(session,wid,id);
    }

    @PostMapping(BASE+"/accounts/{id}/disconnect")
    Object disconnect(@CookieValue(name=IamService.COOKIE,required=false) String session,@PathVariable UUID wid,
                      @PathVariable UUID id) {
        return accounts.disconnect(session,wid,id);
    }

    @GetMapping(BASE+"/accounts/{id}/picture")
    ResponseEntity<byte[]> picture(@CookieValue(name=IamService.COOKIE,required=false) String session,
                                   @PathVariable UUID wid,@PathVariable UUID id) {
        return accounts.picture(session,wid,id);
    }
}
