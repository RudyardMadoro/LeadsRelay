import { ApplicationConfig, inject, provideAppInitializer } from '@angular/core';
import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { provideRouter, withInMemoryScrolling } from '@angular/router';
import { routes } from './app.routes';
import { SessionService } from './core/authentication/session.service';
import { sessionInterceptor } from './core/interceptors/session.interceptor';
import { DisplayService } from './core/services/display.service';

export const appConfig: ApplicationConfig = {
  providers: [
    provideHttpClient(withInterceptors([sessionInterceptor])),
    provideRouter(routes, withInMemoryScrolling({scrollPositionRestoration:'enabled', anchorScrolling:'enabled'})),
    provideAppInitializer(() => {
      inject(DisplayService);
      return inject(SessionService).restore(true);
    })
  ]
};
