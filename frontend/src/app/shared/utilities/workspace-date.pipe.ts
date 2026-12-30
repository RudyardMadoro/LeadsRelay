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
    const current = this.session.membership?.();
    const timeZone = current?.timezone;
    const locale = current?.dateFormat==='YYYY-MM-DD' ? 'sv-SE' : current?.dateFormat==='DD/MM/YYYY' ? 'en-GB' : current?.dateFormat==='MM/DD/YYYY' ? 'en-US' : this.locale;
    const key = timeZone + '/' + format + locale + current?.timeFormat;
    if (!this.cache.has(key)) {
      const options = {...(formats[format] ?? formats['medium'])};
      if(current?.timeFormat && (options.hour || options.timeStyle)) options.hour12=current.timeFormat==='12h';
      try {
        this.cache.set(key, new Intl.DateTimeFormat(locale, {...options, timeZone}));
      } catch {
        // Older browsers can lack newer IANA identifiers. Keep instants readable.
        this.cache.set(key, new Intl.DateTimeFormat(locale, {...options, timeZone: 'UTC'}));
      }
    }
    return this.cache.get(key)!.format(date);
  }
}
