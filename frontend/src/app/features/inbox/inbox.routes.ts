import { Routes } from '@angular/router';
import { InboxComponent } from './inbox.component';
import { ThreadRouteComponent } from './thread-route.component';

export const inboxRoutes: Routes = [
  {path: '', component: InboxComponent, children: [{path: ':id', component: ThreadRouteComponent}]}
];
