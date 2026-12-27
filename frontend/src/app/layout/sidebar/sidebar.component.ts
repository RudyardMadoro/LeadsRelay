import { Component, computed, inject, input, output, signal } from '@angular/core';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { SessionService } from '../../core/authentication/session.service';
import { navigation } from '../../core/permissions/navigation';
import { RemindersService } from '../../features/reminders/reminders.service';
import { InboxUnread } from '../../features/inbox/inbox-unread.service';
import { BrandComponent } from '../../shared/components/ui';

@Component({
  selector: 'app-sidebar',
  imports: [BrandComponent, RouterLink, RouterLinkActive],
  templateUrl: './sidebar.component.html',
  styleUrl: './sidebar.component.scss'
})
export class SidebarComponent {
  private readonly session = inject(SessionService);
  readonly reminders = inject(RemindersService);
  readonly inbox = inject(InboxUnread);
  readonly groups = computed(() => navigation(this.session.membership()));
  readonly folded = signal<string[]>([]);
  readonly compact = input(false);
  readonly mobile = input(false);
  readonly closeMenu = output<void>();

  toggle(group: string) {
    this.folded.update(current => current.includes(group) ? current.filter(item => item !== group) : [...current, group]);
  }
}
