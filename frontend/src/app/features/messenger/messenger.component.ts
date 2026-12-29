import { WorkspaceDatePipe } from '../../shared/utilities/workspace-date.pipe';
import { Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { errorMessage } from '../../core/workspace/workspace-api';
import { AvatarComponent, label, StatusBadgeComponent } from '../../shared/components/ui';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { MessengerApi, MessengerPage } from './messenger-api.service';

// The callback query parameter is a display hint only. Page discovery and
// readiness always come from the signed-in administrator's server session.
function authorizationError(status: string | null) {
  switch (status) {
    case null: case 'success': return '';
    case 'cancelled': return 'Facebook authorisation was cancelled. Start again when you are ready.';
    case 'invalid': return 'The authorisation request expired or could not be verified. Start again from this workspace.';
    case 'permission': return 'Facebook did not grant the required permissions. Check your Page access and authorise again.';
    default: return 'Facebook authorisation failed. Check the app configuration and try again.';
  }
}

@Component({
  selector: 'app-messenger',
  imports: [AvatarComponent, WorkspaceDatePipe, ReactiveFormsModule, RouterLink, StatusBadgeComponent, WorkDialogComponent],
  templateUrl: './messenger.component.html',
  styleUrls: ['../whatsapp/integrations.scss', './messenger.component.scss']
})
export class MessengerComponent {
  private readonly api = inject(MessengerApi);
  private readonly destroy = inject(DestroyRef);
  private readonly authorization = inject(ActivatedRoute).snapshot.queryParamMap.get('authorization');
  readonly session = inject(SessionService);
  readonly errorMessage = errorMessage;
  readonly label = label;
  readonly pages = rxResource({stream: () => this.api.pages()});
  readonly choosing = signal(this.authorization === 'success');
  readonly available = rxResource({
    params: () => this.choosing() ? true : undefined,
    stream: () => this.api.available()
  });
  readonly existing = computed(() => new Map(this.pages.value()?.map(page => [page.pageId, page.environment])));
  readonly selected = signal<string[]>([]);
  readonly environment = new FormControl('', {nonNullable: true});
  readonly disconnecting = signal<MessengerPage | null>(null);
  readonly busy = signal('');
  readonly notice = signal('');
  readonly error = signal(authorizationError(this.authorization));

  state(page: MessengerPage) {
    if (page.verificationState !== 'VERIFIED') return page.verificationState;
    if (!page.enabled) return 'DISCONNECTED';
    return page.webhookSubscribed && (page.testReady || page.productionReady) ? 'VERIFIED' : 'CONFIGURATION_INCOMPLETE';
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
          this.error.set('Invalid Facebook authorisation address. Ask your operator to check the Meta app configuration.');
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
    if (this.busy() || !environment || !ids.length || ids.length > 50 || this.available.error() ||
        !ids.every(id => this.available.value()?.some(page => page.pageId === id))) return;
    this.start('Checking access and subscribing Pages…');
    this.api.connect(ids, environment).pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: results => {
        this.choosing.set(false);
        this.selected.set([]);
        this.finish(results);
      },
      error: e => {
        this.fail(e);
        this.pages.reload();
      }
    });
  }

  change(page: MessengerPage, action: 'verify' | 'disconnect') {
    if (this.busy() || (action === 'disconnect' && this.disconnecting()?.id !== page.id)) return;
    this.start(action === 'verify' ? 'Checking Page access and subscriptions…' : 'Disconnecting Messenger…');
    this.api.change(page.id, action).pipe(takeUntilDestroyed(this.destroy)).subscribe({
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

  private finish(results: MessengerPage[]) {
    this.busy.set('');
    this.pages.reload();
    this.notice.set(results.map(page => page.name + ' · ' + label(this.state(page))).join(' • '));
  }

  private fail(error: unknown) {
    this.busy.set('');
    this.error.set(errorMessage(error));
  }
}
