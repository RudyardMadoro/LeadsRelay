package com.leadsrelay.iam;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workspaces/{wid}/settings")
class WorkspaceSettingsController {
    private final WorkspaceSettings settings;
    private final ServiceCatalogue catalogue;
    private final ConfigHistory history;

    WorkspaceSettingsController(WorkspaceSettings settings,ServiceCatalogue catalogue,ConfigHistory history) {
        this.settings=settings;
        this.catalogue=catalogue;
        this.history=history;
    }

    @GetMapping
    Object get(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid) {
        return settings.get(token,wid);
    }
    @PostMapping
    Object save(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                @Valid @RequestBody WorkspaceSettings.General input) {
        return settings.save(token,wid,input);
    }
    @PostMapping("/availability")
    Object pause(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                 @Valid @RequestBody WorkspaceSettings.Availability input) {
        return settings.availability(token,wid,input);
    }
    @GetMapping("/services")
    Object services(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid) {
        return catalogue.list(token,wid);
    }
    @PostMapping("/services")
    Object service(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                   @Valid @RequestBody ServiceCatalogue.Item item) {
        return catalogue.save(token,wid,item);
    }
    @GetMapping("/history")
    Object history(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                   @RequestParam(defaultValue="0") int offset) {
        return history.history(token,wid,offset);
    }
}
