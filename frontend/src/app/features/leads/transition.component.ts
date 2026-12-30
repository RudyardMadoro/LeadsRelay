import { HttpErrorResponse } from '@angular/common/http';
import { Component, DestroyRef, inject, input, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormBuilder, FormsModule, ReactiveFormsModule } from '@angular/forms';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage, WorkspaceApi } from '../../core/workspace/workspace-api';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { PipelineDefinition } from './lead-schema';
import { LeadApi } from './lead-api.service';
import { Lead, nextStages, stageTitle, terminal, WorkflowChange } from './lead.models';

export function destinations(status: string, pipeline?: PipelineDefinition, stageId?: string) {
  if (pipeline && stageId) {
    if (pipeline.archived) return [];
    if (terminal(status)) return ['REOPEN'];
    const current = pipeline.stages.find(s => s.id === stageId);
    return pipeline.stages.filter(s => !s.archived && current?.allowedTransitions.includes(s.id)).map(s => s.id);
  }
  return terminal(status) ? ['REOPEN'] : [...(nextStages[status] ?? []), 'WON', 'LOST'];
}

@Component({
  selector: 'app-transition',
  imports: [FormsModule, ReactiveFormsModule, WorkDialogComponent],
  templateUrl: './transition.component.html'
})
export class TransitionComponent implements OnInit {
  private readonly api = inject(LeadApi);
  private readonly destroy = inject(DestroyRef);
  readonly lead = input.required<Lead>();
  readonly target = input('');
  readonly pipeline = input<PipelineDefinition>();
  readonly config = signal<PipelineDefinition | undefined>(undefined);
  readonly saved = output<Lead>();
  readonly dismissed = output<void>();
  readonly refresh = output<void>();
  readonly busy = signal(false);
  readonly error = signal('');
  readonly stale = signal(false);
  readonly title = stageTitle;
  readonly form = inject(FormBuilder).nonNullable.group({destination: '', qualification: '', reason: ''});
  choices: string[] = [];
  readonly session = inject(SessionService);
  readonly workspace = inject(WorkspaceApi);
  members: {id:string;name:string}[] = [];
  sale = {deal:null as number|null, currency:'', closer:null as string|null, shares:[] as {member:string;percent:number}[],
    reason:'',reference:'',notes:''};
  loadMembers() {
    if (!this.members.length) this.workspace.get<{id:string;name:string}[]>('commissions/beneficiaries')
      .pipe(takeUntilDestroyed(this.destroy)).subscribe({next:list=>this.members=list,error:e=>this.error.set(errorMessage(e))});
  }

  ngOnInit() {
    const lead = this.lead();
    if (lead.pipelineId && !this.pipeline()) {
      this.busy.set(true);
      this.api.schema().pipe(takeUntilDestroyed(this.destroy)).subscribe({
        next: schema => {
          this.busy.set(false);
          this.configure(schema.pipelines.find(p => p.id === lead.pipelineId));
        },
        error: err => {
          this.busy.set(false);
          this.stale.set(true);
          this.error.set(errorMessage(err));
        }
      });
    } else this.configure(this.pipeline());
  }

  configure(pipeline?: PipelineDefinition) {
    const lead = this.lead();
    this.config.set(pipeline);
    this.choices = lead.pipelineId && !pipeline ? [] : destinations(lead.status, pipeline, lead.stageId);
    if (!this.choices.length) this.error.set('No transitions available. Check the pipeline configuration.');
    this.form.reset({
      qualification: lead.qualificationSummary || '',
      destination: this.target() || (this.choices.length === 1 ? this.choices[0] : '')
    });
  }

  get destination() { return this.form.controls.destination.value; }
  stage(id: string) { return this.config()?.stages.find(s => s.id === id); }
  get category() { return this.stage(this.destination)?.category || this.destination; }
  get needsReason() { return this.category === 'LOST' || this.category === 'REOPEN'; }
  get needsQualification() { return this.stage(this.destination)?.qualificationRequired ?? ['QUALIFIED','PROPOSAL_SENT','WON'].includes(this.destination); }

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
      ? {action: this.category === 'REOPEN' ? 'reopen' : 'lost', reason: reason.trim(),
          ...(this.config() && qualificationSummary ? {qualificationSummary} : {})}
      : this.category === 'WON' ? {action: 'won', qualificationSummary, ...(this.sale.deal != null || this.sale.reference || this.sale.notes || this.sale.closer || this.sale.shares.length ? {sale:this.sale} : {})}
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
