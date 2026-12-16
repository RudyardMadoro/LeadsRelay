import { Component, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute } from '@angular/router';
import { map } from 'rxjs';
import { ThreadComponent } from './thread.component';

// A parameter change reuses the routed component. Key its contents so each conversation
// owns its draft, read cursor and HTTP subscriptions, including during browser navigation.
@Component({
  selector: 'app-thread-route',
  imports: [ThreadComponent],
  template: '@for (thread of selection(); track thread.id) { <app-thread [id]="thread.id" /> }',
  styles: ':host { display: grid; min-width: 0; min-height: 0; }'
})
export class ThreadRouteComponent {
  readonly selection = toSignal(inject(ActivatedRoute).paramMap.pipe(
    map(params => params.getAll('id').map(id => ({id})))
  ));
}
