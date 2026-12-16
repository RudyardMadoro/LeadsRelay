export interface Assignee {
  membershipId: string;
  displayName: string;
}

export interface InternalNote {
  id: string;
  body: string;
  authorLabel: string;
  createdAt: string;
  editedAt: string | null;
  redactedAt: string | null;
  version: number;
  internal: true;
  canChange: boolean;
}

export interface TaskInput {
  title: string;
  taskType: string;
  priority: 'LOW' | 'NORMAL' | 'HIGH' | 'URGENT';
  dueLocal: string;
  assigneeMembershipId: string;
}

export interface WorkTask extends Omit<TaskInput, 'dueLocal'> {
  id: string;
  leadId: string;
  dueAt: string;
  assigneeLabel: string;
  status: 'OPEN' | 'COMPLETED' | 'CANCELLED';
  needsReassignment: boolean;
  completedAt: string | null;
  completedByLabel: string;
  cancelledAt: string | null;
  version: number;
  overdue: boolean;
  workspaceTimezone: string;
}

export function dueLabel(task: WorkTask) {
  return new Intl.DateTimeFormat('en-GB', {
    timeZone: task.workspaceTimezone, dateStyle: 'medium', timeStyle: 'short'
  }).format(new Date(task.dueAt));
}

// A datetime-local value is a wall-clock time. The server interprets it in the workspace zone.
export function workspaceDateTime(instant: Date, timeZone: string) {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone, year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23'
  }).formatToParts(instant);
  const part = (type: string) => parts.find(p => p.type === type)?.value;
  return `${part('year')}-${part('month')}-${part('day')}T${part('hour')}:${part('minute')}:${part('second')}`;
}

export function isFollowUp(task: WorkTask) {
  return /^follow[\s_-]*up$/i.test(task.taskType.trim());
}

export function matchesState(task: WorkTask, state: string, now: Date) {
  switch (state) {
    case 'today':
      return task.status === 'OPEN' &&
        workspaceDateTime(new Date(task.dueAt), task.workspaceTimezone).slice(0, 10) ===
        workspaceDateTime(now, task.workspaceTimezone).slice(0, 10);
    case 'overdue': return task.overdue;
    case 'upcoming': return task.status === 'OPEN' && !task.overdue;
    case 'all': return true;
    default: return task.status === state.toUpperCase();
  }
}
