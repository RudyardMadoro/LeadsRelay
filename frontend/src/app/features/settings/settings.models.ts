export interface Option { id: string; name: string; detail?: string }
export interface SettingsMember extends Option {
  role: string;
  status: string;
  paused: boolean;
  until: string | null;
  reason: string | null;
  version: number;
  canManage: boolean;
}

export interface Policy {
  id: string;
  kind: 'UNASSIGNED' | 'FIRST_RESPONSE';
  minutes: number;
  recipient: 'OWNER' | 'MANAGERS' | 'MEMBER';
  teamId: string | null;
  memberId: string | null;
  enabled: boolean;
}

export interface Settings {
  name: string;
  timezone: string;
  currency: string;
  defaultPipelineId: string;
  intakeTeamId: string | null;
  fallbackTeamId: string | null;
  automaticRouting: boolean;
  manualClaiming: boolean;
  reopenPolicy: 'KEEP_CLOSED' | 'REVIEW' | 'REOPEN';
  enabledChannels: string[];
  version: number;
  reminders: Policy[];
  teams: Option[];
  pipelines: Option[];
  services: Option[];
  members: SettingsMember[];
  timezones: string[];
}
