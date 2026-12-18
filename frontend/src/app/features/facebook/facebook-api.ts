import {HttpClient, HttpErrorResponse} from '@angular/common/http';
import {ChangeDetectorRef, Directive, Input, OnDestroy, inject} from '@angular/core';
import {Subscription} from 'rxjs';

export interface NamedId { id: string; name: string }
export interface PageResult<T> { items: T[]; page: number; size: number; total: number }
export interface FacebookPage extends NamedId {
  pageId: string; environment: string; enabled: boolean; verificationState: string;
  webhookSubscribed: boolean; permissions: string[]; testReady: boolean; productionReady: boolean;
  apiVersion: string; verifiedAt?: string; lastSuccessAt?: string; latestError?: string; lastFailureAt?: string; lastFailureReason?: string;
}
export interface FormQuestion { key: string; label: string; type: string; required: boolean; options: string[] }
export interface InstantForm extends NamedId {
  pageConnectionId: string; externalFormId: string; questions: FormQuestion[]; enabled: boolean;
  providerStatus: string; available: boolean; submissionCount: number; failedCount: number;
  lastSubmissionAt?: string; mappingStatus: string;
}
export interface FacebookFilters { pages: NamedId[]; forms: (NamedId & {pageId: string})[] }
export interface Submission {
  id: string; externalLeadId: string; pageId: string; pageName?: string; formId?: string;
  formName?: string; campaignId?: string; campaignName?: string; submittedAt?: string; receivedAt: string;
  processedAt?: string; status: string; failureCategory?: string; failureReason?: string;
  attemptCount: number; retrievalAttempts: number; lastAttemptAt?: string; nextAttemptAt?: string;
  version: number; leadId?: string; contactId?: string; customerName?: string; maskedEmail?: string;
  maskedPhone?: string; correlationId: string;
}
export interface SubmissionDetail extends Submission {
  retrievedAt?:string;
  providerErrorReference?: string; disclaimerResponses?: {key:string;checked:boolean}[];
  pageConnectionId?: string; instantFormId?: string; mappedLabels?: Record<string,string>; questionLabels?: Record<string,string>;
  answers?: Record<string, string[]>; mappedValues?: Record<string, unknown>; attribution?: Record<string, unknown>;
  errors?: string[]; mappingVersionId?: string;
  contactMatches?: {id: string; displayName: string; matchReasons: string[]}[];
  leadMatches?: {id: string; title: string; contactId?: string}[];
  history?: {action: string; status: string; occurredAt: string; reason?: string; actorLabel?: string}[];
}
export function displayLabel(value: string | undefined) {
  return value?.replaceAll('_', ' ').replace(/([a-z])([A-Z])/g, '$1 $2').toLowerCase().replace(/^./, c => c.toUpperCase()) || 'Unknown';
}
export function displayValue(value: unknown): string {
  if (Array.isArray(value)) return value.map(displayValue).join(' · ');
  if (value !== null && typeof value === 'object') return Object.entries(value).map(([k, v]) => displayLabel(k) + ' — ' + displayValue(v)).join(', ');
  return value == null || value === '' ? 'Unknown' : String(value);
}

function facebookErrorMessage(err: HttpErrorResponse, path: string): string {
  if (err.status === 409) return 'This record changed. Refresh and check its current state before trying again.';
  if (err.status === 403) return 'Your workspace permissions do not allow this action.';
  if (err.error?.error?.message) return err.error.error.message;
  if (err.status === 404 && path === 'facebook/summary') {
    return 'The Facebook Lead Ads overview is unavailable. Ask your administrator to check the server version.';
  }
  return 'The request failed. Refresh the view and try again.';
}

/** Each view owns its requests. Changing workspace or selection invalidates outstanding reads. */
@Directive()
export abstract class FacebookView implements OnDestroy {
  @Input({required: true}) workspace = '';
  private http = inject(HttpClient);
  private change = inject(ChangeDetectorRef);
  private requests = new Map<string, Subscription>();
  error = '';
  notice = '';
  label = displayLabel;
  value = displayValue;
  get busy() { return this.requests.size > 0; }
  pending(key: string) { return this.requests.has(key); }
  clearRequests() {
    for (const request of this.requests.values()) request.unsubscribe();
    this.requests.clear();
    this.notice = this.error = '';
  }
  ngOnDestroy() { this.clearRequests(); }
  protected request<T>(key: string, method: 'GET'|'POST'|'PUT', path: string, body: unknown, accept: (result: T) => void) {
    if (!this.workspace) return;
    if (this.requests.has(key) && method !== 'GET') return;
    this.requests.get(key)?.unsubscribe();
    this.error = '';
    const group = new Subscription();
    this.requests.set(key, group);
    group.add(this.http.request<T>(method, '/api/workspaces/' + encodeURIComponent(this.workspace) + '/' + path,
      {body, withCredentials: true}).subscribe({
      next: result => {
        this.requests.delete(key);
        accept(result);
        this.change.markForCheck();
      },
      error: (err: HttpErrorResponse) => {
        this.requests.delete(key);
        this.error = facebookErrorMessage(err, path);
        this.change.markForCheck();
      }
    }));
  }
}
