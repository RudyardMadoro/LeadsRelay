import { DatePipe } from '@angular/common';
import { Component, effect, inject, input, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { errorMessage } from '../../core/workspace/workspace-api';
import { InboxApi } from '../inbox/inbox-api.service';
import { ConversationSummary } from '../inbox/inbox.models';
import { stageTitle } from './lead.models';

@Component({
  selector: 'app-lead-conversations',
  imports: [RouterLink, DatePipe],
  templateUrl: './conversations.component.html'
})
export class ConversationsComponent {
  private readonly api = inject(InboxApi);
  readonly leadId = input.required<string>();
  readonly title = stageTitle;
  readonly page = signal(0);
  readonly more = signal(false);
  readonly items = signal<ConversationSummary[]>([]);
  readonly loading = signal(true);
  readonly error = signal('');
  readonly revision = signal(0);

  constructor() {
    // The inbox has no lead filter. Check one authorised page, then allow an explicit search further back.
    effect(cleanup => {
      const id = this.leadId();
      const page = this.page();
      this.revision();
      this.loading.set(true);
      this.error.set('');
      const request = this.api.list('TEAM', page, 25).subscribe({
        next: result => {
          this.items.update(current => {
            const matches = result.items.filter(item => item.leadId === id);
            return [...new Map([...current, ...matches].map(item => [item.id, item])).values()];
          });
          this.more.set((page + 1) * result.size < result.total);
          this.loading.set(false);
        },
        error: err => {
          this.error.set(errorMessage(err));
          this.loading.set(false);
        }
      });
      cleanup(() => request.unsubscribe());
    });
  }
}
