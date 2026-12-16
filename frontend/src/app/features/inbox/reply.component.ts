import { DatePipe, TitleCasePipe } from '@angular/common';
import { Component, DestroyRef, inject, input, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { errorMessage } from '../../core/workspace/workspace-api';
import { requestId } from '../../shared/utilities/request-id';
import { InboxApi } from './inbox-api.service';
import { ReplyEligibility, ReplyRequest, ReplyTemplate } from './inbox.models';

export function templatePreview(template: ReplyTemplate, values: Record<string,string>) {
  // Use a callback so customer-provided text is neither re-interpolated nor interpreted as replacement syntax.
  const remaining = [...template.parameters];
  return template.preview.replace(/\{\{([a-z0-9_]+)\}\}/gi, (match, label: string) => {
    const index = remaining.findIndex(p => p.label === label);
    const param = index < 0 ? template.parameters.find(p => p.label === label) : remaining.splice(index, 1)[0];
    return param ? values[param.key]?.trim() || '[' + param.label + ']' : match;
  });
}

@Component({
  selector: 'app-reply',
  imports: [DatePipe, TitleCasePipe, ReactiveFormsModule],
  templateUrl: './reply.component.html',
  styleUrl: './reply.component.scss'
})
export class ReplyComponent implements OnInit {
  private readonly api = inject(InboxApi);
  private readonly destroyRef = inject(DestroyRef);
  private readonly builder = inject(NonNullableFormBuilder);
  private requestId = '';
  readonly id = input.required<string>();
  readonly refreshing = input(false);
  readonly reload = output<void>();
  readonly eligibility = signal<ReplyEligibility | null>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly ambiguous = signal(false);
  readonly draft = this.builder.group({
    kind: this.builder.control<ReplyRequest['kind']>('FREE_FORM'),
    text: ['', Validators.maxLength(4096)],
    choice: [''],
    parameters: this.builder.array<string>([])
  });
  readonly evidence = this.builder.group({
    preference: ['OPT_IN'],
    scope: ['WHATSAPP_ALL'],
    reason: ['', [Validators.required, Validators.maxLength(1000)]]
  });
  readonly fields = this.draft.controls;
  readonly parameterLabels = signal<ReplyTemplate['parameters']>([]);

  ngOnInit() {
    this.draft.valueChanges.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => this.requestId = '');
    this.fields.choice.valueChanges.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => this.syncParameters());
    this.check();
  }

  check(refresh = false) {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.api.eligibility(this.id(), refresh).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: eligibility => {
        this.eligibility.set(eligibility);
        if (!eligibility.freeFormAllowed && eligibility.templateAllowed) this.fields.kind.setValue('TEMPLATE');
        else if (!eligibility.templateAllowed && eligibility.freeFormAllowed) this.fields.kind.setValue('FREE_FORM');
        if (!this.selectedTemplate()?.eligible) this.fields.choice.setValue('');
        else this.syncParameters(true);
        this.busy.set(false);
      },
      error: e => {
        this.eligibility.set(null);
        this.fail(e);
      }
    });
  }

  key(template: ReplyTemplate) {
    return template.name + '|' + template.language;
  }

  selectedTemplate() {
    return this.eligibility()?.templates.find(t => this.key(t) === this.fields.choice.value);
  }

  private syncParameters(keepValues = false) {
    const previous = keepValues ? this.parameterValues() : {};
    const params = this.selectedTemplate()?.parameters || [];
    const unique = [...new Map(params.map(p => [p.key, p])).values()];
    this.parameterLabels.set(unique);
    this.fields.parameters.clear();
    for (const parameter of unique) this.fields.parameters.push(this.builder.control(previous[parameter.key] || ''));
  }

  private parameterValues() {
    return Object.fromEntries(this.parameterLabels().map((p,i) => [p.key, this.fields.parameters.at(i).value.trim()]));
  }

  preview(template: ReplyTemplate) {
    return templatePreview(template, this.parameterValues());
  }

  canSend() {
    const eligibility = this.eligibility();
    if (!eligibility || this.busy() || this.refreshing() || this.ambiguous()) return false;
    if (this.fields.kind.value === 'FREE_FORM') {
      return eligibility.freeFormAllowed && this.fields.text.valid && !!this.fields.text.value.trim();
    }
    return eligibility.templateAllowed && !!this.selectedTemplate()?.eligible &&
      this.fields.parameters.controls.every(control => !!control.value.trim());
  }

  send() {
    if (!this.canSend()) return;
    this.busy.set(true);
    this.notice.set('');
    this.error.set('');
    const kind = this.fields.kind.value;
    const template = kind === 'TEMPLATE' ? this.selectedTemplate() : null;
    this.requestId ||= requestId();
    this.api.queue(this.id(), {
      requestId: this.requestId, kind, text: template ? null : this.fields.text.value.trim(),
      templateName: template?.name ?? null, language: template?.language ?? null,
      parameters: template ? this.parameterValues() : {}
    }).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: result => {
        this.busy.set(false);
        this.ambiguous.set(result.state === 'UNCERTAIN' || !!result.reviewRequired);
        this.notice.set('Reply ' + result.state.toLowerCase() + '. Reference ' + result.correlationId + '. ' + (result.failureReason || ''));
        this.fields.text.setValue('');
        this.fields.choice.setValue('');
        this.reload.emit();
      },
      error: e => {
        // A lost HTTP response can mean the intent was already committed. Never retry on a timer or on refresh.
        if (e.status === 0 || e.status >= 500 || e.status === 408) this.ambiguous.set(true);
        this.fail(e);
      }
    });
  }

  discard() {
    this.fields.text.setValue('');
    this.fields.choice.setValue('');
    this.ambiguous.set(false);
    this.error.set('');
    this.notice.set('');
    this.reload.emit();
  }

  record() {
    if (this.busy() || this.evidence.invalid || !this.evidence.controls.reason.value.trim()) return;
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    this.api.preference(this.id(), this.evidence.getRawValue()).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: () => {
        this.evidence.reset();
        this.notice.set('Messaging preference recorded.');
        this.busy.set(false);
        this.check();
      },
      error: e => this.fail(e)
    });
  }

  private fail(e: unknown) {
    this.busy.set(false);
    this.error.set(errorMessage(e));
  }
}
