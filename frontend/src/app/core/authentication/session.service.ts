import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { computed, inject, Injectable, signal } from '@angular/core';
import { Router } from '@angular/router';
import { firstValueFrom, Subject } from 'rxjs';

export interface BillingSummary {
  features: Record<string,number>;
  status: string;
  held: boolean;
  trialEnd?: string;
  graceEnd?: string;
  plan: string;
}
export interface Membership {
  billing?: BillingSummary;
  workspaceId: string;
  workspaceName: string;
  timezone?: string;
  lifecycle?: string;
  owner?: boolean;
  step?: number;
  gettingStarted?: boolean;
  dateFormat?: string;
  timeFormat?: string;
  commissionsEnabled?: boolean;
  showOwnCommission?: boolean;
  role: string;
  status: string;
  permissions: string[];
  managedTeamCount: number;
}
export interface Identity {
  platform?: {entitled: boolean; unlocked: boolean};
  user: { id: string; displayName: string; email: string };
  activeWorkspaceId: string;
  memberships: Membership[];
}

@Injectable({providedIn: 'root'})
export class SessionService {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly identity = signal<Identity | null>(null);
  private readonly reset = new Subject<void>();
  readonly invalidate = this.reset.asObservable();
  readonly me = this.identity.asReadonly();
  readonly memberships = computed(() => this.me()?.memberships.filter(m => m.status === 'ACTIVE') ?? []);
  readonly membership = computed(() => this.memberships().find(m => m.workspaceId === this.me()?.activeWorkspaceId));
  readonly workspaceId = computed(() => this.membership()?.workspaceId ?? '');
  readonly admin = computed(() => this.membership()?.role === 'WORKSPACE_ADMIN');
  readonly busy = signal(false);
  readonly message = signal('');
  readonly billingRestriction=signal<{key:string;message:string}|null>(null);
  private revision = 0;

  can(permission: string): boolean {
    const m=this.membership();
    return !!m && (!m.lifecycle || m.lifecycle==='ACTIVE') && m.permissions.includes(permission);
  }

  updateCommissionVisibility(enabled:boolean, own:boolean) {
    const current=this.workspaceId();
    this.identity.update(me=>me&&({...me,memberships:me.memberships.map(m=>m.workspaceId===current
      ? {...m,commissionsEnabled:enabled,showOwnCommission:own}:m)}));
  }

  updateBilling(id:string,billing:BillingSummary) {
    if(this.workspaceId()!==id)return;
    this.identity.update(me=>me && {...me,memberships:me.memberships.map(m=>m.workspaceId===id?{...m,billing}:m)});
  }

  updateWorkspace(workspaceName: string, timezone: string) {
    const current = this.workspaceId();
    this.identity.update(me => me && {...me, memberships: me.memberships.map(m =>
      m.workspaceId === current ? {...m, workspaceName, timezone} : m)});
  }

  async restore(optional = false) {
    const request = ++this.revision;
    try {
      const identity = await firstValueFrom(this.http.get<Identity | null>(optional ? '/api/auth/me?optional=true' : '/api/auth/me'));
      if (request === this.revision) {
        this.identity.set(identity);
        this.message.set('');
      }
    } catch (error) {
      if (request !== this.revision) return;
      this.clear();
      if (!(error instanceof HttpErrorResponse && error.status === 401)) {
        this.message.set('Unable to check your session. Check your connection and try again.');
      }
    }
  }

  async signIn(email: string, password: string, target: string) {
    await this.perform(async () => {
      const result = await this.post('/api/auth/login', {email: email.trim(), password}) as {pending?:boolean} | null;
      if (result?.pending) {
        await this.router.navigateByUrl('/resend', {replaceUrl:true});
        return;
      }
      await this.restore();
      if (target === '/' && this.memberships().length === 1 && !this.me()?.platform?.entitled) {
        await this.post('/api/auth/workspace', {workspaceId:this.memberships()[0].workspaceId});
        await this.restore();
      }
      if (this.me()) await this.router.navigateByUrl(target, {replaceUrl: true});
    }, 'Check your email and password and try again.');
  }

  async accept(token: string) {
    await this.perform(async () => {
      await this.post('/api/invitations/accept', {token: token.trim()});
      await this.restore();
      if (this.me()) this.message.set('Invitation accepted. Choose your workspace.');
    });
  }

  async choose(workspaceId: string, target = '/') {
    if (!this.memberships().some(m => m.workspaceId === workspaceId)) return;
    await this.perform(async () => {
      // Leave the scoped router outlet first. This also runs the mapping editor's dirty guard.
      if (!await this.leaveWorkspace()) return;
      this.billingRestriction.set(null);
      this.reset.next();
      await this.post('/api/auth/workspace', {workspaceId});
      await this.restore();
      if (this.workspaceId() === workspaceId) await this.router.navigateByUrl(target, {replaceUrl: true});
      else if (!this.me()) await this.router.navigateByUrl('/login');
      else this.message.set('This workspace is no longer available.');
    });
  }

  async logout() {
    await this.perform(async () => {
      if (!await this.leaveWorkspace()) return;
      await this.post('/api/auth/logout', {});
      this.clear();
      await this.router.navigateByUrl('/login', {replaceUrl: true});
    });
  }

  async unavailable() {
    this.billingRestriction.set(null);
    this.reset.next();
    await this.restore();
    await this.router.navigateByUrl(this.me() ? '/status' : '/login');
  }

  expire() {
    if (!this.me()) return;
    this.clear();
    this.message.set('Your session expired. Sign in to continue.');
    void this.router.navigateByUrl('/login', {replaceUrl: true});
  }

  private leaveWorkspace() {
    return this.router.url.split('?')[0] === '/workspaces'
      ? Promise.resolve(true)
      : this.router.navigateByUrl('/workspaces');
  }

  private clear() {
    this.revision++;
    this.billingRestriction.set(null);
    this.reset.next();
    this.identity.set(null);
  }

  private post(path: string, body: object) {
    return firstValueFrom(this.http.post<unknown>(path, body));
  }

  private async perform(action: () => Promise<void>, loginError?: string) {
    if (this.busy()) return;
    this.busy.set(true);
    this.message.set('');
    try {
      await action();
    } catch (err) {
      if (err instanceof HttpErrorResponse && err.status === 401 && !loginError) {
        this.expire();
      } else {
        this.message.set(err instanceof HttpErrorResponse && err.status === 401 ? loginError! :
          err instanceof HttpErrorResponse && err.error?.error?.message || 'Request failed. Check your connection and try again.');
      }
    } finally {
      this.busy.set(false);
    }
  }
}
