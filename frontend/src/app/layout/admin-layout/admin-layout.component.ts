import { Component, computed, DestroyRef, ElementRef, inject, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, NavigationEnd, Router, RouterLink, RouterOutlet } from '@angular/router';
import { filter } from 'rxjs';
import { DisplayService } from '../../core/services/display.service';
import { RemindersService } from '../../features/reminders/reminders.service';
import { InboxUnread } from '../../features/inbox/inbox-unread.service';
import { SidebarComponent } from '../sidebar/sidebar.component';
import { SubscriptionStore } from '../../features/billing/subscription.store';
import { HeaderComponent } from '../header/header.component';

@Component({
  selector:'app-admin-layout',
  providers: [RemindersService, InboxUnread, SubscriptionStore],
  imports: [RouterOutlet, RouterLink, SidebarComponent, HeaderComponent],
  templateUrl:'./admin-layout.component.html',
  styleUrl:'./admin-layout.component.scss'
})
export class AdminLayoutComponent {
  readonly billing=inject(SubscriptionStore);
  private readonly route = inject(ActivatedRoute);
  private readonly display = inject(DisplayService);
  private readonly media = matchMedia('(max-width: 991px)');
  private readonly drawer = viewChild.required<ElementRef<HTMLDialogElement>>('drawer');
  readonly mobile = signal(this.media.matches);
  readonly compact = computed(() => !this.mobile() && this.display.collapsed());
  readonly crumb = signal({group:'', name:''});

  constructor() {
    const resize = () => {
      this.drawer().nativeElement.close();
      this.mobile.set(this.media.matches);
    };
    this.media.addEventListener('change', resize);
    inject(DestroyRef).onDestroy(() => this.media.removeEventListener('change', resize));
    inject(Router).events.pipe(filter(event => event instanceof NavigationEnd), takeUntilDestroyed())
      .subscribe(() => {
        const data = this.route.snapshot.firstChild?.data;
        this.crumb.set({group: data?.['group'], name: data?.['name']});
      });
  }

  toggleMenu() {
    if (this.mobile()) this.drawer().nativeElement.showModal();
    else this.display.toggleSidebar();
  }
}
