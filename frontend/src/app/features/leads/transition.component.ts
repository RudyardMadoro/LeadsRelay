import { HttpErrorResponse } from '@angular/common/http';
import { Component, DestroyRef, inject, input, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormBuilder, ReactiveFormsModule } from '@angular/forms';
import { errorMessage } from '../../core/workspace/workspace-api';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { LeadApi } from './lead-api.service';
import { Lead, nextStages, stageTitle, terminal, WorkflowChange } from './lead.models';

export function destinations(status: string) {
  return terminal(status) ? ['REOPEN'] : [...(nextStages[status] ?? []), 'WON', 'LOST'];
}

@Component({
  selector: 'app-transition',
  imports: [ReactiveFormsModule, WorkDialogComponent],
  templateUrl: './transition.component.html'
})
export class TransitionComponent implements OnInit {
  private readonly api = inject(LeadApi);
  private readonly destroy = inject(DestroyRef);
  readonly lead = input.required<Lead>();
  readonly target = input('');
  readonly saved = output<Lead>();
  readonly dismissed = output<void>();
  readonly refresh = output<void>();
  readonly busy = signal(false);
  readonly error = signal('');
  readonly stale = signal(false);
  readonly title = stageTitle;
  readonly form = inject(FormBuilder).nonNullable.group({destination: '', qualification: '', reason: ''});
  choices: string[] = [];

  ngOnInit() {
    const lead = this.lead();
    this.choices = destinations(lead.status);
    this.form.reset({
      qualification: lead.qualificationSummary || '',
      destination: this.target() || (this.choices.length === 1 ? this.choices[0] : '')
    });
  }

  get destination() { return this.form.controls.destination.value; }
  get needsReason() { return this.destination === 'LOST' || this.destination === 'REOPEN'; }
  get needsQualification() { return ['QUALIFIED','PROPOSAL_SENT','WON'].includes(this.destination); }

  submit() {
    if (this.busy() || this.stale()) return;
    const {destination, qualification, reason} = this.form.getRawValue();
    if (!this.choices.includes(destination)) {
      this.error.set('Choose a stage or an outcome.');
      return;
    }
    if (this.needsReason && !reason.trim()) {
      this.error.set('Enter a reason for this change.');
      return;
    }
    if (this.needsQualification && !qualification.trim()) {
      this.error.set('Enter a qualification summary for this stage.');
      return;
    }
    const qualificationSummary = qualification.trim();
    const change: WorkflowChange = this.needsReason
      ? {action: destination === 'REOPEN' ? 'reopen' : 'lost', reason: reason.trim()}
      : destination === 'WON' ? {action: 'won', qualificationSummary}
        : {action: 'stage', stage: destination, qualificationSummary};
    this.busy.set(true);
    this.error.set('');
    this.api.transition(this.lead(), change).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: updated => this.saved.emit(updated),
      error: err => {
        this.error.set(errorMessage(err));
        this.stale.set(err instanceof HttpErrorResponse && err.status === 409);
        this.busy.set(false);
      }
    });
  }
}
