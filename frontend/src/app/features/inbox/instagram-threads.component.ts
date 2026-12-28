import { Component, inject, input, output, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { errorMessage } from '../../core/workspace/workspace-api';
import { InboxApi } from './inbox-api.service';
import { InstagramProfileComponent } from './instagram-profile.component';

// Only an authorised, existing thread can be opened. No recipient is derived from a handle.
@Component({
  selector: 'app-instagram-threads',
  imports: [InstagramProfileComponent],
  template: `
    <button class="btn btn-sm btn-outline-secondary" type="button" [attr.aria-expanded]="expanded()"
            (click)="page.set(0); expanded.set(!expanded())">
      <i class="ti ti-brand-instagram" aria-hidden="true"></i> Instagram conversations
    </button>
    @if (expanded()) {
      <div class="mt-2" aria-live="polite">
        @if (threads.isLoading()) {
          <div class="skeleton" role="status" aria-label="Finding Instagram conversations"></div>
        } @else if (threads.error(); as e) {
          <div class="alert alert-danger" role="alert">{{ errorMessage(e) }}
            <button type="button" class="btn btn-sm btn-light" (click)="threads.reload()">Retry</button>
          </div>
        } @else if (threads.value(); as data) {
          @for (thread of data.items; track thread.id) {
            <div class="border-bottom pb-2">
              <app-instagram-profile [thread]="thread" />
              <button type="button" class="btn btn-sm btn-outline-primary" (click)="openConversation.emit(thread.id)">
                Open Instagram conversation
              </button>
            </div>
          } @empty {
            <p class="small text-muted">No linked Instagram conversation. Wait for the customer to message the account before replying.</p>
          }
          @if (page() > 0 || data.total > data.size) {
            <button type="button" class="btn btn-sm btn-link" [disabled]="!page()" (click)="page.set(page()-1)">Newer</button>
            <button type="button" class="btn btn-sm btn-link" [disabled]="(page()+1)*data.size >= data.total" (click)="page.set(page()+1)">Older</button>
          }
        }
      </div>
    }
  `,
  styles: ':host { display: block; margin-block: .85rem; }'
})
export class InstagramThreadsComponent {
  private readonly api = inject(InboxApi);
  readonly leadId = input<string | null>();
  readonly contactId = input<string | null>();
  readonly openConversation = output<string>();
  readonly expanded = signal(false);
  readonly page = signal(0);
  readonly errorMessage = errorMessage;
  readonly threads = rxResource({
    params: () => {
      const leadId = this.leadId() || undefined;
      const contactId = leadId ? undefined : this.contactId() || undefined;
      return this.expanded() && (leadId || contactId) ? {leadId, contactId, page: this.page()} : undefined;
    },
    stream: ({params}) => this.api.list('TEAM', params.page, 25, params.leadId, {channel: 'INSTAGRAM', contactId: params.contactId})
  });
}
