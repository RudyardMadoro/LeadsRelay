package com.leadsrelay.iam;

import java.util.*;

final class LeadWorkflow {
    static final String NEW="NEW", CONTACTED="CONTACTED", QUALIFIED="QUALIFIED", PROPOSAL_SENT="PROPOSAL_SENT", WON="WON", LOST="LOST";
    static final List<String> OPEN=List.of(NEW,CONTACTED,QUALIFIED,PROPOSAL_SENT);
    static final List<String> ALL=List.of(NEW,CONTACTED,QUALIFIED,PROPOSAL_SENT,WON,LOST);
    private static final Map<String,Set<String>> MOVES=Map.of(
        NEW,Set.of(CONTACTED), CONTACTED,Set.of(NEW,QUALIFIED),
        QUALIFIED,Set.of(CONTACTED,PROPOSAL_SENT), PROPOSAL_SENT,Set.of(QUALIFIED));
    private LeadWorkflow(){}
    static boolean terminal(String stage){return WON.equals(stage)||LOST.equals(stage);}
    static boolean requiresQualification(String stage){return QUALIFIED.equals(stage)||PROPOSAL_SENT.equals(stage)||WON.equals(stage);}
    static boolean canMove(String from,String to){return !terminal(from)&&MOVES.getOrDefault(from,Set.of()).contains(to);}
}
