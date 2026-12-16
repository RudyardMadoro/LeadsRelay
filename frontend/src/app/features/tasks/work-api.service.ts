import { inject, Injectable } from '@angular/core';
import { WorkspaceApi } from '../../core/workspace/workspace-api';
import { Assignee, InternalNote, TaskInput, WorkTask } from './work.models';

@Injectable({ providedIn: 'root' })
export class WorkApi {
  private readonly api = inject(WorkspaceApi);

  mine() {
    return this.api.get<WorkTask[]>('tasks/mine');
  }

  tasks(leadId: string) {
    return this.api.get<WorkTask[]>(`leads/${encodeURIComponent(leadId)}/tasks`);
  }

  assignees(leadId: string) {
    return this.api.get<Assignee[]>(`leads/${encodeURIComponent(leadId)}/task-assignees`);
  }

  save(leadId: string, input: TaskInput, existing?: WorkTask) {
    const path = `leads/${encodeURIComponent(leadId)}/tasks`;
    return existing
      ? this.api.put<WorkTask>(`${path}/${existing.id}`, {...input, version: existing.version})
      : this.api.post<WorkTask>(path, input);
  }

  finish(task: WorkTask, action: 'complete' | 'cancel') {
    return this.api.post<WorkTask>(`leads/${task.leadId}/tasks/${task.id}/${action}`, {version: task.version});
  }

  notes(leadId: string) {
    return this.api.get<InternalNote[]>(`leads/${encodeURIComponent(leadId)}/notes`);
  }

  saveNote(leadId: string, body: string, options: {existing: InternalNote} | {requestId: string}) {
    const path = `leads/${encodeURIComponent(leadId)}/notes`;
    if ('existing' in options) {
      const {id, version} = options.existing;
      return this.api.put<InternalNote>(`${path}/${id}?version=${version}`, {body});
    }
    return this.api.post<InternalNote>(path, {body}, {'Idempotency-Key': options.requestId});
  }

  redact(leadId: string, note: InternalNote) {
    return this.api.delete<InternalNote>(`leads/${encodeURIComponent(leadId)}/notes/${note.id}?version=${note.version}`);
  }
}
