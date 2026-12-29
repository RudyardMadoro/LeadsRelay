import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, input } from '@angular/core';
import { AvatarComponent } from '../../shared/components/ui';
import { ConversationSummary, describeReferral } from './inbox.models';

@Component({
  selector: 'app-instagram-profile',
  imports: [AvatarComponent, WorkspaceDatePipe],
  template: `
    @let item = thread();
    <div class="d-flex gap-2 align-items-center">
      <app-avatar [name]="item.customer" [src]="item.avatarUrl" />
      <div>
        <strong>{{ item.customer }}</strong>
        @if (item.username) { <span> {{ '@' + item.username }}</span> }
        <small class="d-block"><i class="ti ti-brand-instagram" aria-hidden="true"></i>
          Instagram account {{ item.receivingNumber }} · {{ item.owner || 'Unassigned' }}</small>
      </div>
    </div>
    @if (item.firstCustomerAt) { <small>First interaction · {{ item.firstCustomerAt | workspaceDate:'medium' }}</small> }
    @if (item.lastInteractionAt || item.latestCustomerAt; as last) { <small>Last interaction · {{ last | workspaceDate:'medium' }}</small> }
    @if (item.firstTouch && referral(item.firstTouch)) { <small>First touch · {{ referral(item.firstTouch) }}</small> }
  `,
  styles: ':host { display: grid; gap: .2rem; margin-block: .5rem; overflow-wrap: anywhere; } small { color: var(--muted); }'
})
export class InstagramProfileComponent {
  readonly thread = input.required<ConversationSummary>();
  readonly referral = describeReferral;
}
