import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../core/workspace/workspace-api';
import { Lead, LeadPage } from '../leads/lead.models';
import { Assignee } from '../tasks/work.models';

export interface QueuePage extends LeadPage<QueuedLead> {
  teams?: {id:string;name:string}[];
}
export interface QueuedLead {
  intakeSource: string;
  intakeChannel?: string;
  createdAt: string;
  lastAttemptAt?: string;
  routingStatus?: string;
  teamId?: string;
  id: string;
  title: string;
  serviceName: string;
  stage: string;
  queueName: string;
  reason: string;
  unassignedSince: string;
  selfClaimEnabled: boolean;
  version: number;
}

export interface Representative extends Assignee {
  email: string;
  role: string;
}

export interface Transfer {
  membershipId: string;
  reason: string;
  retainPreviousAsCollaborator: boolean;
  taskReassignments: {taskId: string; membershipId: string; version: number}[];
}

@Injectable({ providedIn: 'root' })
export class AssignmentApi {
  private readonly api = inject(WorkspaceApi);

  queue(search: string, serviceId: string, page: number, filters:Record<string,string>) {
    const params = new URLSearchParams({search, page: String(page), size: '20'});
    if (serviceId) params.set('serviceId', serviceId);
    for (const [key,value] of Object.entries(filters)) {
      if (key === 'teamId' && value === 'workspace') params.set('workspaceQueue','true');
      else if (value) params.set(key,value);
    }
    return this.api.get<QueuePage>('queues/unassigned?' + params);
  }

  eligible(leadId: string | null, search: string, serviceId?: string) {
    const params = new URLSearchParams(leadId ? {leadId, search} : {search});
    if (serviceId) params.set('serviceId',serviceId);
    return this.api.get<Representative[]>('assignments/eligible?' + params);
  }

  claim(lead: QueuedLead) {
    return this.api.post<Lead>(`leads/${lead.id}/claim`, {version: lead.version});
  }

  assign(lead: Lead, role: 'owner' | 'collaborators', membershipId: string) {
    return this.api.post<Lead>(`leads/${lead.id}/${role}`, {membershipId, version: lead.version});
  }

  remove(lead: Lead, member: Assignee) {
    return this.api.delete<Lead>(`leads/${lead.id}/collaborators/${member.membershipId}?version=${lead.version}`);
  }

  transfer(lead: Lead, transfer: Transfer) {
    return this.api.post<Lead>(`leads/${lead.id}/transfer`, {...transfer, version: lead.version});
  }
}
