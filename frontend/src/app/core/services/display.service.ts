import { Injectable, signal } from '@angular/core';

function preference(key: string) {
  try { return localStorage.getItem('leadsrelay.' + key) === 'true'; }
  catch { return false; }
}

function persist(key: string, value: boolean) {
  try { localStorage.setItem('leadsrelay.' + key, String(value)); }
  catch { /* Storage can be disabled. Keep the session preference. */ }
}

@Injectable({providedIn: 'root'})
export class DisplayService {
  readonly dark = signal(preference('dark'));
  readonly collapsed = signal(preference('collapsed'));

  constructor() { this.applyTheme(); }

  private applyTheme() {
    document.documentElement.dataset['bsTheme'] = this.dark() ? 'dark' : 'light';
  }

  toggleTheme() {
    this.dark.update(value => !value);
    this.applyTheme();
    persist('dark', this.dark());
  }

  toggleSidebar() {
    this.collapsed.update(value => !value);
    persist('collapsed', this.collapsed());
  }
}
