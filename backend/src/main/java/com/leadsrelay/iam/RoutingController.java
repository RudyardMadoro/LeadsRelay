package com.leadsrelay.iam;

import static com.leadsrelay.iam.RoutingRules.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workspaces/{wid}")
class RoutingController {
    private final RoutingCatalog catalog;
    private final RoutingService routing;
    RoutingController(RoutingCatalog catalog,RoutingService routing) {
        this.catalog=catalog;
        this.routing=routing;
    }
    record Simulation(Map<String,JsonNode> input,Rule draft) {}
    record Reroute(Long version,String reason,boolean confirmed) {}

    @GetMapping("/routing/fields")
    Object fields(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid) {
        return catalog.fields(token,wid);
    }
    @GetMapping("/routing/rules")
    Object rules(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid) {
        return catalog.rules(token,wid);
    }
    @GetMapping("/routing/rules/{id}/versions")
    Object versions(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@PathVariable UUID id) {
        return catalog.versions(token,wid,id);
    }
    @PostMapping("/routing/rules")
    Object save(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody Rule rule) {
        return catalog.save(token,wid,rule);
    }
    @PostMapping("/routing/order")
    Object order(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody List<Version> order) {
        return catalog.reorder(token,wid,order);
    }
    @PostMapping("/routing/preview")
    Object preview(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody Simulation simulation) {
        return routing.preview(token,wid,simulation.input(),simulation.draft());
    }
    @PostMapping("/leads/{id}/reroute")
    Object reroute(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                   @PathVariable UUID id,@RequestBody Reroute request) {
        return routing.reroute(token,wid,id,request.version(),request.reason(),request.confirmed());
    }
    @GetMapping("/routing/history")
    Object history(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid) {
        return routing.history(token,wid);
    }
}

@Component
@ConditionalOnProperty(name="app.webhook-worker-enabled",havingValue="true")
class RoutingRetryJob {
    private final RoutingService routing;
    RoutingRetryJob(RoutingService routing) { this.routing=routing; }

    @Scheduled(fixedDelayString="${app.webhook-poll-ms:2000}")
    void process() {
        for (int i=0;i<10;i++) if (!routing.retryNext()) break;
    }
}
