import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, label, StatusBadgeComponent } from '../../shared/components/ui';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { AvailableAccount, InstagramAccount, InstagramApi } from './instagram-api.service';

function authorizationError(status: string | null) {
  switch (status) {
    case null: case 'success': return '';
    case 'cancelled': return 'Facebook authorisation was cancelled. You can start again.';
    case 'invalid': return 'The authorisation request expired or could not be verified. Start again from this workspace.';
    case 'permission': return 'Check your Facebook Page and Instagram messaging permissions, then authorise again.';
    default: return 'Facebook authorisation failed. Check the Meta application settings and try again.';
  }
}

@Component({
  selector: 'app-instagram',
  imports: [AvatarComponent, WorkspaceDatePipe, ReactiveFormsModule, RouterLink, StatusBadgeComponent, WorkDialogComponent],
  templateUrl: './instagram.component.html',
  styleUrls: ['../whatsapp/integrations.scss', '../messenger/messenger.component.scss']
})
export class InstagramComponent {
  private readonly api = inject(InstagramApi);
  private readonly destroy = inject(DestroyRef);
  private readonly authorization = inject(ActivatedRoute).snapshot.queryParamMap.get('authorization');
  readonly session = inject(SessionService);
  readonly errorMessage = errorMessage;
  readonly label = label;
  readonly accounts = rxResource({stream: () => this.api.accounts()});
  // A callback status only opens the chooser. Discovery requires a valid server grant.
  readonly choosing = signal(this.authorization === 'success');
  readonly available = rxResource({
    params: () => this.choosing() ? true : undefined,
    stream: () => this.api.available()
  });
  readonly existing = computed(() => new Map(this.accounts.value()?.map(account => [account.accountId, account.environment])));
  readonly selected = signal<string[]>([]);
  readonly environment = new FormControl('', {nonNullable: true});
  readonly disconnecting = signal<InstagramAccount | null>(null);
  readonly busy = signal('');
  readonly notice = signal('');
  readonly error = signal(authorizationError(this.authorization));

  handle(account: AvailableAccount) {
    return account.username ? '@' + account.username : account.name;
  }

  state(account: InstagramAccount) {
    if (account.verificationState !== 'VERIFIED') return account.verificationState;
    if (!account.enabled) return 'DISCONNECTED';
    return account.webhookSubscribed && (account.testReady || account.productionReady) ? 'CONNECTED' : 'CONFIGURATION_INCOMPLETE';
  }

  authorize() {
    if (this.busy()) return;
    this.start('Opening Facebook…');
    this.api.authorize().pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: ({url}) => {
        if (/^https:\/\/www\.facebook\.com\/(v\d+\.\d+\/)?dialog\/oauth\?/.test(url)) {
          window.location.assign(url);
        } else {
          this.busy.set('');
          this.error.set('Invalid Facebook authorisation address. Check the Meta application settings.');
        }
      },
      error: e => this.fail(e)
    });
  }

  toggle(id: string, checked: boolean) {
    this.selected.update(ids => checked ? [...new Set([...ids, id])] : ids.filter(item => item !== id));
  }

  connect() {
    const ids = this.selected();
    const environment = this.environment.value;
    if (this.busy() || !this.choosing() || !environment || !ids.length || ids.length > 50 || this.available.error() ||
        !ids.every(id => this.available.value()?.some(account => account.accountId === id))) return;
    this.start('Checking access and subscribing accounts…');
    this.api.connect(ids, environment).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: results => {
        this.choosing.set(false);
        this.selected.set([]);
        this.finish(results);
      },
      error: e => {
        this.fail(e);
        this.accounts.reload();
      }
    });
  }

  change(account: InstagramAccount, action: 'verify' | 'disconnect') {
    if (this.busy() || (action === 'disconnect' && this.disconnecting()?.id !== account.id)) return;
    this.start(action === 'verify' ? 'Checking account access and subscriptions…' : 'Disconnecting Instagram…');
    this.api.change(account.id, action).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: result => {
        this.disconnecting.set(null);
        this.finish([result]);
      },
      error: e => this.fail(e)
    });
  }

  private start(progress: string) {
    this.error.set('');
    this.notice.set('');
    this.busy.set(progress);
  }

  private finish(results: InstagramAccount[]) {
    this.busy.set('');
    this.accounts.reload();
    this.notice.set(results.map(item => this.handle(item) + ' · ' + label(this.state(item))).join(' • '));
  }

  private fail(error: unknown) {
    this.busy.set('');
    this.error.set(errorMessage(error));
  }
}
