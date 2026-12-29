import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, effect, inject, input, output, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { errorMessage } from '../../core/workspace/workspace-api';
import { StatusBadgeComponent } from '../../shared/components/ui';
import { InboxApi } from '../inbox/inbox-api.service';
import { ConversationSummary } from '../inbox/inbox.models';
import { InstagramProfileComponent } from '../inbox/instagram-profile.component';
import { stageTitle } from './lead.models';

@Component({
  selector: 'app-lead-conversations',
  imports: [RouterLink, WorkspaceDatePipe, StatusBadgeComponent, InstagramProfileComponent],
  templateUrl: './conversations.component.html'
})
export class ConversationsComponent {
  private readonly api = inject(InboxApi);
  readonly leadId = input.required<string>();
  readonly startConversation = output<void>();
  readonly title = stageTitle;
  readonly page = signal(0);
  readonly more = signal(false);
  readonly items = signal<ConversationSummary[]>([]);
  readonly loading = signal(true);
  readonly error = signal('');
  readonly revision = signal(0);

  constructor() {
    effect(cleanup => {
      const id = this.leadId();
      const page = this.page();
      this.revision();
      this.loading.set(true);
      this.error.set('');
      const request = this.api.list('TEAM', page, 25, id).subscribe({
        next: result => {
          this.items.update(current => [...new Map([...(page ? current : []), ...result.items].map(item => [item.id, item])).values()]);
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
