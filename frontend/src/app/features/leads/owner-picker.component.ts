import { Component, inject, input, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule } from '@angular/forms';
import { catchError, EMPTY, switchMap, timer } from 'rxjs';
import { errorMessage } from '../../core/workspace/workspace-api';
import { WorkDialogComponent } from '../../shared/components/work-dialog.component';
import { AssignmentApi, Representative } from '../assignments/assignment-api.service';

@Component({
  selector:'app-owner-picker',
  imports:[ReactiveFormsModule, WorkDialogComponent],
  template:`
    <div>Primary owner (optional)</div>
    <button type="button" class="form-select" (click)="open.set(true); query.setValue('')">
      {{selected()?.displayName || 'Use workspace routing'}}
    </button>
    @if (open()) {
      <app-work-dialog heading="Select a primary owner" (dismissed)="open.set(false)">
        <label class="d-block mb-2">Search by name or email
          <input type="search" class="form-control" [formControl]="query">
        </label>
        @if (error()) { <p class="alert alert-danger" role="alert">{{error()}}</p> }
        @else if (options(); as rows) {
          <div class="table-responsive">
            <table class="table mb-2">
              <thead><tr><th>Representative</th><th>Action</th></tr></thead>
              <tbody>
                @for (rep of rows; track rep.membershipId) {
                  <tr><td>{{rep.displayName}}<small class="d-block">{{rep.email}}</small></td>
                    <td><button type="button" class="btn btn-sm btn-outline-primary"
                      (click)="selected.set(rep); open.set(false)">Choose</button></td></tr>
                } @empty { <tr><td colspan="2">No matching representatives.</td></tr> }
              </tbody>
            </table>
          </div>
        } @else { <div class="skeleton" role="status" aria-label="Loading representatives"></div> }
        <button type="button" class="btn btn-link" (click)="selected.set(null); open.set(false)">Use workspace routing</button>
      </app-work-dialog>
    }
  `
})
export class OwnerPickerComponent {
  readonly serviceId = input('');
  private readonly api = inject(AssignmentApi);
  readonly query = new FormControl('',{nonNullable:true});
  readonly selected = signal<Representative | null>(null);
  readonly open = signal(false);
  readonly options = signal<Representative[] | null>(null);
  readonly error = signal('');

  constructor() {
    this.query.valueChanges.pipe(switchMap(q => {
      this.error.set('');
      this.options.set(null);
      return timer(q ? 250 : 0).pipe(switchMap(() => this.api.eligible(null,q,this.serviceId())),catchError(e => {
        this.error.set(errorMessage(e));
        return EMPTY;
      }));
    }),takeUntilDestroyed()).subscribe(rows => this.options.set(rows));
  }
}
