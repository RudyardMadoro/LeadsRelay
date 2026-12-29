import { WorkspaceDatePipe } from '../../../shared/utilities/workspace-date.pipe';
import { Component, computed, DestroyRef, inject, input, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule, Validators } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { interval } from 'rxjs';
import { errorMessage } from '../../../core/workspace/workspace-api';
import { AvatarComponent } from '../../../shared/components/ui';
import { WorkDialogComponent } from '../../../shared/components/work-dialog.component';
import { requestId } from '../../../shared/utilities/request-id';
import { ReplyRequest } from '../inbox.models';
import { InstagramThreadsComponent } from '../instagram-threads.component';
import { ConsentFormComponent } from './consent-form.component';
import { RecipientSearchComponent } from './recipient-search.component';
import { countryOptions, RecipientTarget, Resolution, StartConversationApi } from './start-conversation-api.service';
import { TemplateComposerComponent, TemplateDraft } from './template-composer.component';

@Component({
  selector: 'app-start-conversation-dialog',
  imports: [WorkspaceDatePipe, RouterLink, ReactiveFormsModule, AvatarComponent, WorkDialogComponent, ConsentFormComponent,
    RecipientSearchComponent, TemplateComposerComponent, InstagramThreadsComponent],
  templateUrl: './start-conversation-dialog.component.html',
  styleUrl: './start-conversation-dialog.component.scss'
})
export class StartConversationDialogComponent implements OnInit {
  private readonly api = inject(StartConversationApi);
  private readonly destroy = inject(DestroyRef);
  private readonly now = signal(Date.now());
  private target: RecipientTarget = {};
  private lastAttempt?: {payload: string; key: string};
  readonly leadId = input<string | null>(null);
  readonly contactId = input<string | null>(null);
  readonly closed = output<void>();
  readonly openConversation = output<string>();
  readonly phoneChanged = output<{contactId: string; phone: string}>();
  readonly preferenceChanged = output<void>();
  readonly state = signal<Resolution | null>(null);
  readonly choosing = signal(true);
  readonly loading = signal(false);
  readonly saving = signal<'phone' | 'consent' | 'send' | 'link' | null>(null);
  readonly linked = output<void>();
  readonly linkReason = new FormControl('', {nonNullable: true});
  readonly editor = signal<'phone' | 'consent' | null>(null);
  readonly error = signal('');
  readonly notice = signal('');
  readonly uncertain = signal(false);
  readonly retryVerified = signal(false);
  readonly kind = signal<ReplyRequest['kind']>('TEMPLATE');
  readonly phone = new FormControl('', {nonNullable: true});
  readonly text = new FormControl('', {nonNullable: true, validators: Validators.maxLength(4096)});
  readonly template = new TemplateDraft(() => this.state()?.eligibility?.templates || [], () => this.state()?.fields || {});
  readonly countries = computed(() => countryOptions(this.state()?.countries || []));
  readonly connection = computed(() => this.state()?.connections.find(c => c.id === this.state()?.connectionId));
  readonly remaining = computed(() => {
    const expires = this.state()?.eligibility?.windowExpiresAt;
    if (!expires) return '';
    const minutes = Math.ceil((Date.parse(expires) - this.now()) / 60000);
    return minutes > 0 ? Math.floor(minutes / 60) + 'h ' + minutes % 60 + 'm left' : 'Refresh the window status';
  });

  ngOnInit() {
    interval(60000).pipe(takeUntilDestroyed(this.destroy)).subscribe(() => {
      const rules = this.state()?.eligibility;
      const expires = Date.parse(rules?.windowExpiresAt || '');
      const previous = this.now();
      this.now.set(Date.now());
      if (rules?.windowOpen && previous < expires && this.now() >= expires && !this.editor()) this.resolve(this.target, true);
    });
    const leadId = this.leadId();
    if (leadId) this.select({leadId, contactId: this.contactId() || undefined});
  }

  select({leadId, contactId}: RecipientTarget) {
    this.choosing.set(false);
    this.resolve({leadId, contactId});
  }

  changeRecipient() {
    this.state.set(null);
    this.choosing.set(true);
    this.notice.set('');
    this.error.set('');
    this.editor.set(null);
  }

  refresh() {
    this.resolve(this.target, true, true);
  }

  reloadRecipient() {
    const {leadId, contactId} = this.target;
    this.select({leadId, contactId});
  }

  change(patch: RecipientTarget) {
    this.resolve({...this.target, ...patch});
  }

