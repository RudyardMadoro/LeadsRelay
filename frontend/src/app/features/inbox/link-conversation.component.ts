import { Component, DestroyRef, inject, input, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { errorMessage } from '../../core/workspace/workspace-api';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { terminal } from '../leads/lead.models';
import { Thread } from './inbox.models';
import { RecipientSearchComponent } from './start/recipient-search.component';
import { Recipient, StartConversationApi } from './start/start-conversation-api.service';

@Component({
  selector: 'app-link-conversation',
  imports: [ReactiveFormsModule, WorkDialogComponent, RecipientSearchComponent],
  template: `
    @let channel = thread().channel === 'INSTAGRAM' ? 'Instagram' : 'Messenger';
    <app-work-dialog [heading]="'Link ' + channel + ' conversation'" [busy]="busy()" (dismissed)="closed.emit()">
      <p>{{ thread().customer }} · {{ thread().receivingNumber }}</p>
      @if (target(); as lead) {
        <p>Link this customer’s {{ channel }} identity and conversation history to
          <strong>{{ lead.name }} · {{ lead.title }}</strong>?
          People with access to this lead will be able to see the conversation.</p>
        <label class="d-block">How did you confirm the customer and opportunity?
          <textarea class="form-control" rows="3" required maxlength="1000" [formControl]="reason"></textarea>
        </label>
        <div class="d-flex gap-2 mt-3">
          <button type="button" class="btn btn-outline-secondary" [disabled]="busy()" (click)="choose(null)">Choose another lead</button>
          <button type="button" class="btn btn-primary" [disabled]="busy() || !reason.value.trim()" (click)="confirm()">Confirm link</button>
        </div>
      } @else {
        <p>Choose an open opportunity. Verify the customer's identity with evidence beyond their name.</p>
        <app-recipient-search (selected)="choose($event)" />
      }
      @if (error()) { <p role="alert" class="alert alert-danger mt-2">{{ error() }}</p> }
    </app-work-dialog>
  `
})
export class LinkConversationComponent implements OnInit {
  private readonly api = inject(StartConversationApi);
  private readonly destroy = inject(DestroyRef);
  private originalLead?: string;
  readonly thread = input.required<Thread>();
  readonly linked = output<void>();
  readonly closed = output<void>();
  readonly busy = signal(false);
  readonly target = signal<Recipient | null>(null);
  readonly error = signal('');
  readonly reason = new FormControl('', {nonNullable: true});

  ngOnInit() {
    // Keep the original version even when a background refresh changes the current lead.
    this.originalLead = this.thread().leadId;
  }

  choose(person: Recipient | null) {
    this.error.set('');
    this.reason.reset();
    if (person && (!person.leadId || person.leadId === this.originalLead || !person.stage || terminal(person.stage))) {
      this.error.set('Select a different, open opportunity.');
      return;
    }
    this.target.set(person);
  }

  confirm() {
    const lead = this.target()?.leadId;
    if (!lead || this.busy() || !this.reason.value.trim()) return;
    this.busy.set(true);
    this.api.link(this.thread().id, lead, this.reason.value.trim(), this.originalLead).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: () => this.linked.emit(),
      error: err => {
        this.busy.set(false);
        this.error.set(errorMessage(err));
      }
    });
  }
}
