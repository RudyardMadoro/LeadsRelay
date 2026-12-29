import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, label, StatusBadgeComponent } from '../../shared/components/ui';
import { LeadApi } from '../leads/lead-api.service';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { Candidate, IntegrationApi, Resolution, Review } from './integration-api.service';

@Component({
  selector: 'app-reviews',
  imports: [AvatarComponent, WorkspaceDatePipe, ReactiveFormsModule, StatusBadgeComponent, WorkDialogComponent],
  templateUrl: './reviews.component.html',
  styleUrl: './integrations.scss'
})
export class ReviewsComponent {
  private readonly api = inject(IntegrationApi);
  private readonly leads = inject(LeadApi);
  private readonly session = inject(SessionService);
  private readonly destroyRef = inject(DestroyRef);
  readonly label = label;
  readonly errorMessage = errorMessage;
  readonly reviews = rxResource({stream: () => this.api.reviews()});
  readonly state = signal('PENDING');
  readonly search = signal('');
  readonly selected = signal<Review | null>(null);
  readonly action = signal<Resolution['action']>('LINK_EXISTING');
  readonly services = rxResource({
    params: () => this.selected() && this.action() === 'CREATE_NEW' && this.session.can('VIEW_SALES_DATA')
      ? this.session.workspaceId() : undefined,
    stream: () => this.leads.services(false)
  });
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly form = inject(NonNullableFormBuilder).group({
    choice: ['', Validators.required],
    title: ['', Validators.maxLength(300)],
    service: [''],
    reason: ['', [Validators.required, Validators.maxLength(1000)]]
  });
  readonly rows = computed(() => {
    const search = this.search().trim().toLowerCase();
    return this.reviews.value()?.filter(item => item.state === this.state() &&
      [item.contact, item.message, item.reason].some(value => value.toLowerCase().includes(search)));
  });
  readonly linkable = computed(() => {
    const review = this.selected();
    return review?.candidates.filter(c => c.leadId && ((review.channel !== 'FACEBOOK_MESSENGER' && review.channel !== 'INSTAGRAM') ||
      (c.stage !== 'WON' && c.stage !== 'LOST'))) ?? [];
  });
  readonly hasLeads = computed(() => this.linkable().length > 0);
  readonly options = computed(() => {
    const review = this.selected();
    if (!review) return [];
    if (this.action() === 'LINK_EXISTING') return this.linkable();
    const contacts = new Map<string, Candidate>();
    for (const c of review.candidates) {
      if (!contacts.has(c.contactId)) contacts.set(c.contactId, c);
    }
    return [...contacts.values()];
  });

  open(review: Review) {
    this.selected.set(review);
    this.form.reset();
    this.error.set('');
    this.choose(this.hasLeads() ? 'LINK_EXISTING' : 'CREATE_NEW');
  }

  choose(action: Resolution['action']) {
    this.action.set(action);
    this.form.controls.choice.reset();
    this.form.controls.service.reset();
  }

  resolve() {
    const row = this.selected();
    if (!row || this.form.invalid || this.busy() || row.state !== 'PENDING') return;
    const {choice, reason, title, service} = this.form.getRawValue();
    const action = this.action();
    if (!reason.trim() || !this.options().some(c => (action === 'LINK_EXISTING' ? c.leadId : c.contactId) === choice)) return;
    const base = {version: row.version, reason: reason.trim()};
    const input: Resolution = action === 'LINK_EXISTING'
      ? {...base, action, leadId: choice}
      : {...base, action, contactId: choice, title: title.trim() || undefined, serviceId: service || undefined};
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    this.api.resolve(row.id, input).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: result => {
        this.busy.set(false);
        this.selected.set(null);
        this.notice.set('Review resolved. ' + label(result.resolutionAction) + ' recorded.');
        this.reviews.reload();
      },
      error: e => {
        this.busy.set(false);
        this.error.set(errorMessage(e));
      }
    });
  }
}