  private resolve(target: RecipientTarget, retainDraft = false, refreshTemplates = false) {
    if (this.loading() || this.saving()) return;
    this.target = target;
    this.linkReason.reset();
    this.retryVerified.set(false);
    this.loading.set(true);
    this.editor.set(null);
    this.error.set('');
    if (!retainDraft) {
      this.notice.set('');
      this.text.reset();
      this.template.choice.reset();
      this.lastAttempt = undefined;
    }
    this.api.resolve(target, refreshTemplates).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: result => {
        this.state.set(result);
        const {leadId, contactId, phone} = result.recipient;
        this.target = {leadId, contactId, phone, connectionId: result.connectionId, countryCode: result.countryCode};
        this.retryVerified.set(this.uncertain() && !result.conversationId && !result.conflict);
        const rules = result.eligibility;
        if (!rules?.freeFormAllowed) this.kind.set('TEMPLATE');
        else if (!retainDraft || !rules.templateAllowed) this.kind.set('FREE_FORM');
        if (this.template.selectedTemplate()) this.template.syncParameters(true);
        this.now.set(Date.now());
        this.loading.set(false);
      },
      error: error => {
        this.loading.set(false);
        this.state.set(null);
        this.error.set(errorMessage(error));
      }
    });
  }

  edit(editor: 'phone' | 'consent' | null) {
    this.notice.set('');
    this.error.set('');
    if (editor === 'phone') this.phone.setValue(this.state()?.phones[0] || '');
    this.editor.set(editor);
  }

  savePhone(phone: string, countryCode: string) {
    const r = this.state();
    if (!r?.canEdit || this.saving() || !phone.trim()) return;
    this.saving.set('phone');
    this.error.set('');
    const contactId = r.recipient.contactId;
    this.api.editPhone(contactId, phone.trim(), countryCode || undefined).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: result => {
        this.saving.set(null);
        this.phoneChanged.emit({contactId, phone: result.phone});
        this.change({phone: result.phone, countryCode: countryCode || undefined});
        this.notice.set('Phone number updated. Check the recipient and consent before sending.');
      },
      error: e => this.failed(e)
    });
  }

  link(reason: string) {
    const r = this.state();
    if (!r?.canLink || !r.conversationId || !r.recipient.leadId || !reason.trim() || this.saving() || this.uncertain()) return;
    this.saving.set('link');
    this.error.set('');
    this.api.link(r.conversationId, r.recipient.leadId, reason.trim(), r.currentLeadId)
      .pipe(takeUntilDestroyed(this.destroy)).subscribe({
        next: () => {
          this.saving.set(null);
          this.linked.emit();
          this.notice.set('Conversation linked. Review the message before sending.');
          this.resolve(this.target, true);
        },
        error: e => this.failed(e)
      });
  }

  saveConsent(form: ConsentFormComponent) {
    const r = this.state();
    if (!r?.canEdit || !r.normalizedPhone || this.saving()) return;
    const record = form.value();
    if (!record) {
      this.error.set(record === null ? 'Choose the customer’s decision.' : '');
      return;
    }
    this.saving.set('consent');
    this.error.set('');
    const {contactId, leadId, phone} = r.recipient;
    this.api.consent(contactId, {...record, leadId, phone, countryCode: r.countryCode, normalizedPhone: r.normalizedPhone})
      .pipe(takeUntilDestroyed(this.destroy)).subscribe({
        next: () => {
          this.saving.set(null);
          this.preferenceChanged.emit();
          this.notice.set('Messaging preference recorded.');
          this.resolve(this.target, true);
        },
        error: e => this.failed(e)
      });
  }

  canSend() {
    const r = this.state();
    if (!r?.normalizedPhone || r.phoneError || r.conflict || r.consent === 'OPT_OUT' || !this.connection()?.eligible ||
        this.saving() || this.loading() || (this.uncertain() && !this.retryVerified()) || this.editor()) return false;
    const rules = r.eligibility;
    if (!rules || rules.optedOut || rules.dispatchPaused) return false;
    if (this.kind() === 'FREE_FORM') return rules.freeFormAllowed && this.text.valid && !!this.text.value.trim();
    return rules.templateAllowed && rules.consentRecorded && this.template.canSend();
  }

  send() {
    const r = this.state();
    if (!this.canSend() || !r?.normalizedPhone || !r.connectionId) return;
    const target = {...this.target, contactId: r.recipient.contactId, connectionId: r.connectionId,
      normalizedPhone: r.normalizedPhone, conversationId: r.conversationId};
    const kind = this.kind();
    const template = kind === 'TEMPLATE' ? this.template.selectedTemplate() : null;
    const draft = {kind, text: template ? null : this.text.value.trim(), templateName: template?.name ?? null,
      language: template?.language ?? null, parameters: template ? this.template.parameterValues() : {},
      ...(template?.templateVersion && {templateVersion: template.templateVersion})};
    const payload = JSON.stringify({target, draft});
    if (this.uncertain() && payload !== this.lastAttempt?.payload) {
      this.error.set('The approved message or recipient changed. Check with an operator before sending again.');
      return;
    }
    if (this.lastAttempt?.payload !== payload) this.lastAttempt = {payload, key: requestId()};
    this.retryVerified.set(false);
    this.saving.set('send');
    this.notice.set('');
    this.error.set('');
    this.api.initiate(target, {...draft, requestId: this.lastAttempt.key}).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: result => this.openConversation.emit(result.conversationId),
      error: e => {
        // A lost response may hide a committed send. Refresh only reads the thread identity.
        this.uncertain.set(e.status === 0 || e.status === 408 || e.status >= 500);
        this.failed(e);
      }
    });
  }

  private failed(e: unknown) {
    this.saving.set(null);
    this.error.set(this.uncertain() ? '' : errorMessage(e));
  }
}
