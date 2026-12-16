import { computed, inject, Injectable, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, Validators } from '@angular/forms';
import { Subject, takeUntil } from 'rxjs';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { requestId } from '../../shared/utilities/request-id';
import { WorkApi } from './work-api.service';
import { InternalNote } from './work.models';

export const noteLimit = 10000;

export function noteControl() {
  return new FormControl('', {
    nonNullable: true, validators: [Validators.required, Validators.pattern(/\S/), Validators.maxLength(noteLimit)]
  });
}

export class NoteDraft {
  readonly body = noteControl();
  readonly saving = signal(false);
  readonly error = signal('');
  readonly created = new Subject<InternalNote>();
  requestId = '';

  constructor(readonly workspaceId: string, readonly leadId: string) {}
}

@Injectable({providedIn: 'root'})
export class NoteDrafts {
  private readonly session = inject(SessionService);
  private readonly api = inject(WorkApi);
  private readonly drafts = new Map<string, NoteDraft>();
  readonly canWrite = computed(() => this.session.can('VIEW_SALES_DATA') &&
    ['WORKSPACE_ADMIN', 'SALES_MANAGER', 'SALES_REPRESENTATIVE'].includes(this.session.membership()?.role ?? ''));

  constructor() {
    this.session.invalidate.pipe(takeUntilDestroyed()).subscribe(() => {
      for (const draft of this.drafts.values()) draft.body.reset();
      this.drafts.clear();
    });
  }

  // A routed thread is destroyed on selection changes. Retain only non-empty inbox drafts.
  open(leadId: string, conversationId?: string) {
    const workspace = this.session.workspaceId();
    const key = JSON.stringify([workspace, conversationId, leadId]);
    const existing = this.drafts.get(key);
    if (existing) return existing;
    const draft = new NoteDraft(workspace, leadId);
    draft.body.valueChanges.subscribe(text => {
      draft.requestId = '';
      draft.error.set('');
      if (!conversationId) return;
      if (text) this.drafts.set(key, draft);
      else this.drafts.delete(key);
    });
    return draft;
  }

  // The write belongs to this draft, even if its panel closes before the response.
  post(draft: NoteDraft) {
    if (!this.canWrite() || draft.workspaceId !== this.session.workspaceId() ||
        draft.saving() || draft.body.invalid) return;
    draft.saving.set(true);
    draft.error.set('');
    draft.requestId ||= requestId();
    this.api.saveNote(draft.leadId, draft.body.value.trim(), {requestId: draft.requestId})
      .pipe(takeUntil(this.session.invalidate)).subscribe({
        next: note => {
          draft.body.reset();
          draft.saving.set(false);
          draft.created.next(note);
        },
        error: err => {
          draft.saving.set(false);
          draft.error.set(err.status === 0 ? 'Connection lost. Check your connection and try saving again.' :
            errorMessage(err));
        }
      });
  }
}
