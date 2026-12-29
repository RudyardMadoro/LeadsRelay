import { inject, LOCALE_ID, Pipe, PipeTransform } from '@angular/core';
import { SessionService } from '../../core/authentication/session.service';

const formats: Record<string, Intl.DateTimeFormatOptions> = {
  medium: {dateStyle: 'medium', timeStyle: 'medium'},
  short: {dateStyle: 'short', timeStyle: 'short'},
  mediumDate: {dateStyle: 'medium'},
  'd MMM, HH:mm': {day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'},
  'dd MMM, HH:mm': {day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'},
  'HH:mm': {hour: '2-digit', minute: '2-digit', hourCycle: 'h23'}
};

@Pipe({name: 'workspaceDate'})
export class WorkspaceDatePipe implements PipeTransform {
  private readonly session = inject(SessionService);
  private readonly locale = inject(LOCALE_ID);
  private readonly cache = new Map<string, Intl.DateTimeFormat>();

  transform(value: string | Date | number | null | undefined, format = 'medium') {
    if (value == null || value === '') return '';
    const date = new Date(value);
    if (!Number.isFinite(date.valueOf())) return '';
    const timeZone = this.session.membership?.()?.timezone;
    const key = timeZone + '/' + format;
    if (!this.cache.has(key)) {
      const options = formats[format] ?? formats['medium'];
      try {
        this.cache.set(key, new Intl.DateTimeFormat(this.locale, {...options, timeZone}));
      } catch {
        // Older browsers can lack newer IANA identifiers. Keep instants readable.
        this.cache.set(key, new Intl.DateTimeFormat(this.locale, {...options, timeZone: 'UTC'}));
      }
    }
    return this.cache.get(key)!.format(date);
  }
}
