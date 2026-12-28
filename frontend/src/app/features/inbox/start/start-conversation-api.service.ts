import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../../core/workspace/workspace-api';
import { LeadPage } from '../../leads/lead.models';
import { ReplyEligibility, ReplyRequest } from '../inbox.models';

export interface Recipient {
  contactId: string;
  leadId?: string;
  name: string;
  companyName?: string;
  phone?: string;
  title?: string;
  service?: string;
  stage?: string;
  owner?: string;
  hasConversation: boolean;
}

export interface RecipientTarget {
  leadId?: string;
  contactId?: string;
  connectionId?: string;
  countryCode?: string;
  phone?: string;
}

export interface Resolution {
  recipient: Recipient;
  phones: string[];
  countryCode?: string;
  countries: string[];
  normalizedPhone?: string;
  phoneError?: string;
  canEdit: boolean;
  canReconsent?: boolean;
  connections: {id: string; displayName: string; number: string; status: string; eligible: boolean}[];
  connectionId?: string;
  conversationId?: string;
  conflict?: string;
  canLink?: boolean;
  currentLeadId?: string;
  currentTitle?: string;
  reviewPending?: boolean;
  eligibility?: ReplyEligibility & {consentRecorded: boolean};
  fields: Record<string, string>;
  consent: 'OPT_IN' | 'OPT_OUT' | 'UNKNOWN';
  purpose?: 'WHATSAPP_ALL' | 'WHATSAPP_UTILITY';
  marketingOptOut?: boolean;
}

export interface ConsentRecord {
  leadId?: string;
  phone?: string;
  countryCode?: string;
  normalizedPhone?: string;
  preference: 'OPT_IN' | 'OPT_OUT';
  scope: 'WHATSAPP_ALL' | 'WHATSAPP_MARKETING' | 'WHATSAPP_UTILITY' | 'MESSENGER_ALL' | 'INSTAGRAM_ALL';
  source: 'WEBSITE' | 'FACEBOOK' | 'TELEPHONE' | 'IN_PERSON' | 'WRITTEN' | 'EXISTING_CUSTOMER' | 'OTHER';
  evidenceAt: string;
  reason: string;
}

export function countryOptions(codes: string[]) {
  const names = new Intl.DisplayNames(['en'], {type: 'region'});
  return codes.map(code => ({code, name: names.of(code) || code})).sort((a, b) => a.name.localeCompare(b.name));
}

@Injectable({providedIn: 'root'})
export class StartConversationApi {
  private readonly api = inject(WorkspaceApi);

  recipients(search: string, page: number, contactId?: string | null) {
    const path = 'inbox/recipients?search=' + encodeURIComponent(search) + '&page=' + page + '&size=8';
    return this.api.get<LeadPage<Recipient>>(contactId ? path + '&contactId=' + encodeURIComponent(contactId) : path);
  }

  resolve(target: RecipientTarget, refreshTemplates = false) {
    return this.api.post<Resolution>('inbox/resolve', {...target, channel: 'WHATSAPP', refreshTemplates});
  }

  initiate(target: RecipientTarget & {contactId: string; connectionId: string; normalizedPhone: string; conversationId?: string},
           draft: ReplyRequest) {
    return this.api.post<{conversationId: string; state: string; id: string}>('inbox/initiate',
      {...target, channel: 'WHATSAPP', ...draft}, {'Idempotency-Key': draft.requestId});
  }

  countries() {
    return this.api.get<string[]>('inbox/countries');
  }

  link(conversationId: string, leadId: string, reason: string, expectedLeadId?: string) {
    return this.api.post<void>('inbox/' + encodeURIComponent(conversationId) + '/link',
      {leadId, reason, expectedLeadId, expectUnlinked: !expectedLeadId});
  }

  editPhone(contactId: string, phone: string, countryCode?: string) {
    return this.api.patch<{phone: string}>('inbox/recipients/' + encodeURIComponent(contactId) + '/phone', {phone, countryCode});
  }

  consent(contactId: string, record: ConsentRecord) {
    return this.api.post<void>('inbox/recipients/' + encodeURIComponent(contactId) + '/consent', record);
  }
}
