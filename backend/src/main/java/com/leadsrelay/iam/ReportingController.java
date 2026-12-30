package com.leadsrelay.iam;

import java.io.IOException;
import java.util.UUID;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workspaces/{wid}")
class ReportingController {
    private final ReportService reports;
    private final ReportingSettings config;
    private final CommissionLedger ledger;
    private final IamService iam;
    ReportingController(ReportService reports,ReportingSettings config,CommissionLedger ledger,IamService iam){
        this.reports=reports;this.config=config;this.ledger=ledger;this.iam=iam;
    }
    @GetMapping("/reports/{name}")
    Object report(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                  @PathVariable String name,@RequestParam MultiValueMap<String,String> query){
        return reports.report(token,wid,name,query);
    }
    @GetMapping("/reports/{name}/csv")
    void csv(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
             @PathVariable String name,@RequestParam MultiValueMap<String,String> query,HttpServletResponse response) throws IOException {
        reports.export(token,wid,name,query,response);
    }
    @GetMapping("/reports/options/{field}")
    Object options(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,
                   @PathVariable String field,@RequestParam(defaultValue="") String search){
        return reports.options(token,wid,field,search);
    }
    @GetMapping("/settings/reporting")
    Object settings(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid){
        return config.get(token,wid);
    }
    @PutMapping("/settings/reporting")
    Object save(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody ReportingSettings.Settings settings){
        return config.save(token,wid,settings);
    }
    @PostMapping("/commission-plans")
    Object plan(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody CommissionPlan plan){
        return config.publish(token,wid,plan);
    }
    @GetMapping("/commissions/beneficiaries")
    Object beneficiaries(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid){
        iam.require(token,wid,"COMMISSION_ATTRIBUTE");
        return config.members(wid);
    }
    @PostMapping("/commissions/actions")
    void action(@CookieValue(name=IamService.COOKIE,required=false) String token,@PathVariable UUID wid,@RequestBody CommissionLedger.Action action){
        ledger.act(token,wid,action);
    }
}
