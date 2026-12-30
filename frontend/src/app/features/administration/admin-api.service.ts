import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../core/workspace/workspace-api';

export interface Member {
  membershipId: string;
  userId: string;
  displayName: string;
  email: string;
  role: string;
  permissions: string[];
  status: string;
}
export interface Team { id: string; name: string; archivedAt: string | null; memberIds?: string[]; managerIds?: string[] }
export interface Invitation { id: string; token: string; expiresAt: string; delivery: string }
export interface AuditEntry {
  id: string;
  actorUserId: string | null;
  occurredAt: string;
  action: string;
  entityType: string;
  reason: string | null;
}
export interface Grants { role: string; permissions: string[] }

export const builtIn: Record<string, string[]> = {
  WORKSPACE_ADMIN:["REPORT_WORKSPACE","VIEW_FINANCIALS","EXPORT_FINANCIALS","EXPORT_DATA","VIEW_REPORTS","VIEW_LEADERBOARD","COMMISSION_ALL","COMMISSION_CONFIGURE","COMMISSION_APPROVE","COMMISSION_REJECT","COMMISSION_PAY","COMMISSION_ADJUST","COMMISSION_ATTRIBUTE","COMMISSION_EXPORT","MANAGE_REPORTS",
    'MANAGE_USERS','MANAGE_TEAMS','MANAGE_INVITATIONS','VIEW_AUDIT',
    'VIEW_SETTINGS','MANAGE_CONFIGURATION','MANAGE_FIELDS','MANAGE_PIPELINES','MANAGE_ROUTING',
    'MANAGE_AVAILABILITY','PREVIEW_ROUTING','REROUTE_LEADS','VIEW_ROUTING_HISTORY'],
  SALES_MANAGER:["REPORT_TEAM","VIEW_LEADERBOARD","COMMISSION_OWN",'VIEW_SALES_DATA','MANAGE_SALES','VIEW_REPORTS','VIEW_SETTINGS',
    'MANAGE_AVAILABILITY','REROUTE_LEADS','VIEW_ROUTING_HISTORY'],
  SALES_REPRESENTATIVE:["REPORT_OWN","COMMISSION_OWN",'VIEW_SALES_DATA','VIEW_ROUTING_HISTORY'],
  REPORTING_VIEWER:['REPORT_WORKSPACE','VIEW_REPORTS']
};

@Injectable({providedIn:'root'})
export class AdminApi {
  private readonly api = inject(WorkspaceApi);
  members() { return this.api.get<Member[]>('members'); }
  teams() { return this.api.get<Team[]>('teams'); }
  audit(offset: number) { return this.api.get<AuditEntry[]>('audit?limit=51&offset=' + offset); }
  changeRole(person: Member, grants: Grants, reason: string) {
    return this.api.patch<void>('members/' + person.membershipId + '/role', {...grants, reason});
  }
  status(person: Member, reason: string) {
    const action = person.status === 'ACTIVE' ? 'suspend' : 'reactivate';
    return this.api.patch<void>('members/' + person.membershipId + '/' + action, {reason});
  }
  saveTeam(name: string, team: Team | null) {
    return team ? this.api.patch<void>('teams/' + team.id, {name}) : this.api.post<void>('teams', {name});
  }
  archive(team: Team, reason: string) { return this.api.delete<void>('teams/' + team.id, {reason}); }
  assign(team: Team, membershipId: string, manager: boolean) {
    return this.api.post<void>('teams/' + team.id + '/assignments', {membershipId, manager});
  }
  removeFromTeam(team: Team, membershipId: string, manager: boolean) {
    return this.api.delete<void>('teams/' + team.id + '/assignments/' + membershipId + '?manager=' + manager);
  }
  invite(email: string, grants: Grants, teamIds: string[]) {
    return this.api.post<Invitation>('invitations', {email, ...grants, teamIds});
  }
  resend(invite: Invitation) { return this.api.post<Invitation>('invitations/' + invite.id + '/resend', {}); }
  revoke(invite: Invitation) { return this.api.delete<void>('invitations/' + invite.id); }
  addService(name: string) { return this.api.post<void>('services', {name}); }
  deactivateService(id: string) { return this.api.delete<void>('services/' + id); }
}
