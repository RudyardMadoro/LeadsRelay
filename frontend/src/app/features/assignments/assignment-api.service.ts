import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../core/workspace/workspace-api';
import { Lead, LeadPage } from '../leads/lead.models';
import { Assignee } from '../tasks/work.models';

export interface QueuedLead {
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

  queue(search: string, serviceId: string, page: number) {
    const params = new URLSearchParams({search, page: String(page), size: '20'});
    if (serviceId) params.set('serviceId', serviceId);
    return this.api.get<LeadPage<QueuedLead>>('queues/unassigned?' + params);
  }

  eligible(leadId: string, search: string) {
    const params = new URLSearchParams({leadId, search});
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
