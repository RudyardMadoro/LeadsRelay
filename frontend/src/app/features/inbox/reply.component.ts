import { DatePipe } from '@angular/common';
import { Component, DestroyRef, inject, input, OnInit, output, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { errorMessage } from '../../core/workspace/workspace-api';
import { requestId } from '../../shared/utilities/request-id';
import { InboxApi } from './inbox-api.service';
import { ReplyEligibility, ReplyRequest } from './inbox.models';
import { ConsentFormComponent } from './start/consent-form.component';
import { TemplateComposerComponent, TemplateDraft } from './start/template-composer.component';
export { templatePreview } from './start/template-composer.component';

@Component({
  selector: 'app-reply',
  imports: [DatePipe, ReactiveFormsModule, ConsentFormComponent, TemplateComposerComponent],
  templateUrl: './reply.component.html',
  styleUrl: './reply.component.scss'
})
export class ReplyComponent implements OnInit {
  private readonly api = inject(InboxApi);
  private readonly destroyRef = inject(DestroyRef);
  private readonly builder = inject(NonNullableFormBuilder);
  private requestId = '';
  readonly id = input.required<string>();
  readonly messenger = input(false);
  readonly attachment = signal<File | null>(null);
  readonly submitting = signal(false);
  readonly refreshing = input(false);
  readonly reload = output<void>();
  readonly eligibility = signal<ReplyEligibility | null>(null);
  readonly busy = signal(false);
  readonly error = signal('');
  readonly notice = signal('');
  readonly ambiguous = signal(false);
  readonly templateDraft = new TemplateDraft(() => this.eligibility()?.templates ?? []);
  readonly key = this.templateDraft.key;
  readonly draft = this.builder.group({
    kind: this.builder.control<ReplyRequest['kind']>('FREE_FORM'),
    text: ['', Validators.maxLength(4096)],
    choice: this.templateDraft.choice,
    parameters: this.templateDraft.parameters
  });
  readonly evidence = viewChild(ConsentFormComponent);
  readonly fields = this.draft.controls;

  ngOnInit() {
    this.draft.valueChanges.pipe(takeUntilDestroyed(this.destroyRef)).subscribe(() => this.requestId = '');
    this.check();
  }

  check(refresh = false) {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set('');
    this.api.eligibility(this.id(), refresh && !this.messenger()).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: eligibility => {
        const wasOpen = this.eligibility()?.freeFormAllowed;
        this.eligibility.set(eligibility);
        if (this.messenger()) this.fields.kind.setValue('FREE_FORM', {emitEvent: false});
        else if (!eligibility.freeFormAllowed && eligibility.templateAllowed) this.fields.kind.setValue('TEMPLATE');
        else if (eligibility.freeFormAllowed && (!eligibility.templateAllowed || (!wasOpen && !this.fields.choice.value))) {
          this.fields.kind.setValue('FREE_FORM');
        }
        if (!this.messenger()) {
          if (!this.templateDraft.selectedTemplate()?.eligible) this.fields.choice.setValue('');
          else this.templateDraft.syncParameters(true);
        }
        this.busy.set(false);
      },
      error: e => {
        this.eligibility.set(null);
        this.fail(e);
      }
    });
  }

  canSend() {
    const eligibility = this.eligibility();
    if (!eligibility || this.busy() || this.refreshing() || this.ambiguous()) return false;
    if (this.messenger()) {
      if (!eligibility.freeFormAllowed || !eligibility.windowOpen ||
          (eligibility.windowExpiresAt && Date.parse(eligibility.windowExpiresAt) <= Date.now())) return false;
      const file = this.attachment();
      const text = this.fields.text.value.trim();
      return file ? !text && !this.fileError(file, eligibility) : !!text && !this.overLimit();
    }
    if (this.fields.kind.value === 'FREE_FORM') {
      return eligibility.freeFormAllowed && this.fields.text.valid && !!this.fields.text.value.trim();
    }
    return eligibility.templateAllowed && this.templateDraft.canSend();
  }

  overLimit() {
    const text = this.fields.text.value.trim();
    return text.length > 2000 && Array.from(text).length > 2000;
  }

  selectAttachment(file: File | null) {
    if (!this.messenger() || this.busy() || this.ambiguous()) return;
    const error = file ? this.fileError(file, this.eligibility()) : '';
    this.error.set(error);
    this.attachment.set(error ? null : file);
    this.requestId = '';
  }

  private fileError(file: File, rules: ReplyEligibility | null) {
    if (!rules?.attachmentAllowed) return 'Attachments are unavailable. Refresh the reply rules.';
    if (!file.size || file.size > (rules.maxAttachmentBytes ?? 0)) return 'Choose a non-empty file within the size limit.';
    if (!rules.attachmentTypes?.includes(file.type)) return 'Choose a supported file type.';
    return '';
  }

  send() {
    if (!this.canSend()) return;
    this.busy.set(true);
    this.submitting.set(true);
    this.notice.set('');
    this.error.set('');
    const kind = this.fields.kind.value;
    const template = kind === 'TEMPLATE' ? this.templateDraft.selectedTemplate() : null;
    this.requestId ||= requestId();
    const file = this.attachment();
    const enqueue = file ? this.api.queueAttachment(this.id(), file, this.requestId) : this.api.queue(this.id(), {
      requestId: this.requestId, kind, text: template ? null : this.fields.text.value.trim(),
      templateName: template?.name ?? null, language: template?.language ?? null,
      ...(template?.templateVersion ? {templateVersion: template.templateVersion} : {}),
      parameters: template ? this.templateDraft.parameterValues() : {}
    });
    enqueue.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: result => {
        this.submitting.set(false);
        this.busy.set(false);
        this.ambiguous.set(result.state === 'UNCERTAIN' || !!result.reviewRequired);
        this.notice.set('Reply ' + result.state.toLowerCase() + '. Reference ' + result.correlationId + '. ' + (result.failureReason || ''));
        this.fields.text.setValue('');
        this.fields.choice.setValue('');
        this.attachment.set(null);
        this.reload.emit();
      },
      error: e => {
        this.submitting.set(false);
        // A lost HTTP response can mean the intent was already committed. Never retry on a timer or on refresh.
        if (e.status === 0 || e.status >= 500 || e.status === 408) this.ambiguous.set(true);
        this.fail(e);
      }
    });
  }

  discard() {
    this.attachment.set(null);
    this.fields.text.setValue('');
    this.fields.choice.setValue('');
    this.ambiguous.set(false);
    this.error.set('');
    this.notice.set('');
    this.reload.emit();
  }

  record() {
    const evidence = this.evidence()?.value();
    const rules = this.eligibility();
    if (this.busy() || !evidence || !rules?.canRecordConsent ||
      (rules.optedOut && !rules.canReconsent && evidence.preference === 'OPT_IN')) return;
    this.busy.set(true);
    this.error.set('');
    this.notice.set('');
    this.api.preference(this.id(), evidence).pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: () => {
        this.evidence()?.form.reset();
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
