import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../core/workspace/workspace-api';
import { InboxPage, InboxView, Preference, ReplyEligibility, ReplyRequest, ReplyResponse, Thread } from './inbox.models';

@Injectable({providedIn: 'root'})
export class InboxApi {
  private readonly api = inject(WorkspaceApi);

  list(view: InboxView, page = 0, size = 25, leadId?: string) {
    const filter = leadId ? '&leadId=' + encodeURIComponent(leadId) : '';
    return this.api.get<InboxPage>(`inbox?view=${view}&page=${page}&size=${size}${filter}`);
  }

  thread(id: string, page = 0, size = 50) {
    return this.api.get<Thread>(`inbox/${encodeURIComponent(id)}?page=${page}&size=${size}`);
  }

  markRead(id: string) {
    return this.api.post<void>(`inbox/${encodeURIComponent(id)}/read`, {});
  }

  eligibility(id: string, refresh: boolean) {
    return this.api.get<ReplyEligibility>(`inbox/${encodeURIComponent(id)}/reply-eligibility?refreshTemplates=${refresh}`);
  }

  queue(id: string, request: ReplyRequest) {
    return this.api.post<ReplyResponse>(`inbox/${encodeURIComponent(id)}/replies`, request);
  }

  preference(id: string, preference: Preference) {
    return this.api.post<Preference>(`inbox/${encodeURIComponent(id)}/messaging-preferences`, preference);
  }
}
