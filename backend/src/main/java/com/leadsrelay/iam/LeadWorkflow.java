package com.leadsrelay.iam;

import java.util.*;

final class LeadWorkflow {
    static final String NEW="NEW", CONTACTED="CONTACTED", QUALIFIED="QUALIFIED", PROPOSAL_SENT="PROPOSAL_SENT", WON="WON", LOST="LOST";
    static final List<String> ALL=List.of(NEW,CONTACTED,QUALIFIED,PROPOSAL_SENT,WON,LOST);
    private LeadWorkflow(){}
    static boolean terminal(String stage){return WON.equals(stage)||LOST.equals(stage);}

}
