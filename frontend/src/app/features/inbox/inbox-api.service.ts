import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../core/workspace/workspace-api';
import { InboxPage, InboxView, Preference, ReplyEligibility, ReplyRequest, ReplyResponse, Thread } from './inbox.models';

@Injectable({providedIn: 'root'})
export class InboxApi {
  private readonly api = inject(WorkspaceApi);

  list(view: InboxView, page = 0, size = 25, leadId?: string, filters?: {channel?: string; connectionId?: string; search?: string; contactId?: string}) {
    let filter = leadId ? '&leadId=' + encodeURIComponent(leadId) : '';
    for (const [key, value] of Object.entries(filters ?? {})) {
      if (value) filter += '&' + key + '=' + encodeURIComponent(value);
    }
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

  queueAttachment(id: string, file: File, requestId: string, replyToMessageId?: string) {
    const body = new FormData();
    body.set('file', file);
    if (replyToMessageId) body.set('replyToMessageId', replyToMessageId);
    return this.api.post<ReplyResponse>('inbox/' + encodeURIComponent(id) + '/replies/attachment', body,
      {'Idempotency-Key': requestId});
  }

  preference(id: string, preference: Preference) {
    return this.api.post<Preference>(`inbox/${encodeURIComponent(id)}/messaging-preferences`, preference);
  }
}
