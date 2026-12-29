import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../core/workspace/workspace-api';
import type { LeadSchema } from './lead-schema';
import type { FacebookFilters } from '../facebook/facebook-api';
import type {
  CreateLead, DuplicateContact, Lead, LeadContact, LeadEvent, LeadPage,
  LeadServiceItem, LeadStage, RelatedLead, WorkflowChange
} from './lead.models';

export type LeadFilters = Record<string, string | number | boolean>;

function query(filters: LeadFilters) {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(filters)) {
    if (value !== '' && value !== false) params.set(key, String(value));
  }
  return params.size ? '?' + params : '';
}

@Injectable({ providedIn: 'root' })
export class LeadApi {
  private readonly api = inject(WorkspaceApi);

  schema() {
    return this.api.get<LeadSchema>('settings/lead-schema');
  }

  saveFields(lead:Lead, customValues:Record<string,unknown>) {
    return this.api.post<Lead>('leads/' + encodeURIComponent(lead.id) + '/fields', {version:lead.version, customValues});
  }

  reroute(lead: Lead, reason: string) {
    return this.api.post<{explanation:string}>('leads/' + encodeURIComponent(lead.id) + '/reroute',
      {reason, confirmed:true, version:lead.version});
  }

  leads(filters: LeadFilters) {
    return this.api.get<LeadPage<Lead>>('leads' + query(filters));
  }

  pipeline(filters: LeadFilters = {}) {
    return this.api.get<{stages: LeadStage[]}>('pipeline' + query(filters));
  }

  detail(id: string) {
    return this.api.get<Lead>('leads/' + encodeURIComponent(id));
  }

  activity(id: string, page: number) {
    return this.api.get<LeadPage<LeadEvent>>('leads/' + encodeURIComponent(id) + '/activity' + query({page, size: 10}));
  }

  create(lead: CreateLead, key: string) {
    return this.api.post<Lead>('leads', lead, {'Idempotency-Key': key});
  }

  transition(lead: Lead, change: WorkflowChange) {
    const {action, ...input} = change;
    return this.api.post<Lead>('leads/' + encodeURIComponent(lead.id) + '/' + action, {...input, version: lead.version});
  }

  services(includeInactive = true) {
    return this.api.get<LeadServiceItem[]>('services' + query({includeInactive}));
  }

  contacts(search: string) {
    return this.api.get<LeadContact[]>('contacts' + query({search}));
  }

  duplicates(email: string, phone: string) {
    return this.api.get<DuplicateContact[]>('contacts/duplicates' + query({email, phone}));
  }

  related(contactId: string, serviceId = '') {
    return this.api.get<RelatedLead[]>('contacts/' + encodeURIComponent(contactId) + '/leads' + query({serviceId}));
  }

  facebookFilters() {
    return this.api.get<FacebookFilters>('facebook/filters');
  }
}
